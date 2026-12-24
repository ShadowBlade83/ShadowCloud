package com.shadowcloud.app.ui.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.shadowcloud.app.data.AppLanguage
import com.shadowcloud.app.data.ThemeMode

data class AppStrings(
    val isRu: Boolean,
    val tabHome: String,
    val tabSearch: String,
    val tabLibrary: String,
    val tabSettings: String,
    val addedToQueue: String,
    val downloadDeleted: String,
    val loggedOut: String,
    val settingsTitle: String,
    val languageTitle: String,
    val languageSubtitle: String,
    val langSystem: String,
    val langRu: String,
    val langEn: String,
    val appearanceTitle: String,
    val uiStyleLabel: String,
    val dynamicColorsTitle: String,
    val dynamicColorsSubtitle: String,
    val playbackTitle: String,
    val highQualityTitle: String,
    val highQualitySubtitle: String,
    val autoplayTitle: String,
    val autoplaySubtitle: String,
    val batteryAllowed: String,
    val batteryRequest: String,
    val aboutTitle: String,
    val aboutBody: String,
    val dpiCardTitle: String,
    val dpiEnableTitle: String,
    val dpiOffSubtitle: String,
    val dpiStrategyLabel: String,
    val dpiStrategyDialogTitle: String,
    val dpiDomainsDialogTitle: String,
    val dpiResetDefaults: String,
    val save: String,
    val cancel: String,
    val close: String,
    val signInChrome: String,
    val signInToken: String,
    val scLinksButton: String,
    val signOut: String,
    val tokenDialogTitle: String,
    val tokenDialogHint: String,
    val tokenInvalidError: String,
    val proxyResetMsg: String,
    val proxySavedPrefix: String
) {
    fun themeLabel(mode: ThemeMode): String = when (mode) {
        ThemeMode.SYSTEM -> if (isRu) "Системная" else "System"
        ThemeMode.DARK -> if (isRu) "Тёмная" else "Dark"
        ThemeMode.LIGHT -> if (isRu) "Светлая" else "Light"
    }

    fun tr(ru: String, en: String): String = if (isRu) ru else en
}

val RussianStrings = AppStrings(
    isRu = true,
    tabHome = "Главная",
    tabSearch = "Поиск",
    tabLibrary = "Медиатека",
    tabSettings = "Настройки",
    addedToQueue = "Добавлено в очередь",
    downloadDeleted = "Загрузка удалена",
    loggedOut = "Вы вышли из аккаунта",
    settingsTitle = "Настройки",
    languageTitle = "Язык интерфейса",
    languageSubtitle = "Авто: русский для RU, английский для остальных",
    langSystem = "Система",
    langRu = "Русский",
    langEn = "English",
    appearanceTitle = "Внешний вид",
    uiStyleLabel = "Стиль интерфейса",
    dynamicColorsTitle = "Динамические цвета Material You",
    dynamicColorsSubtitle = "Палитра под обои системы (Android 12+)",
    playbackTitle = "Воспроизведение",
    highQualityTitle = "Максимальное качество (AAC 160 kbps)",
    highQualitySubtitle = "Приоритет HLS AAC над MP3",
    autoplayTitle = "Автоподбор похожих треков",
    autoplaySubtitle = "Продолжать играть радио, когда очередь закончится",
    batteryAllowed = "Работа в фоне разрешена (батарея без ограничений)",
    batteryRequest = "Отключить оптимизацию батареи (для фона)",
    aboutTitle = "О приложении",
    aboutBody = "Отдельный клиент SoundCloud (com.shadowcloud.app) в стиле Material Design 3. API v2 и встроенный DPI-обход основаны на github.com/ShadowBlade83/soundiya.",
    dpiCardTitle = "Обход DPI (soundiya)",
    dpiEnableTitle = "Встроить обход DPI",
    dpiOffSubtitle = "Выключено — прямое подключение к SoundCloud",
    dpiStrategyLabel = "Стратегия фрагментации TLS",
    dpiStrategyDialogTitle = "Стратегия обхода DPI",
    dpiDomainsDialogTitle = "Домены для обхода DPI",
    dpiResetDefaults = "Сбросить к стандартным",
    save = "Сохранить",
    cancel = "Отмена",
    close = "Закрыть",
    signInChrome = "Войти через Google / Chrome",
    signInToken = "По токену",
    scLinksButton = "Ссылки sc:// (открывать по умолчанию)",
    signOut = "Выйти из аккаунта",
    tokenDialogTitle = "Вход по OAuth-токену",
    tokenDialogHint = "Вставьте oauth_token (2-... или eyJ...), заголовок Authorization: OAuth ... или команду cURL из DevTools (как в soundiya login).",
    tokenInvalidError = "Не найден корректный токен SoundCloud",
    proxyResetMsg = "Внешний прокси сброшен",
    proxySavedPrefix = "Прокси сохранён: "
)

val EnglishStrings = AppStrings(
    isRu = false,
    tabHome = "Home",
    tabSearch = "Search",
    tabLibrary = "Library",
    tabSettings = "Settings",
    addedToQueue = "Added to queue",
    downloadDeleted = "Download deleted",
    loggedOut = "Signed out",
    settingsTitle = "Settings",
    languageTitle = "App Language",
    languageSubtitle = "Auto: Russian for RU system locale, English otherwise",
    langSystem = "System",
    langRu = "Русский",
    langEn = "English",
    appearanceTitle = "Appearance",
    uiStyleLabel = "Interface style",
    dynamicColorsTitle = "Material You dynamic colors",
    dynamicColorsSubtitle = "Match system wallpaper palette (Android 12+)",
    playbackTitle = "Playback",
    highQualityTitle = "High quality (AAC 160 kbps)",
    highQualitySubtitle = "Prefer HLS AAC over MP3",
    autoplayTitle = "Autoplay similar tracks",
    autoplaySubtitle = "Keep playing radio when queue ends",
    batteryAllowed = "Background playback allowed (unrestricted battery)",
    batteryRequest = "Disable battery optimization (for background)",
    aboutTitle = "About",
    aboutBody = "Standalone SoundCloud client (com.shadowcloud.app) in Material Design 3. API v2 and built-in DPI bypass based on github.com/ShadowBlade83/soundiya.",
    dpiCardTitle = "DPI Bypass (soundiya)",
    dpiEnableTitle = "Enable DPI bypass",
    dpiOffSubtitle = "Disabled — direct connection to SoundCloud",
    dpiStrategyLabel = "TLS fragmentation strategy",
    dpiStrategyDialogTitle = "DPI bypass strategy",
    dpiDomainsDialogTitle = "DPI bypass domains",
    dpiResetDefaults = "Reset to defaults",
    save = "Save",
    cancel = "Cancel",
    close = "Close",
    signInChrome = "Sign in with Google / Chrome",
    signInToken = "Token",
    scLinksButton = "sc:// links (open by default)",
    signOut = "Sign out",
    tokenDialogTitle = "Sign in with OAuth token",
    tokenDialogHint = "Paste oauth_token (2-... or eyJ...), Authorization: OAuth ... header, or a cURL command from DevTools.",
    tokenInvalidError = "No valid SoundCloud token found",
    proxyResetMsg = "Upstream proxy cleared",
    proxySavedPrefix = "Proxy saved: "
)

fun stringsFor(language: AppLanguage): AppStrings =
    if (language.isRussian()) RussianStrings else EnglishStrings

val LocalAppStrings = staticCompositionLocalOf<AppStrings> { EnglishStrings }

@Composable
fun tr(ru: String, en: String): String = LocalAppStrings.current.tr(ru, en)
