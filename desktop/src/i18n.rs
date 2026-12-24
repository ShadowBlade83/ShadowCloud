pub fn system_is_russian() -> bool {
    #[cfg(target_os = "windows")]
    {
        extern "system" {
            fn GetUserDefaultUILanguage() -> u16;
        }
        // Primary language ID is the low 10 bits; LANG_RUSSIAN = 0x19
        let lang_id = unsafe { GetUserDefaultUILanguage() };
        return (lang_id & 0x03FF) == 0x19;
    }
    #[cfg(not(target_os = "windows"))]
    {
        for var in ["LC_ALL", "LC_MESSAGES", "LANG", "LANGUAGE"] {
            if let Ok(val) = std::env::var(var) {
                let low = val.trim().to_ascii_lowercase();
                if !low.is_empty() && low != "c" && low != "posix" {
                    return low.starts_with("ru");
                }
            }
        }
        false
    }
}

pub fn resolve_is_ru(setting: &str) -> bool {
    match setting.trim().to_ascii_lowercase().as_str() {
        "ru" => true,
        "en" => false,
        _ => system_is_russian(),
    }
}

#[inline]
pub fn tr<'a>(is_ru: bool, ru: &'a str, en: &'a str) -> &'a str {
    if is_ru { ru } else { en }
}
