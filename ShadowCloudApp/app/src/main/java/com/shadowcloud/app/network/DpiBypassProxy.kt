package com.shadowcloud.app.network

import android.util.Log
import com.shadowcloud.app.data.DEFAULT_BYPASS_DOMAINS
import com.shadowcloud.app.data.DpiStrategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/**
 * In-process loopback HTTP CONNECT proxy ported from soundiya's `src/bypass.rs`.
 *
 * Cuts outgoing TLS ClientHello records inside the SNI extension (or after byte 1)
 * so SNI-based DPI middleboxes that do not reassemble TCP segments or TLS records
 * never see the blocked hostname. Requires no root, VPN permission, or iptables.
 */
class DpiBypassProxy {

    companion object {
        private const val TAG = "DpiBypassProxy"
        private const val CONNECT_TIMEOUT_MS = 4_500
        private const val READ_TIMEOUT_MS = 10_000
        private const val REPLY_TIMEOUT_MS = 5_000
        private const val RACE_STAGGER_MS = 200L
        private const val SEGMENT_PAUSE_MS = 8L
        private const val DNS_TTL_MS = 300_000L
        private const val DOH_FAIL_BACKOFF_MS = 60_000L
        private val DOH_ENDPOINTS = listOf(
            "https://1.1.1.1/dns-query",
            "https://8.8.8.8/resolve"
        )
        private val AUTO_ORDER = listOf(
            DpiStrategy.SPLIT_EARLY,
            DpiStrategy.OOB,
            DpiStrategy.TLS_REC,
            DpiStrategy.BOTH,
            DpiStrategy.MULTISPLIT,
            DpiStrategy.TINY_REC,
            DpiStrategy.FRAGMENT_ALL,
            DpiStrategy.SPLIT,
            DpiStrategy.PLAIN
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val running = AtomicBoolean(false)

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var strategy: DpiStrategy = DpiStrategy.AUTO

    @Volatile
    var dohEnabled: Boolean = true

    @Volatile
    var domains: Set<String> = DEFAULT_BYPASS_DOMAINS

    @Volatile
    private var dohFailedUntilMs: Long = 0L

    private val workingStrategies = ConcurrentHashMap<String, DpiStrategy>()
    private val failedHostsUntilMs = ConcurrentHashMap<String, Long>()
    private val hostRaceLocks = ConcurrentHashMap<String, Mutex>()
    private val dnsCache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    fun isRunning(): Boolean = running.get() && port > 0

    fun getWorkingStrategiesSnapshot(): Map<String, String> =
        workingStrategies.mapValues { it.value.label }

    fun clearCache() {
        workingStrategies.clear()
        failedHostsUntilMs.clear()
        dnsCache.clear()
        dohFailedUntilMs = 0L
    }

    fun javaProxy(): Proxy? =
        if (isRunning() && enabled && strategy != DpiStrategy.PLAIN) {
            Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))
        } else {
            null
        }

    fun proxyUrl(): String? =
        if (isRunning() && enabled && strategy != DpiStrategy.PLAIN) {
            "http://127.0.0.1:$port"
        } else {
            null
        }

