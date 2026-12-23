//! Loopback HTTP CONNECT DPI bypass proxy ported from ShadowBlade83/soundiya.
//!
//! Includes all 22 Flowseal/zapret-discord-youtube presets (`strategy::PRESETS`),
//! unprivileged TLS/TCP splitting (`splitearly`, `split`, `tlsrec`, `both`), `auto`
//! parallel racing, and DoH resolution (Cloudflare 1.1.1.1 / Google 8.8.8.8).

use crate::strategy::{self, Marker, Preset};
use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, SocketAddr, ToSocketAddrs};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::JoinSet;
use tokio::time::timeout;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(5);
const HELLO_TIMEOUT: Duration = Duration::from_secs(8);
const REPLY_TIMEOUT: Duration = Duration::from_secs(5);
const PAUSE: Duration = Duration::from_millis(8);
const RACE_STAGGER: Duration = Duration::from_millis(200);
const DNS_TTL: Duration = Duration::from_secs(300);

#[derive(Clone)]
pub struct BypassState {
    pub enabled: bool,
    pub strategy: String,
    pub doh_enabled: bool,
}

pub struct BypassProxy {
    pub port: u16,
    state: Arc<Mutex<BypassState>>,
    working: Arc<Mutex<HashMap<String, String>>>,
    dns_cache: Arc<Mutex<HashMap<String, (Instant, Vec<IpAddr>)>>>,
}

impl BypassProxy {
    pub fn start(rt: &tokio::runtime::Handle, initial: BypassState) -> io::Result<Arc<Self>> {
        let listener = rt.block_on(TcpListener::bind("127.0.0.1:0"))?;
        let port = listener.local_addr()?.port();
        let proxy = Arc::new(Self {
            port,
            state: Arc::new(Mutex::new(initial)),
            working: Arc::new(Mutex::new(HashMap::new())),
            dns_cache: Arc::new(Mutex::new(HashMap::new())),
        });
        let p = proxy.clone();
        rt.spawn(async move {
            loop {
                if let Ok((client, _)) = listener.accept().await {
                    let p2 = p.clone();
                    tokio::spawn(async move {
                        let _ = handle_client(client, p2).await;
                    });
                }
            }
        });
        Ok(proxy)
    }

    pub fn update_state(&self, enabled: bool, strategy: String, doh_enabled: bool) {
        let mut s = self.state.lock().unwrap();
        if s.strategy != strategy {
            self.working.lock().unwrap().clear();
        }
        s.enabled = enabled;
        s.strategy = strategy;
        s.doh_enabled = doh_enabled;
    }

    pub fn url(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    pub fn clear_cache(&self) {
        self.working.lock().unwrap().clear();
        self.dns_cache.lock().unwrap().clear();
    }

    pub fn snapshot_working(&self) -> Vec<(String, String)> {
        self.working
            .lock()
            .unwrap()
            .iter()
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect()
    }
}

async fn handle_client(mut client: TcpStream, proxy: Arc<BypassProxy>) -> io::Result<()> {
    client.set_nodelay(true)?;
    let (host, port) = read_connect_head(&mut client).await?;
    let state = proxy.state.lock().unwrap().clone();

    if !state.enabled || state.strategy.eq_ignore_ascii_case("plain") {
        let mut upstream = connect_direct(&proxy, &host, port, state.doh_enabled).await?;
        client
            .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            .await?;
        let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
        return Ok(());
    }

    client
        .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
        .await?;
    let hello = read_tls_record(&mut client).await?;
    let (mut upstream, first_reply, winner) =
        establish(&proxy, &host, port, &hello, &state).await?;
    proxy.working.lock().unwrap().insert(host, winner);
    client.write_all(&first_reply).await?;
    let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
    Ok(())
}

async fn establish(
    proxy: &Arc<BypassProxy>,
    host: &str,
    port: u16,
    hello: &[u8],
    state: &BypassState,
) -> io::Result<(TcpStream, Vec<u8>, String)> {
    let key = state.strategy.trim().to_lowercase();
    if key != "auto" && !key.is_empty() {
        let (s, r) = attempt(proxy, host, port, hello, &key, state.doh_enabled).await?;
        return Ok((s, r, key));
    }

    let cached = {
        proxy.working.lock().unwrap().get(host).cloned()
    };
    if let Some(cached) = cached {
        if let Ok((s, r)) = attempt(proxy, host, port, hello, &cached, state.doh_enabled).await {
            return Ok((s, r, cached));
        }
        proxy.working.lock().unwrap().remove(host);
    }

    let order = ["splitearly", "both", "tlsrec", "split", "alt6", "general", "plain"];
    let mut set = JoinSet::new();
    for (idx, strat) in order.iter().enumerate() {
        let p = proxy.clone();
        let h = host.to_owned();
        let hel = hello.to_vec();
        let st = (*strat).to_owned();
        let doh = state.doh_enabled;
        set.spawn(async move {
            if idx > 0 {
                tokio::time::sleep(RACE_STAGGER * idx as u32).await;
            }
            let res = attempt(&p, &h, port, &hel, &st, doh).await;
            res.map(|(s, r)| (s, r, st))
        });
    }

    let mut last = io::Error::other("all DPI strategies failed");
    while let Some(joined) = set.join_next().await {
        match joined {
            Ok(Ok(ok)) => {
                set.abort_all();
                return Ok(ok);
            }
            Ok(Err(e)) => last = e,
            Err(_) => {}
        }
    }
    Err(last)
}

async fn attempt(
    proxy: &BypassProxy,
    host: &str,
    port: u16,
    hello: &[u8],
    strat: &str,
    doh: bool,
) -> io::Result<(TcpStream, Vec<u8>)> {
    let mut upstream = connect_direct(proxy, host, port, doh).await?;
    upstream.set_nodelay(true)?;
    send_hello(&mut upstream, hello, strat).await?;
    let mut buf = vec![0u8; 4096];
    let n = timeout(REPLY_TIMEOUT, upstream.read(&mut buf))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "reply timeout"))??;
    if n == 0 {
        return Err(io::Error::from(io::ErrorKind::ConnectionReset));
    }
    buf.truncate(n);
    if hello.first() == Some(&0x16) && !looks_like_server_hello(&buf) {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "not ServerHello"));
    }
    Ok((upstream, buf))
}

