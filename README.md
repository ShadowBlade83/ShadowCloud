# ShadowCloud

Кроссплатформенный клиент **SoundCloud** в стиле **Material Design 3** (фиолетовая палитра Material You) со встроенным **обходом DPI** и отреверсенным **SoundCloud API v2 / api-mobile** (на базе [ShadowBlade83/soundiya](https://github.com/ShadowBlade83/soundiya)).

- **Android** (`ShadowCloudApp/`, пакет `com.shadowcloud.app`) — ставится отдельно рядом с официальным SoundCloud.
- **Desktop** (`desktop/`, Rust + `eframe`/`egui` + `rodio`) — нативные сборки для **Windows**, **macOS** и **Linux**.

## Скачать готовые сборки

В репозитории хранится **только исходный код**. Все готовые бинарники собираются автоматически через GitHub Actions и лежат в разделе **[Releases](https://github.com/ShadowBlade83/ShadowCloud/releases/latest)**:

- `ShadowCloud-android.apk` — Android (APK)
- `ShadowCloud-windows-x64.exe` — Windows x64
- `ShadowCloud-macos-arm64` — macOS (Apple Silicon)
- `ShadowCloud-linux-x64` — Linux x64

## Возможности

### Общее
- **Без рекламы** — прямые потоки из SoundCloud API v2.
- **Material Design 3 (Purple)** — тёмная/светлая тема, адаптивная фиолетовая палитра.
- **SoundCloud API v2 & `api-mobile`**:
  - Лайки, создание/удаление плейлистов, добавление и удаление треков из плейлистов.
  - Перемешивание (**Shuffle**) в **Лайках** и очередях.
  - Поиск по трекам, плейлистам, исполнителям и ссылкам (`/resolve`).
  - Рекомендации, чарты по жанрам, радиостанции, лента подписок, похожие треки.
- **Встроенный обход DPI** (отключается в настройках):
  - На **Desktop** перенесены **все 22 стратегии** [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube) из `soundiya` (`general`, `alt`..`alt13`, `exp`, `fake-tls-auto*`, `simple-fake*`), включая фейковые payload'ы (`stun`, `stun2`, `4pda`, `sochi`, `google`, `sferum`).
  - На **Android** работает встроенный loopback HTTP CONNECT прокси без root/VPN (`auto` гонка, `splitearly`, `oob`, `tlsrec`, `both`, `multisplit`, `tinyrec`, `fragall`, `split`, `plain`).
  - Поддержка **DoH** (`1.1.1.1` / `8.8.8.8`) и **Upstream Proxy** (`socks5://` / `http://`).

### Только Android
- Вход через официальный **OAuth 2.0 + PKCE** (Chrome Custom Tabs — подхватывает уже открытый Google аккаунт) + fallback через WebView и ручной токен/cURL.
- Фоновое воспроизведение на **Media3 ExoPlayer** (`WifiLock`, кнопка отключения оптимизации батареи в настройках).

## Сборка из исходников

### Android
Запустите `build.bat` (или `build.bat debug`). Требуется JDK 21 и Android SDK (`D:\Progs\AndroidSdk` или `ANDROID_HOME`). Готовый файл: `ShadowCloud.apk`.

### Desktop (Windows / macOS / Linux)
Требуется [Rust](https://rustup.rs). На Windows достаточно запустить `build-desktop.bat`.

Вручную:
```bash
cd desktop
cargo build --release
```

На Ubuntu/Debian перед сборкой установите системные пакеты:
```bash
sudo apt-get install -y libasound2-dev pkg-config libxcb-render0-dev libxcb-shape0-dev libxcb-xfixes0-dev libxkbcommon-dev libssl-dev libgtk-3-dev
```