    @Synchronized
    fun start() {
        if (running.get()) return
        try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", 0))
            serverSocket = socket
            port = socket.localPort
            running.set(true)
            Log.i(TAG, "Loopback DPI bypass proxy listening on 127.0.0.1:$port")
            acceptJob = scope.launch {
                while (running.get()) {
                    try {
                        val client = socket.accept()
                        scope.launch { handleClient(client) }
                    } catch (e: Exception) {
                        if (running.get()) {
                            Log.w(TAG, "Accept error: ${e.message}")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start proxy: ${e.message}")
            running.set(false)
            port = 0
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        port = 0
    }

    private fun isBlockedHost(host: String): Boolean {
        val lower = host.trim().lowercase().trimEnd('.')
        return domains.any { domain ->
            val d = domain.trim().lowercase().trimEnd('.')
            lower == d || lower.endsWith(".$d")
        }
    }

    private suspend fun handleClient(client: Socket) = withContext(Dispatchers.IO) {
        client.use { c ->
            try {
                c.tcpNoDelay = true
                c.soTimeout = READ_TIMEOUT_MS
                val clientIn = c.getInputStream()
                val clientOut = c.getOutputStream()

                val target = readConnectHead(clientIn) ?: return@withContext
                val (host, targetPort) = target
                val blocked = isBlockedHost(host)
                // In ShadowCloud all app traffic is SoundCloud/CDN, so when DPI bypass is enabled
                // apply desync to EVERY host instead of missing new CDN domains like *.soundcloud.cloud.
                val shouldDesync = enabled && strategy != DpiStrategy.PLAIN

                if (!shouldDesync) {
                    val upstream = connectDirect(host, targetPort, blocked) ?: run {
                        Log.w(TAG, "Direct connect failed for $host:$targetPort")
                        safeWrite(clientOut, "HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                        return@withContext
                    }
                    upstream.use { u ->
                        u.tcpNoDelay = true
                        safeWrite(clientOut, "HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                        c.soTimeout = 0
                        u.soTimeout = 0
                        relay(c, u)
                    }
                    return@withContext
                }

                safeWrite(clientOut, "HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                val hello = readTlsRecord(clientIn) ?: run {
                    Log.w(TAG, "Failed to read ClientHello for $host:$targetPort")
                    return@withContext
                }

                val result = establish(host, targetPort, hello)
                if (result == null) {
                    Log.w(TAG, "All DPI bypass strategies failed for $host:$targetPort")
                    return@withContext
                }

                val (upstream, firstReply, usedStrategy) = result
                upstream.use { u ->
                    if (workingStrategies.put(host, usedStrategy) != usedStrategy) {
                        Log.i(TAG, "$host reachable with ${usedStrategy.key}")
                    }
                    clientOut.write(firstReply)
                    clientOut.flush()
                    c.soTimeout = 0
                    u.soTimeout = 0
                    relay(c, u)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Client session ended: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun readConnectHead(input: InputStream): Pair<String, Int>? {
        val header = ByteArrayOutputStream()
        var matched = 0
        val endSeq = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (matched < 4) {
            val b = input.read()
            if (b == -1) return null
            header.write(b)
            if (header.size() > 8192) return null
            matched = if (b.toByte() == endSeq[matched]) {
                matched + 1
            } else if (b.toByte() == endSeq[0]) {
                1
            } else {
                0
            }
        }
        val line = header.toString("ISO-8859-1").lineSequence().firstOrNull() ?: return null
        val parts = line.split(" ")
        if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) return null
        val target = parts[1]
        val colon = target.lastIndexOf(':')
        if (colon <= 0 || colon == target.lastIndex) return null
        val host = target.substring(0, colon).trim('[', ']')
        val p = target.substring(colon + 1).toIntOrNull() ?: return null
        return host to p
    }

    private fun readTlsRecord(input: InputStream): ByteArray? {
        return try {
            val hdr = ByteArray(5)
            readFully(input, hdr, 0, 5)
            if ((hdr[0].toInt() and 0xFF) != 0x16) {
                return hdr
            }
            val len = ((hdr[3].toInt() and 0xFF) shl 8) or (hdr[4].toInt() and 0xFF)
            if (len > 16 * 1024 + 256) return null
            val full = ByteArray(5 + len)
            System.arraycopy(hdr, 0, full, 0, 5)
            readFully(input, full, 5, len)
            full
        } catch (e: Exception) {
            Log.d(TAG, "readTlsRecord error: ${e.message}")
            null
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray, offset: Int, length: Int) {
        var read = 0
        while (read < length) {
            val n = input.read(buf, offset + read, length - read)
            if (n < 0) throw EOFException("Unexpected EOF reading TLS record")
            read += n
        }
    }

    private data class Established(
        val socket: Socket,
        val firstReply: ByteArray,
        val strategy: DpiStrategy
    )

    /**
     * First-to-win parallel strategy race (matching soundiya's `JoinSet::join_next()`).
     * Unlike sequential awaits, whichever strategy receives a real TLS ServerHello first
     * wins immediately and cancels/closes all other attempts.
     */
    private suspend fun establish(host: String, targetPort: Int, hello: ByteArray): Established? {
        val selected = strategy
        if (selected != DpiStrategy.AUTO) {
            return attempt(host, targetPort, hello, selected)
        }

        // Fast-fail hosts that recently failed ALL strategies so artwork retries don't flood the proxy.
        val backoffUntil = failedHostsUntilMs[host] ?: 0L
        if (System.currentTimeMillis() < backoffUntil) {
            return null
        }

        // Pre-resolve DNS once so all racing strategies don't duplicate DNS lookups.
        val addresses = withContext(Dispatchers.IO) { resolve(host, useDohIfEnabled = true) }
        if (addresses.isEmpty()) {
            Log.w(TAG, "DNS failed for $host")
            return null
        }

        // If we already know the winning strategy for this host, use it immediately without locking.
        val cached = workingStrategies[host]?.takeIf { it in AUTO_ORDER }
        if (cached != null) {
            attemptWithAddresses(host, targetPort, addresses, hello, cached)?.let { return it }
            Log.d(TAG, "Remembered strategy ${cached.key} failed for $host, re-racing")
            workingStrategies.remove(host, cached)
        }

        // Serialize concurrent strategy races for the same host so only 1 caller races.
        val lock = hostRaceLocks.computeIfAbsent(host) { Mutex() }
        return lock.withLock {
            // Re-check after acquiring lock in case the previous caller succeeded or backed off.
            val now = System.currentTimeMillis()
            if (now < (failedHostsUntilMs[host] ?: 0L)) {
                return@withLock null
            }
            val refreshed = workingStrategies[host]?.takeIf { it in AUTO_ORDER }
            if (refreshed != null) {
                attemptWithAddresses(host, targetPort, addresses, hello, refreshed)?.let { return@withLock it }
                workingStrategies.remove(host, refreshed)
            }

            val candidates = AUTO_ORDER.filter { it != cached }
            val results = Channel<Established?>(capacity = candidates.size)
            val remaining = AtomicInteger(candidates.size)
            val openSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
            var winner: Established? = null

            coroutineScope {
                val jobs = candidates.mapIndexed { idx, s ->
                    launch(Dispatchers.IO) {
                        if (idx > 0) delay(RACE_STAGGER_MS * idx)
                        val res = attemptWithAddresses(host, targetPort, addresses, hello, s, openSockets)
                        if (!results.trySend(res).isSuccess) {
                            closeQuietly(res?.socket)
                        }
                        if (remaining.decrementAndGet() == 0) {
                            results.close()
                        }
                    }
                }

                for (res in results) {
                    if (res != null) {
                        winner = res
                        openSockets.remove(res.socket)
                        jobs.forEach { it.cancel() }
                        synchronized(openSockets) {
                            openSockets.forEach(::closeQuietly)
                            openSockets.clear()
                        }
                        break
                    }
                }
                while (true) {
                    val extra = results.tryReceive().getOrNull() ?: break
                    if (extra.socket !== winner?.socket) {
                        closeQuietly(extra.socket)
                    }
                }
            }

            if (winner == null) {
                val backoffMs = if (host.contains("media-streaming") || host.contains("hls")) 5_000L else 20_000L
                failedHostsUntilMs[host] = System.currentTimeMillis() + backoffMs
                Log.w(TAG, "$host backing off ${backoffMs / 1000}s after all strategies failed")
            } else {
                failedHostsUntilMs.remove(host)
            }
            winner
        }
    }

    private suspend fun attempt(
        host: String,
        targetPort: Int,
        hello: ByteArray,
        strat: DpiStrategy
    ): Established? = withContext(Dispatchers.IO) {
        val addresses = resolve(host, useDohIfEnabled = true)
        if (addresses.isEmpty()) return@withContext null
        attemptWithAddresses(host, targetPort, addresses, hello, strat)
    }

    private suspend fun attemptWithAddresses(
        host: String,
        targetPort: Int,
        addresses: List<InetAddress>,
        hello: ByteArray,
        strat: DpiStrategy,
        trackSockets: MutableSet<Socket>? = null
    ): Established? = withContext(Dispatchers.IO) {
        val upstream = connectAddresses(addresses, targetPort) ?: return@withContext null
        trackSockets?.add(upstream)
        try {
            upstream.tcpNoDelay = true
            upstream.soTimeout = REPLY_TIMEOUT_MS
            sendHello(upstream, hello, strat)

            val buf = ByteArray(4096)
            val n = upstream.getInputStream().read(buf)
            if (n <= 0) {
                trackSockets?.remove(upstream)
                closeQuietly(upstream)
                return@withContext null
            }
            val first = buf.copyOf(n)
            // Verify the reply is a real TLS ServerHello when we sent a ClientHello.
            if (hello.isNotEmpty() && (hello[0].toInt() and 0xFF) == 0x16 && !looksLikeServerHello(first)) {
                Log.d(TAG, "$host with ${strat.key}: non-ServerHello reply (first byte=0x${(first[0].toInt() and 0xFF).toString(16)})")
                trackSockets?.remove(upstream)
                closeQuietly(upstream)
                return@withContext null
            }
            Established(upstream, first, strat)
        } catch (e: Exception) {
            Log.d(TAG, "$host with ${strat.key} failed: ${e.javaClass.simpleName}: ${e.message}")
            trackSockets?.remove(upstream)
            closeQuietly(upstream)
            null
        }
    }

    private fun looksLikeServerHello(reply: ByteArray): Boolean {
        if (reply.size < 6) return false
        return (reply[0].toInt() and 0xFF) == 0x16 &&
            (reply[1].toInt() and 0xFF) == 0x03 &&
            (reply[5].toInt() and 0xFF) == 0x02
    }

    private suspend fun sendHello(socket: Socket, hello: ByteArray, strat: DpiStrategy) {
        val out = socket.getOutputStream()
        val sni = sniRange(hello)
        val middle = sni?.let { (start, len) ->
            (start + len / 2).coerceIn(6, (hello.size - 1).coerceAtLeast(6))
        }
        when {
            strat == DpiStrategy.OOB && middle != null && middle < hello.size -> {
                out.write(hello, 0, middle)
                out.flush()
                try {
                    socket.sendUrgentData(0x61)
                } catch (_: Exception) {
                }
                delay(SEGMENT_PAUSE_MS)
                out.write(hello, middle, hello.size - middle)
                out.flush()
            }
            strat == DpiStrategy.FRAGMENT_ALL && hello.size > 16 -> {
                val payload = hello.copyOfRange(5, hello.size)
                var off = 0
                while (off < payload.size) {
                    val step = if (off == 0) 1 else minOf(8, payload.size - off)
                    val rec = ByteArray(5 + step)
                    rec[0] = hello[0]
                    rec[1] = hello[1]
                    rec[2] = hello[2]
                    rec[3] = ((step ushr 8) and 0xFF).toByte()
                    rec[4] = (step and 0xFF).toByte()
                    System.arraycopy(payload, off, rec, 5, step)
                    out.write(rec)
                    out.flush()
                    off += step
                    if (off < payload.size) delay(2L)
                }
            }
            strat == DpiStrategy.TINY_REC && sni != null -> {
                val (start, len) = sni
                val payload = hello.copyOfRange(5, hello.size)
                val relStart = (start - 5).coerceIn(1, payload.size - 1)
                val relEnd = (start + len - 5).coerceIn(relStart, payload.size)
                // Build multiple valid TLS records: 1 byte, header up to SNI, 2-byte chunks across SNI, then tail.
                val cuts = mutableListOf(0, 1)
                if (relStart > 1) cuts.add(relStart)
                var p = relStart + 2
                while (p < relEnd) {
                    cuts.add(p)
                    p += 2
                }
                if (relEnd < payload.size) cuts.add(relEnd)
                cuts.add(payload.size)
                val unique = cuts.distinct().sorted()
                for (i in 0 until unique.size - 1) {
                    val off = unique[i]
                    val chunkLen = unique[i + 1] - off
                    if (chunkLen <= 0) continue
                    val rec = ByteArray(5 + chunkLen)
                    rec[0] = hello[0]
                    rec[1] = hello[1]
                    rec[2] = hello[2]
                    rec[3] = ((chunkLen ushr 8) and 0xFF).toByte()
                    rec[4] = (chunkLen and 0xFF).toByte()
                    System.arraycopy(payload, off, rec, 5, chunkLen)
                    out.write(rec)
                    out.flush()
                    if (i < unique.size - 2) delay(4L)
                }
            }
            strat == DpiStrategy.MULTISPLIT && sni != null -> {
                val (start, len) = sni
                val cuts = listOf(
                    0,
                    1,
                    (start + 2).coerceIn(2, hello.size - 1),
                    (start + len / 2).coerceIn(2, hello.size - 1),
                    (start + len - 2).coerceIn(2, hello.size - 1),
                    hello.size
                ).distinct().sorted()
                for (i in 0 until cuts.size - 1) {
                    val off = cuts[i]
                    val chunkLen = cuts[i + 1] - off
                    if (chunkLen <= 0) continue
                    out.write(hello, off, chunkLen)
                    out.flush()
                    if (i < cuts.size - 2) delay(SEGMENT_PAUSE_MS)
                }
            }
            strat == DpiStrategy.SPLIT && middle != null && middle < hello.size -> {
                out.write(hello, 0, middle)
                out.flush()
                delay(SEGMENT_PAUSE_MS)
                out.write(hello, middle, hello.size - middle)
                out.flush()
            }
            strat == DpiStrategy.SPLIT_EARLY && hello.size > 1 -> {
                out.write(hello, 0, 1)
                out.flush()
                delay(SEGMENT_PAUSE_MS)
                out.write(hello, 1, hello.size - 1)
                out.flush()
            }
            strat == DpiStrategy.TLS_REC && middle != null && middle in 6 until hello.size -> {
                val (a, b) = splitRecords(hello, middle)
                val combined = ByteArray(a.size + b.size)
                System.arraycopy(a, 0, combined, 0, a.size)
                System.arraycopy(b, 0, combined, a.size, b.size)
                out.write(combined)
                out.flush()
            }
            strat == DpiStrategy.BOTH && middle != null && middle in 6 until hello.size -> {
                val (a, b) = splitRecords(hello, middle)
                out.write(a)
                out.flush()
                delay(SEGMENT_PAUSE_MS)
                out.write(b)
                out.flush()
            }
            else -> {
                out.write(hello)
                out.flush()
            }
        }
    }

    /**
     * Locates (offset, length) of the server_name inside a TLS ClientHello record.
     * Ported directly from soundiya's `sni_range`.
     */
    internal fun sniRange(record: ByteArray): Pair<Int, Int>? {
        fun u8(p: Int): Int? = if (p in record.indices) record[p].toInt() and 0xFF else null
        fun u16(p: Int): Int? {
            val hi = u8(p) ?: return null
            val lo = u8(p + 1) ?: return null
            return (hi shl 8) or lo
        }
        if (u8(0) != 0x16 || u8(5) != 0x01) return null
        // record hdr (5) + handshake hdr (4) + version (2) + random (32)
        var p = 5 + 4 + 2 + 32
        p += 1 + (u8(p) ?: return null)
        p += 2 + (u16(p) ?: return null)
        p += 1 + (u8(p) ?: return null)
        val extLen = u16(p) ?: return null
        val end = minOf(p + 2 + extLen, record.size)
        p += 2
        while (p + 4 <= end) {
            val kind = u16(p) ?: return null
            val len = u16(p + 2) ?: return null
            p += 4
            if (kind == 0) {
                // server_name: list len (2) + name type (1) + name len (2) + name
                val nameLen = u16(p + 3) ?: return null
                val start = p + 5
                return if (start + nameLen <= record.size) start to nameLen else null
            }
            p += len
        }
        return null
    }

    private fun splitRecords(record: ByteArray, at: Int): Pair<ByteArray, ByteArray> {
        val payloadLen = record.size - 5
        val cut = (at - 5).coerceIn(1, payloadLen - 1)
        fun makeRecord(offset: Int, len: Int): ByteArray {
            val out = ByteArray(5 + len)
            out[0] = record[0]
            out[1] = record[1]
            out[2] = record[2]
            out[3] = ((len ushr 8) and 0xFF).toByte()
            out[4] = (len and 0xFF).toByte()
            System.arraycopy(record, 5 + offset, out, 5, len)
            return out
        }
        return makeRecord(0, cut) to makeRecord(cut, payloadLen - cut)
    }

    private fun connectDirect(host: String, targetPort: Int, blocked: Boolean): Socket? {
        val addresses = resolve(host, blocked)
        return connectAddresses(addresses, targetPort)
    }

    private fun connectAddresses(addresses: List<InetAddress>, targetPort: Int): Socket? {
        for (addr in addresses) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(addr, targetPort), CONNECT_TIMEOUT_MS)
                return s
            } catch (_: Exception) {
                closeQuietly(s)
            }
        }
        return null
    }

    private fun resolve(host: String, useDohIfEnabled: Boolean): List<InetAddress> {
        if (host.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || host.contains(":")) {
            return try {
                listOf(InetAddress.getByName(host))
            } catch (_: Exception) {
                emptyList()
            }
        }
        val now = System.currentTimeMillis()
        dnsCache[host]?.let { (expiry, cached) ->
            if (now < expiry && cached.isNotEmpty()) return cached
        }

        val tryDoh = useDohIfEnabled && dohEnabled && now >= dohFailedUntilMs
        val resolved = if (tryDoh) {
            val dohAddrs = resolveDoh(host)
            if (dohAddrs.isNotEmpty()) {
                dohAddrs
            } else {
                dohFailedUntilMs = now + DOH_FAIL_BACKOFF_MS
                Log.w(TAG, "DoH unavailable for $host, backing off 60s and falling back to system DNS")
                resolveSystem(host)
            }
        } else {
            resolveSystem(host)
        }
        if (resolved.isNotEmpty()) {
            dnsCache[host] = (now + DNS_TTL_MS) to resolved
        }
        return resolved
    }

    private fun resolveSystem(host: String): List<InetAddress> = try {
        val all = InetAddress.getAllByName(host).toList()
        all.sortedBy { if (it is Inet4Address) 0 else 1 }
    } catch (_: Exception) {
        emptyList()
    }

    private fun resolveDoh(host: String): List<InetAddress> {
        for (endpoint in DOH_ENDPOINTS) {
            try {
                val url = URL("$endpoint?name=$host&type=A")
                val conn = (url.openConnection() as HttpsURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/dns-json")
                    connectTimeout = 2_000
                    readTimeout = 2_000
                }
                val code = conn.responseCode
                if (code != 200) {
                    conn.disconnect()
                    continue
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val json = JSONObject(body)
                val answers = json.optJSONArray("Answer") ?: continue
                val addrs = mutableListOf<InetAddress>()
                for (i in 0 until answers.length()) {
                    val item = answers.optJSONObject(i) ?: continue
                    if (item.optInt("type") == 1) {
                        val ip = item.optString("data")
                        if (ip.isNotBlank()) {
                            addrs.add(InetAddress.getByName(ip))
                        }
                    }
                }
                if (addrs.isNotEmpty()) return addrs
            } catch (_: Exception) {
                // Try next DoH endpoint
            }
        }
        return emptyList()
    }

    private suspend fun relay(client: Socket, upstream: Socket) = coroutineScope {
        val up = launch(Dispatchers.IO) {
            pump(client.getInputStream(), upstream.getOutputStream())
            try {
                upstream.shutdownOutput()
            } catch (_: Exception) {
            }
        }
        val down = launch(Dispatchers.IO) {
            pump(upstream.getInputStream(), client.getOutputStream())
            try {
                client.shutdownOutput()
            } catch (_: Exception) {
            }
        }
        up.join()
        down.join()
    }

    private fun pump(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: IOException) {
            // Stream closed
        }
    }

    private fun safeWrite(out: OutputStream, bytes: ByteArray) {
        try {
            out.write(bytes)
            out.flush()
        } catch (_: Exception) {
        }
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }
}
