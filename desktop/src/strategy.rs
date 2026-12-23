//! All 22 Flowseal/zapret-discord-youtube HTTPS strategies ported from ShadowBlade83/soundiya.

pub const STUN: &[u8] = include_bytes!("../fakes/stun.bin");
pub const STUN2: &[u8] = include_bytes!("../fakes/stun2.bin");
pub const GOOGLE: &[u8] = include_bytes!("../fakes/tls_clienthello_www_google_com.bin");
pub const SFERUM: &[u8] = include_bytes!("../fakes/tls_clienthello_www_sferum_ru.bin");
pub const PDA4: &[u8] = include_bytes!("../fakes/tls_clienthello_4pda_to.bin");
pub const SOCHI: &[u8] = include_bytes!("../fakes/tls_clienthello_sochi_park.bin");

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Fake {
    Stun,
    Stun2,
    Google,
    Sferum,
    Pda4,
    Sochi,
    Zero4,
    Standard,
}

impl Fake {
    pub fn bytes(self) -> &'static [u8] {
        match self {
            Self::Stun => STUN,
            Self::Stun2 => STUN2,
            Self::Google | Self::Standard => GOOGLE,
            Self::Sferum => SFERUM,
            Self::Pda4 => PDA4,
            Self::Sochi => SOCHI,
            Self::Zero4 => &[0; 4],
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Fake,
    Multisplit,
    Multidisorder,
    Fakedsplit,
    Hostfakesplit,
    Syndata,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Marker {
    Abs(i32),
    MidSld(i32),
    SniExt(i32),
}

#[derive(Clone, Copy, Debug)]
pub struct Preset {
    pub name: &'static str,
    pub title: &'static str,
    pub modes: &'static [Mode],
    pub split: &'static [Marker],
    pub seqovl: Option<(usize, Fake)>,
    pub fakes: &'static [Fake],
    pub repeats: u32,
    pub ts: bool,
    pub md5: bool,
    pub badseq: Option<i32>,
    pub host: Option<&'static str>,
}

const BASE: Preset = Preset {
    name: "",
    title: "",
    modes: &[],
    split: &[],
    seqovl: None,
    fakes: &[],
    repeats: 1,
    ts: false,
    md5: false,
    badseq: None,
    host: None,
};

use Fake::{Google, Pda4, Sferum, Sochi, Standard, Stun, Stun2, Zero4};
use Marker::{Abs, MidSld, SniExt};
use Mode::{Fake as F, Fakedsplit, Hostfakesplit, Multidisorder, Multisplit, Syndata};

/// All 22 Flowseal/zapret-discord-youtube HTTPS strategies.
pub const PRESETS: &[Preset] = &[
    Preset { name: "general", title: "general.bat", modes: &[Multisplit], split: &[Abs(1)], seqovl: Some((568, Pda4)), ..BASE },
    Preset { name: "alt", title: "general (ALT).bat", modes: &[F, Fakedsplit], repeats: 6, ts: true, fakes: &[Stun, Google], ..BASE },
    Preset { name: "alt2", title: "general (ALT2).bat", modes: &[Multisplit], split: &[Abs(2)], seqovl: Some((652, Google)), ..BASE },
    Preset { name: "alt3", title: "general (ALT3).bat", modes: &[F, Hostfakesplit], ts: true, host: Some("ya.ru"), fakes: &[Standard], ..BASE },
    Preset { name: "alt4", title: "general (ALT4).bat", modes: &[F, Multisplit], repeats: 6, badseq: Some(1000), fakes: &[Stun, Google], ..BASE },
    Preset { name: "alt5", title: "general (ALT5).bat", modes: &[Syndata, Multidisorder], ..BASE },
    Preset { name: "alt6", title: "general (ALT6).bat", modes: &[Multisplit], split: &[Abs(1)], seqovl: Some((681, Google)), ..BASE },
    Preset { name: "alt7", title: "general (ALT7).bat", modes: &[Multisplit], split: &[Abs(2), SniExt(1)], seqovl: Some((679, Google)), ..BASE },
    Preset { name: "alt8", title: "general (ALT8).bat", modes: &[F], repeats: 6, badseq: Some(2), fakes: &[Standard], ..BASE },
    Preset { name: "alt9", title: "general (ALT9).bat", modes: &[Hostfakesplit], repeats: 4, ts: true, md5: true, host: Some("ozon.ru"), ..BASE },
    Preset { name: "alt10", title: "general (ALT10).bat", modes: &[F], repeats: 6, ts: true, fakes: &[Stun, Pda4], ..BASE },
    Preset { name: "alt11", title: "general (ALT11).bat", modes: &[F, Multisplit], split: &[Abs(1)], seqovl: Some((664, Sferum)), repeats: 8, ts: true, fakes: &[Stun2, Sferum], ..BASE },
    Preset { name: "alt12", title: "general (ALT12).bat", modes: &[F, Multisplit], split: &[Abs(1)], seqovl: Some((664, Sferum)), repeats: 8, ts: true, fakes: &[Stun, Sferum], ..BASE },
    Preset { name: "alt13", title: "general (ALT13).bat", modes: &[F, Hostfakesplit], repeats: 5, ts: true, host: Some("mail.ru"), fakes: &[Sochi, Stun2], ..BASE },
    Preset { name: "exp", title: "general (EXP).bat", modes: &[F, Multisplit], split: &[Abs(1)], seqovl: Some((480, Stun2)), repeats: 4, ts: true, fakes: &[Sferum], ..BASE },
    Preset { name: "fake-tls-auto", title: "general (FAKE TLS AUTO).bat", modes: &[F, Multidisorder], split: &[Abs(1), MidSld(0)], repeats: 11, badseq: Some(-10_000), fakes: &[Standard, Google], ..BASE },
    Preset { name: "fake-tls-auto-alt", title: "general (FAKE TLS AUTO ALT).bat", modes: &[F, Multidisorder], split: &[Abs(1), MidSld(0)], repeats: 11, badseq: Some(2), fakes: &[Standard, Google], ..BASE },
    Preset { name: "fake-tls-auto-alt2", title: "general (FAKE TLS AUTO ALT2).bat", modes: &[F, Multidisorder], split: &[Abs(1), MidSld(0)], repeats: 11, badseq: Some(2), fakes: &[Standard, Google], ..BASE },
    Preset { name: "fake-tls-auto-alt3", title: "general (FAKE TLS AUTO ALT3).bat", modes: &[F, Multidisorder], split: &[Abs(1), MidSld(0)], repeats: 11, ts: true, fakes: &[Standard, Google], ..BASE },
    Preset { name: "simple-fake", title: "general (SIMPLE FAKE).bat", modes: &[F], repeats: 6, ts: true, fakes: &[Zero4, Google], ..BASE },
    Preset { name: "simple-fake-alt", title: "general (SIMPLE FAKE ALT).bat", modes: &[F], repeats: 6, badseq: Some(2), fakes: &[Zero4, Google], ..BASE },
    Preset { name: "simple-fake-alt2", title: "general (SIMPLE FAKE ALT2).bat", modes: &[F], repeats: 6, badseq: Some(1000), fakes: &[Zero4, Google], ..BASE },
];

pub fn find(name: &str) -> Option<&'static Preset> {
    let key = name.trim().to_lowercase();
    PRESETS.iter().find(|p| p.name.eq_ignore_ascii_case(&key))
}

pub fn all_strategy_names() -> Vec<(&'static str, &'static str)> {
    let mut out = vec![
        ("auto", "Auto (параллельная гонка стратегий)"),
        ("splitearly", "Split Early (байт 1)"),
        ("split", "TCP Split (внутри SNI)"),
        ("tlsrec", "TLS Record Split (2 записи)"),
        ("both", "Both (TLSRec + TCP Split)"),
        ("plain", "Plain (без обхода)"),
    ];
    for p in PRESETS {
        out.push((p.name, p.title));
    }
    out
}
