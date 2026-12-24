import SwiftUI

struct ContentView: View {
    @EnvironmentObject var api: SoundCloudAPI
    @EnvironmentObject var player: AudioPlayer
    @EnvironmentObject var localLikes: LocalLikesStore

    @AppStorage("ui_style") private var uiStyleRaw: String = UiStyle.iosLiquidGlass.rawValue
    @AppStorage("app_language") private var languageRaw: String = AppLanguage.system.rawValue
    @State private var selectedTab: Int = 0
    @State private var showNowPlaying: Bool = false

    private var appLanguage: AppLanguage {
        AppLanguage(rawValue: languageRaw) ?? .system
    }

    private var uiStyle: UiStyle {
        UiStyle(rawValue: uiStyleRaw) ?? .iosLiquidGlass
    }

    private var isGlass: Bool { uiStyle == .iosLiquidGlass }

    var body: some View {
        ZStack(alignment: .bottom) {
            backgroundLayer

            Group {
                switch selectedTab {
                case 0: HomeTabView(isGlass: isGlass)
                case 1: SearchTabView(isGlass: isGlass)
                case 2: LibraryTabView(isGlass: isGlass)
                default: SettingsTabView(uiStyleRaw: $uiStyleRaw, languageRaw: $languageRaw, isGlass: isGlass)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .safeAreaInset(edge: .bottom) {
                Color.clear.frame(height: player.currentTrack != nil ? 156 : 86)
            }

            VStack(spacing: isGlass ? 10 : 0) {
                if let track = player.currentTrack {
                    MiniPlayerView(track: track, isGlass: isGlass) {
                        showNowPlaying = true
                    }
                    .padding(.horizontal, isGlass ? 14 : 0)
                }
                tabBar
            }
            .padding(.bottom, isGlass ? 6 : 0)
        }
        .sheet(isPresented: $showNowPlaying) {
            NowPlayingSheet(isGlass: isGlass)
        }
    }

    @ViewBuilder
    private var backgroundLayer: some View {
        if isGlass {
            ZStack {
                Color(red: 0.06, green: 0.05, blue: 0.09).ignoresSafeArea()
                RadialGradient(
                    colors: [AppTheme.m3PrimaryContainer.opacity(0.45), .clear],
                    center: .topLeading,
                    startRadius: 20,
                    endRadius: 360
                ).ignoresSafeArea()
                RadialGradient(
                    colors: [Color.purple.opacity(0.22), .clear],
                    center: .bottomTrailing,
                    startRadius: 40,
                    endRadius: 380
                ).ignoresSafeArea()
            }
        } else {
            AppTheme.m3Bg.ignoresSafeArea()
        }
    }

    @ViewBuilder
    private var tabBar: some View {
        let items: [(Int, String, String)] = [
            (0, "house.fill", appLanguage.tr("Главная", "Home")),
            (1, "magnifyingglass", appLanguage.tr("Поиск", "Search")),
            (2, "music.note.list", appLanguage.tr("Медиатека", "Library")),
            (3, "gearshape.fill", appLanguage.tr("Настройки", "Settings")),
        ]

        if isGlass {
            HStack(spacing: 4) {
                ForEach(items, id: \.0) { idx, icon, label in
                    let active = selectedTab == idx
                    Button {
                        withAnimation(.spring(response: 0.32, dampingFraction: 0.8)) {
                            selectedTab = idx
                        }
                    } label: {
                        VStack(spacing: 3) {
                            Image(systemName: icon)
                                .font(.system(size: 17, weight: active ? .semibold : .regular))
                            Text(label)
                                .font(.system(size: 10, weight: active ? .semibold : .medium))
                        }
                        .foregroundStyle(active ? AppTheme.m3Primary : .white.opacity(0.72))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        .background {
                            if active {
                                Capsule()
                                    .fill(.white.opacity(0.14))
                                    .overlay(
                                        Capsule().stroke(.white.opacity(0.22), lineWidth: 0.6)
                                    )
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(6)
            .background(.ultraThinMaterial, in: Capsule())
            .overlay(
                Capsule()
                    .stroke(
                        LinearGradient(
                            colors: [.white.opacity(0.32), .white.opacity(0.08)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        lineWidth: 0.8
                    )
            )
            .shadow(color: .black.opacity(0.45), radius: 18, y: 8)
            .padding(.horizontal, 14)
        } else {
            HStack(spacing: 0) {
                ForEach(items, id: \.0) { idx, icon, label in
                    let active = selectedTab == idx
                    Button {
                        selectedTab = idx
                    } label: {
                        VStack(spacing: 4) {
                            Image(systemName: icon)
                                .font(.system(size: 18))
                                .padding(.horizontal, 18)
                                .padding(.vertical, 4)
                                .background(active ? AppTheme.m3PrimaryContainer : .clear, in: Capsule())
                            Text(label)
                                .font(.system(size: 11, weight: active ? .semibold : .regular))
                        }
                        .foregroundStyle(active ? AppTheme.m3Primary : AppTheme.m3OnSurfaceVariant)
                        .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.top, 8)
            .padding(.bottom, 10)
            .background(AppTheme.m3SurfaceLow.ignoresSafeArea(edges: .bottom))
        }
    }
}

struct ArtworkView: View {
    let url: String?
    let size: CGFloat
    let cornerRadius: CGFloat

    var body: some View {
        AsyncImage(url: url.flatMap(URL.init)) { phase in
            switch phase {
            case .success(let image):
                image.resizable().aspectRatio(contentMode: .fill)
            default:
                ZStack {
                    AppTheme.m3SurfaceHigh
                    Image(systemName: "music.note")
                        .font(.system(size: size * 0.36))
                        .foregroundStyle(AppTheme.m3Primary.opacity(0.6))
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

struct TrackRow: View {
    let track: Track
    let queue: [Track]
    let isGlass: Bool

    @EnvironmentObject var api: SoundCloudAPI
    @EnvironmentObject var player: AudioPlayer
    @EnvironmentObject var localLikes: LocalLikesStore

    var body: some View {
        let active = player.currentTrack?.id == track.id
        let liked = localLikes.isLiked(track.id)

        HStack(spacing: 12) {
            ArtworkView(url: track.highResArtwork, size: 50, cornerRadius: 12)

            VStack(alignment: .leading, spacing: 3) {
                Text(track.title)
                    .font(.system(size: 14.5, weight: .semibold))
                    .foregroundStyle(active ? AppTheme.m3Primary : AppTheme.m3OnSurface)
                    .lineLimit(1)
                Text("\(track.artist) • \(track.durationFormatted)")
                    .font(.system(size: 12))
                    .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                    .lineLimit(1)
            }
            Spacer()

            Button {
                let nowLiked = localLikes.toggle(track)
                if api.isLoggedIn {
                    Task { await api.setTrackLiked(track.id, liked: nowLiked) }
                }
            } label: {
                Image(systemName: liked ? "heart.fill" : "heart")
                    .font(.system(size: 17))
                    .foregroundStyle(liked ? AppTheme.m3Heart : AppTheme.m3OnSurfaceVariant)
                    .padding(6)
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background {
            if isGlass {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(active ? AnyShapeStyle(AppTheme.m3PrimaryContainer.opacity(0.45)) : AnyShapeStyle(.ultraThinMaterial))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(.white.opacity(active ? 0.25 : 0.08), lineWidth: 0.6)
                    )
            } else {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(active ? AppTheme.m3PrimaryContainer.opacity(0.55) : AppTheme.m3SurfaceLow)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            player.play(track: track, in: queue, api: api)
        }
    }
}

struct HomeTabView: View {
    let isGlass: Bool
    @EnvironmentObject var api: SoundCloudAPI
    @EnvironmentObject var player: AudioPlayer

    @State private var genre: String = "all-music"
    @State private var tracks: [Track] = []
    @State private var loading: Bool = false

    private let genres = [
        ("all-music", "Все"),
        ("hiphoprap", "Hip-Hop"),
        ("danceedm", "Electronic"),
        ("phonk", "Phonk"),
        ("trap", "Trap"),
        ("rock", "Rock"),
        ("pop", "Pop"),
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(genres, id: \.0) { key, label in
                                let active = genre == key
                                Button {
                                    genre = key
                                    Task { await load() }
                                } label: {
                                    Text(label)
                                        .font(.system(size: 13, weight: active ? .semibold : .medium))
                                        .foregroundStyle(active ? AppTheme.m3OnPrimary : AppTheme.m3OnSurface)
                                        .padding(.horizontal, 14)
                                        .padding(.vertical, 8)
                                        .background(
                                            active ? AnyShapeStyle(AppTheme.m3Primary)
                                                : (isGlass ? AnyShapeStyle(.ultraThinMaterial) : AnyShapeStyle(AppTheme.m3SurfaceHigh)),
                                            in: Capsule()
                                        )
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 16)
                    }

                    if loading && tracks.isEmpty {
                        ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
                    } else if !tracks.isEmpty {
                        Text("В тренде")
                            .font(.title3.bold())
                            .padding(.horizontal, 16)

                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 12) {
                                ForEach(tracks.prefix(10)) { track in
                                    VStack(alignment: .leading, spacing: 6) {
                                        ArtworkView(url: track.highResArtwork, size: 148, cornerRadius: 16)
                                        Text(track.title)
                                            .font(.system(size: 13.5, weight: .semibold))
                                            .lineLimit(1)
                                        Text(track.artist)
                                            .font(.system(size: 12))
                                            .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                                            .lineLimit(1)
                                    }
                                    .frame(width: 148)
                                    .padding(8)
                                    .background {
                                        if isGlass {
                                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                                .fill(.ultraThinMaterial)
                                                .overlay(
                                                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                                                        .stroke(.white.opacity(0.12), lineWidth: 0.6)
                                                )
                                        } else {
                                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                                .fill(AppTheme.m3SurfaceLow)
                                        }
                                    }
                                    .onTapGesture {
                                        player.play(track: track, in: tracks, api: api)
                                    }
                                }
                            }
                            .padding(.horizontal, 16)
                        }

                        Text("Все треки")
                            .font(.title3.bold())
                            .padding(.horizontal, 16)

                        LazyVStack(spacing: 8) {
                            ForEach(tracks) { track in
                                TrackRow(track: track, queue: tracks, isGlass: isGlass)
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                }
                .padding(.vertical, 12)
            }
            .navigationTitle("ShadowCloud")
            .refreshable { await load() }
            .task {
                if tracks.isEmpty { await load() }
            }
        }
        .scrollContentBackground(.hidden)
    }

    private func load() async {
        loading = true
        tracks = await api.fetchCharts(genre: genre, limit: 30)
        loading = false
    }
}

struct SearchTabView: View {
    let isGlass: Bool
    @EnvironmentObject var api: SoundCloudAPI
    @State private var query: String = ""
    @State private var results: [Track] = []
    @State private var loading: Bool = false

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(spacing: 8) {
                    if loading {
                        ProgressView().padding(.top, 30)
                    } else if results.isEmpty {
                        Text("Введите запрос для поиска треков")
                            .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                            .padding(.top, 40)
                    } else {
                        ForEach(results) { track in
                            TrackRow(track: track, queue: results, isGlass: isGlass)
                        }
                    }
                }
                .padding(16)
            }
            .navigationTitle("Поиск")
            .searchable(text: $query, prompt: "Трек или исполнитель")
            .onSubmit(of: .search) {
                Task {
                    guard !query.trimmingCharacters(in: .whitespaces).isEmpty else { return }
                    loading = true
                    results = await api.searchTracks(query)
                    loading = false
                }
            }
        }
    }
}

struct LibraryTabView: View {
    let isGlass: Bool
    @EnvironmentObject var api: SoundCloudAPI
    @EnvironmentObject var player: AudioPlayer
    @EnvironmentObject var localLikes: LocalLikesStore

    @State private var subTab: Int = 0
    @State private var remoteLikes: [Track] = []
    @State private var playlists: [Playlist] = []

    private var displayedLikes: [Track] {
        var seen = Set<Int64>()
        var merged: [Track] = []
        for t in localLikes.tracks + remoteLikes {
            if seen.insert(t.id).inserted { merged.append(t) }
        }
        return merged
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 12) {
                Picker("", selection: $subTab) {
                    Text("Лайки (\(displayedLikes.count))").tag(0)
                    Text("Плейлисты").tag(1)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)

                ScrollView {
                    if subTab == 0 {
                        let list = displayedLikes
                        VStack(spacing: 10) {
                            if !list.isEmpty {
                                HStack(spacing: 10) {
                                    Button {
                                        player.play(track: list[0], in: list, api: api)
                                    } label: {
                                        Label("Слушать", systemImage: "play.fill")
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(AppTheme.m3OnPrimary)
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 10)
                                            .background(AppTheme.m3Primary, in: Capsule())
                                    }
                                    Button {
                                        let shuf = list.shuffled()
                                        player.shuffle = true
                                        player.play(track: shuf[0], in: shuf, api: api)
                                    } label: {
                                        Label("Перемешать", systemImage: "shuffle")
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(AppTheme.m3OnSurface)
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 10)
                                            .background(AppTheme.m3PrimaryContainer, in: Capsule())
                                    }
                                }
                            } else {
                                Text("Ставьте лайки ♥ на треки — они сохраняются локально даже без аккаунта")
                                    .font(.subheadline)
                                    .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                                    .multilineTextAlignment(.center)
                                    .padding(.top, 36)
                            }
                            LazyVStack(spacing: 8) {
                                ForEach(list) { track in
                                    TrackRow(track: track, queue: list, isGlass: isGlass)
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                    } else {
                        if !api.isLoggedIn {
                            Text("Войдите в аккаунт во вкладке «Настройки», чтобы видеть плейлисты")
                                .font(.subheadline)
                                .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                                .multilineTextAlignment(.center)
                                .padding(32)
                        } else {
                            LazyVStack(spacing: 8) {
                                ForEach(playlists) { p in
                                    NavigationLink {
                                        PlaylistDetailView(playlist: p, isGlass: isGlass)
                                    } label: {
                                        HStack(spacing: 12) {
                                            ArtworkView(url: p.artworkUrl, size: 50, cornerRadius: 12)
                                            VStack(alignment: .leading, spacing: 3) {
                                                Text(p.title)
                                                    .font(.system(size: 14.5, weight: .semibold))
                                                    .foregroundStyle(AppTheme.m3OnSurface)
                                                    .lineLimit(1)
                                                Text("\(p.trackCount) треков")
                                                    .font(.system(size: 12))
                                                    .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                                            }
                                            Spacer()
                                            Image(systemName: "chevron.right")
                                                .foregroundStyle(AppTheme.m3OnSurfaceVariant)
                                        }
                                        .padding(10)
                                        .background(
                                            isGlass ? AnyShapeStyle(.ultraThinMaterial) : AnyShapeStyle(AppTheme.m3SurfaceLow),
                                            in: RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        )
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                            .padding(.horizontal, 16)
                        }
                    }
                }
            }
            .navigationTitle("Медиатека")
            .task(id: api.oauthToken) {
                if api.isLoggedIn {
                    remoteLikes = await api.fetchLikedTracks()
                    playlists = await api.fetchMyPlaylists()
                }
            }
        }
    }
}

struct PlaylistDetailView: View {
    let playlist: Playlist
    let isGlass: Bool
    @EnvironmentObject var api: SoundCloudAPI
    @EnvironmentObject var player: AudioPlayer
    @State private var tracks: [Track] = []

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                if !tracks.isEmpty {
                    HStack(spacing: 10) {
                        Button {
                            player.play(track: tracks[0], in: tracks, api: api)
                        } label: {
                            Label("Слушать", systemImage: "play.fill")
                                .frame(maxWidth: .infinity).padding(.vertical, 10)
                                .background(AppTheme.m3Primary, in: Capsule())
                                .foregroundStyle(AppTheme.m3OnPrimary)
                        }
                        Button {
                            let shuf = tracks.shuffled()
                            player.shuffle = true
                            player.play(track: shuf[0], in: shuf, api: api)
                        } label: {
                            Label("Перемешать", systemImage: "shuffle")
                                .frame(maxWidth: .infinity).padding(.vertical, 10)
                                .background(AppTheme.m3PrimaryContainer, in: Capsule())
                                .foregroundStyle(AppTheme.m3OnSurface)
                        }
                    }
                }
                LazyVStack(spacing: 8) {
                    ForEach(tracks) { t in
                        TrackRow(track: t, queue: tracks, isGlass: isGlass)
                    }
                }
            }
            .padding(16)
        }
        .navigationTitle(playlist.title)
        .task {
            tracks = await api.fetchPlaylistTracks(playlistId: playlist.id)
        }
    }
}

struct SettingsTabView: View {
    @Binding var uiStyleRaw: String
    @Binding var languageRaw: String
    let isGlass: Bool
    @EnvironmentObject var api: SoundCloudAPI
    @State private var tokenInput: String = ""

    private var lang: AppLanguage { AppLanguage(rawValue: languageRaw) ?? .system }

    var body: some View {
        NavigationStack {
            Form {
                Section(lang.tr("Язык интерфейса", "App Language")) {
                    Picker(lang.tr("Язык", "Language"), selection: $languageRaw) {
                        ForEach(AppLanguage.allCases) { item in
                            Text(item.label).tag(item.rawValue)
                        }
                    }
                    .pickerStyle(.segmented)
                    Text(lang.tr("Авто: русский для RU, английский для остальных языков", "Auto: Russian for RU locale, English otherwise"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Section(lang.tr("Стиль интерфейса", "Interface Style")) {
                    Picker(lang.tr("Дизайн", "Design"), selection: $uiStyleRaw) {
                        ForEach(UiStyle.allCases) { style in
                            Text(style.label).tag(style.rawValue)
                        }
                    }
                    .pickerStyle(.segmented)
                    Text(isGlass ? lang.tr("Полупрозрачные вкладки Liquid Glass (по умолчанию для iPhone)", "Translucent Liquid Glass tabs (iPhone default)") : lang.tr("Классический дизайн Material Design 3 Purple (Android)", "Classic Material Design 3 Purple (Android)"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Section(lang.tr("Аккаунт SoundCloud", "SoundCloud Account")) {
                    if api.isLoggedIn {
                        HStack {
                            Text(lang.tr("Аккаунт", "Account"))
                            Spacer()
                            Text(api.username ?? lang.tr("Подключён", "Connected")).foregroundStyle(.secondary)
                        }
                        Button(lang.tr("Выйти", "Sign out"), role: .destructive) {
                            api.logout()
                        }
                    } else {
                        Button {
                            api.startOAuthLogin()
                        } label: {
                            Label(lang.tr("Войти через SoundCloud (OAuth 2.0)", "Sign in with SoundCloud (OAuth 2.0)"), systemImage: "person.badge.key.fill")
                        }
                        TextField(lang.tr("Или вставьте OAuth-токен (2-...)", "Or paste OAuth token (2-...)"), text: $tokenInput)
                        Button(lang.tr("Войти по токену", "Sign in with token")) {
                            Task { await api.loginWithToken(tokenInput) }
                        }
                    }
                    if !api.statusMessage.isEmpty {
                        Text(api.statusMessage).font(.caption).foregroundStyle(AppTheme.m3Primary)
                    }
                }

                Section(lang.tr("О приложении", "About")) {
                    HStack {
                        Text("ShadowCloud iOS")
                        Spacer()
                        Text("v\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.2.1")")
                            .foregroundStyle(.secondary)
                    }
                    Text(lang.tr("Неподписанная сборка для SideStore / AltStore / TrollStore.", "Unsigned build for SideStore / AltStore / TrollStore."))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Настройки")
        }
    }
}

struct MiniPlayerView: View {
    let track: Track
    let isGlass: Bool
    let onExpand: () -> Void
    @EnvironmentObject var player: AudioPlayer

    var body: some View {
        HStack(spacing: 12) {
            ArtworkView(url: track.highResArtwork, size: 42, cornerRadius: 10)
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title)
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                Text(player.errorMessage ?? track.artist)
                    .font(.system(size: 11.5))
                    .foregroundStyle(player.errorMessage != nil ? .red : .white.opacity(0.72))
                    .lineLimit(1)
            }
            Spacer()
            Button {
                player.togglePlayPause()
            } label: {
                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 18))
                    .foregroundStyle(.white)
                    .frame(width: 34, height: 34)
            }
            Button {
                player.playOffset(1)
            } label: {
                Image(systemName: "forward.fill")
                    .font(.system(size: 17))
                    .foregroundStyle(.white)
                    .frame(width: 34, height: 34)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background {
            if isGlass {
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .fill(.ultraThinMaterial)
                    .overlay(
                        RoundedRectangle(cornerRadius: 20, style: .continuous)
                            .stroke(.white.opacity(0.22), lineWidth: 0.7)
                    )
            } else {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(AppTheme.m3SurfaceHigh)
                    .padding(.horizontal, 8)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture(perform: onExpand)
    }
}

struct NowPlayingSheet: View {
    let isGlass: Bool
    @EnvironmentObject var api: SoundCloudAPI
    @EnvironmentObject var player: AudioPlayer
    @EnvironmentObject var localLikes: LocalLikesStore
    @Environment(\.dismiss) private var dismiss
    @State private var showQueue = false

    var body: some View {
        let track = player.currentTrack
        NavigationStack {
            VStack(spacing: 20) {
                if let track {
                    Spacer(minLength: 8)
                    ArtworkView(url: track.highResArtwork, size: 280, cornerRadius: 26)
                        .shadow(color: AppTheme.m3PrimaryContainer.opacity(0.55), radius: 24, y: 10)

                    VStack(spacing: 4) {
                        Text(track.title)
                            .font(.title2.bold())
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                        Text(track.artist)
                            .font(.subheadline)
                            .foregroundStyle(AppTheme.m3Primary)
                    }
                    .padding(.horizontal, 24)

                    VStack(spacing: 4) {
                        Slider(
                            value: Binding(
                                get: { player.positionSec },
                                set: { player.seek(to: $0) }
                            ),
                            in: 0...max(player.durationSec, 1)
                        )
                        .tint(AppTheme.m3Primary)
                        HStack {
                            Text(fmt(player.positionSec)).font(.caption).foregroundStyle(.secondary)
                            Spacer()
                            Text(fmt(player.durationSec)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .padding(.horizontal, 24)

                    HStack(spacing: 28) {
                        Button {
                            player.shuffleQueue()
                        } label: {
                            Image(systemName: "shuffle")
                                .font(.title3)
                                .foregroundStyle(player.shuffle ? AppTheme.m3Primary : .white.opacity(0.75))
                        }
                        Button {
                            player.playOffset(-1)
                        } label: {
                            Image(systemName: "backward.fill").font(.title2)
                        }
                        Button {
                            player.togglePlayPause()
                        } label: {
                            Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                .font(.title)
                                .foregroundStyle(AppTheme.m3OnPrimary)
                                .frame(width: 68, height: 68)
                                .background(AppTheme.m3Primary, in: Circle())
                        }
                        Button {
                            player.playOffset(1)
                        } label: {
                            Image(systemName: "forward.fill").font(.title2)
                        }
                        Button {
                            let liked = localLikes.toggle(track)
                            if api.isLoggedIn {
                                Task { await api.setTrackLiked(track.id, liked: liked) }
                            }
                        } label: {
                            let liked = localLikes.isLiked(track.id)
                            Image(systemName: liked ? "heart.fill" : "heart")
                                .font(.title3)
                                .foregroundStyle(liked ? AppTheme.m3Heart : .white.opacity(0.75))
                        }
                    }
                    .foregroundStyle(.white)

                    Spacer()

                    Button {
                        showQueue = true
                    } label: {
                        Label("Очередь (\(player.queue.count))", systemImage: "list.bullet")
                            .padding(.horizontal, 18)
                            .padding(.vertical, 10)
                            .background(
                                isGlass ? AnyShapeStyle(.ultraThinMaterial) : AnyShapeStyle(AppTheme.m3SurfaceHigh),
                                in: Capsule()
                            )
                    }
                    .foregroundStyle(.white)
                    .padding(.bottom, 12)
                }
            }
            .background(AppTheme.m3Bg.ignoresSafeArea())
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { dismiss() } label: {
                        Image(systemName: "chevron.down")
                    }
                }
            }
            .sheet(isPresented: $showQueue) {
                NavigationStack {
                    List {
                        ForEach(Array(player.queue.enumerated()), id: \.offset) { idx, t in
                            HStack {
                                ArtworkView(url: t.highResArtwork, size: 42, cornerRadius: 8)
                                VStack(alignment: .leading) {
                                    Text(t.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(idx == player.currentIndex ? AppTheme.m3Primary : .white)
                                        .lineLimit(1)
                                    Text(t.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                            .contentShape(Rectangle())
                            .onTapGesture { player.jumpTo(idx) }
                        }
                        .onMove { src, dst in
                            player.moveQueue(from: src, to: dst)
                        }
                        .onDelete { offsets in
                            for idx in offsets.sorted(by: >) {
                                player.removeFromQueue(at: idx)
                            }
                        }
                    }
                    .environment(\.editMode, .constant(.active))
                    .navigationTitle("Очередь")
                    .toolbar {
                        ToolbarItem(placement: .topBarTrailing) {
                            Button {
                                player.shuffleQueue()
                            } label: {
                                Image(systemName: "shuffle")
                            }
                        }
                    }
                }
            }
        }
    }

    private func fmt(_ sec: Double) -> String {
        let s = max(0, Int(sec))
        return String(format: "%d:%02d", s / 60, s % 60)
    }
}