fn looks_like_server_hello(reply: &[u8]) -> bool {
    reply.len() >= 6 && reply[0] == 0x16 && reply[1] == 0x03 && reply[5] == 0x02
}

async fn send_hello(upstream: &mut TcpStream, hello: &[u8], strat: &str) -> io::Result<()> {
    let sni = sni_range(hello);
    let mid = sni.map(|(s, l)| (s + l / 2).clamp(6, hello.len().saturating_sub(1)));

    if let Some(preset) = strategy::find(strat) {
        return send_preset_splits(upstream, hello, preset).await;
    }

    match (strat, mid) {
        ("splitearly", _) if hello.len() > 1 => {
            upstream.write_all(&hello[..1]).await?;
            upstream.flush().await?;
            tokio::time::sleep(PAUSE).await;
            upstream.write_all(&hello[1..]).await?;
        }
        ("split", Some(at)) if at < hello.len() => {
            upstream.write_all(&hello[..at]).await?;
            upstream.flush().await?;
            tokio::time::sleep(PAUSE).await;
            upstream.write_all(&hello[at..]).await?;
        }
        ("tlsrec", Some(at)) if at > 5 && at < hello.len() => {
            let (a, b) = split_records(hello, at);
            let mut combined = Vec::with_capacity(a.len() + b.len());
            combined.extend_from_slice(&a);
            combined.extend_from_slice(&b);
            upstream.write_all(&combined).await?;
        }
        ("both", Some(at)) if at > 5 && at < hello.len() => {
            let (a, b) = split_records(hello, at);
            upstream.write_all(&a).await?;
            upstream.flush().await?;
            tokio::time::sleep(PAUSE).await;
            upstream.write_all(&b).await?;
        }
        _ => {
            upstream.write_all(hello).await?;
        }
    }
    upstream.flush().await
}

/// Applies the multisplit/record-split plan of any of the 22 Flowseal presets.
/// Note: on Linux with CAP_NET_RAW / root, rawfake packet injection can be layered alongside.
async fn send_preset_splits(
    upstream: &mut TcpStream,
    hello: &[u8],
    preset: &'static Preset,
) -> io::Result<()> {
    let sni = sni_range(hello);
    let mut cuts = vec![0usize, hello.len()];
    for marker in preset.split {
        let pos = match (marker, sni) {
            (Marker::Abs(n), _) => (*n).max(1) as usize,
            (Marker::SniExt(off), Some((s, _))) => (s as i32 + off).max(1) as usize,
            (Marker::MidSld(off), Some((s, l))) => (s as i32 + (l / 2) as i32 + off).max(1) as usize,
            _ => continue,
        };
        if pos > 0 && pos < hello.len() {
            cuts.push(pos);
        }
    }
    if cuts.len() == 2 {
        if let Some((s, l)) = sni {
            cuts.push((s + l / 2).clamp(1, hello.len() - 1));
        } else if hello.len() > 1 {
            cuts.push(1);
        }
    }
    cuts.sort_unstable();
    cuts.dedup();
    for pair in cuts.windows(2) {
        let (a, b) = (pair[0], pair[1]);
        upstream.write_all(&hello[a..b]).await?;
        upstream.flush().await?;
        if b < hello.len() {
            tokio::time::sleep(PAUSE).await;
        }
    }
    Ok(())
}

fn split_records(record: &[u8], at: usize) -> (Vec<u8>, Vec<u8>) {
    let payload = &record[5..];
    let cut = (at - 5).min(payload.len());
    let make = |part: &[u8]| {
        let mut out = vec![record[0], record[1], record[2]];
        out.extend_from_slice(&(part.len() as u16).to_be_bytes());
        out.extend_from_slice(part);
        out
    };
    (make(&payload[..cut]), make(&payload[cut..]))
}

pub fn sni_range(record: &[u8]) -> Option<(usize, usize)> {
    let at = |p: usize| record.get(p).copied();
    let word = |p: usize| Some(usize::from(u16::from_be_bytes([at(p)?, at(p + 1)?])));
    if at(0)? != 0x16 || at(5)? != 0x01 {
        return None;
    }
    let mut p = 5 + 4 + 2 + 32;
    p += 1 + usize::from(at(p)?);
    p += 2 + word(p)?;
    p += 1 + usize::from(at(p)?);
    let end = (p + 2 + word(p)?).min(record.len());
    p += 2;
    while p + 4 <= end {
        let kind = word(p)?;
        let len = word(p + 2)?;
        p += 4;
        if kind == 0 {
            let name_len = word(p + 3)?;
            let start = p + 5;
            return (start + name_len <= record.len()).then_some((start, name_len));
        }
        p += len;
    }
    None
}

async fn read_connect_head(client: &mut TcpStream) -> io::Result<(String, u16)> {
    let mut head = Vec::new();
    let mut b = [0u8; 1];
    while !head.ends_with(b"\r\n\r\n") {
        if head.len() > 8192 || timeout(HELLO_TIMEOUT, client.read(&mut b)).await?? == 0 {
            return Err(io::Error::other("bad CONNECT header"));
        }
        head.push(b[0]);
    }
    let line = String::from_utf8_lossy(&head).lines().next().unwrap_or("").to_owned();
    let target = line.split_whitespace().nth(1).unwrap_or("");
    let (host, port) = target.rsplit_once(':').ok_or_else(|| io::Error::other("no port"))?;
    let port = port.parse::<u16>().map_err(|_| io::Error::other("bad port"))?;
    Ok((host.trim_matches(['[', ']']).to_owned(), port))
}

async fn read_tls_record(client: &mut TcpStream) -> io::Result<Vec<u8>> {
    let mut buf = vec![0u8; 5];
    timeout(HELLO_TIMEOUT, client.read_exact(&mut buf)).await??;
    if buf[0] != 0x16 {
        return Ok(buf);
    }
    let len = usize::from(u16::from_be_bytes([buf[3], buf[4]]));
    if len > 16 * 1024 + 256 {
        return Err(io::Error::other("oversized TLS record"));
    }
    buf.resize(5 + len, 0);
    timeout(HELLO_TIMEOUT, client.read_exact(&mut buf[5..])).await??;
    Ok(buf)
}

async fn connect_direct(proxy: &BypassProxy, host: &str, port: u16, doh: bool) -> io::Result<TcpStream> {
    let ips = resolve(proxy, host, doh).await;
    let mut last = io::Error::other("no addresses");
    for ip in ips {
        let addr = SocketAddr::new(ip, port);
        match timeout(CONNECT_TIMEOUT, TcpStream::connect(addr)).await {
            Ok(Ok(s)) => return Ok(s),
            Ok(Err(e)) => last = e,
            Err(_) => last = io::Error::from(io::ErrorKind::TimedOut),
        }
    }
    Err(last)
}

async fn resolve(proxy: &BypassProxy, host: &str, doh: bool) -> Vec<IpAddr> {
    if let Ok(ip) = host.parse::<IpAddr>() {
        return vec![ip];
    }
    if let Some((at, cached)) = proxy.dns_cache.lock().unwrap().get(host).cloned() {
        if at.elapsed() < DNS_TTL && !cached.is_empty() {
            return cached;
        }
    }
    let mut ips = if doh { resolve_doh(host).await } else { vec![] };
    if ips.is_empty() {
        let h = host.to_owned();
        ips = tokio::task::spawn_blocking(move || {
            (h.as_str(), 443)
                .to_socket_addrs()
                .map(|it| it.map(|a| a.ip()).collect())
                .unwrap_or_default()
        })
        .await
        .unwrap_or_default();
    }
    if !ips.is_empty() {
        proxy.dns_cache.lock().unwrap().insert(host.to_owned(), (Instant::now(), ips.clone()));
    }
    ips
}

async fn resolve_doh(host: &str) -> Vec<IpAddr> {
    let Ok(client) = reqwest::Client::builder()
        .timeout(Duration::from_secs(3))
        .no_proxy()
        .build()
    else {
        return vec![];
    };
    for ep in [
        format!("https://1.1.1.1/dns-query?name={host}&type=A"),
        format!("https://8.8.8.8/resolve?name={host}&type=A"),
    ] {
        if let Ok(resp) = client.get(&ep).header("Accept", "application/dns-json").send().await {
            if let Ok(v) = resp.json::<serde_json::Value>().await {
                let out: Vec<IpAddr> = v["Answer"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter(|a| a["type"].as_u64() == Some(1))
                    .filter_map(|a| a["data"].as_str()?.parse().ok())
                    .collect();
                if !out.is_empty() {
                    return out;
                }
            }
        }
    }
    vec![]
}
