import AuthenticationServices
import CryptoKit
import Foundation
import UIKit

@MainActor
final class SoundCloudAPI: NSObject, ObservableObject, ASWebAuthenticationPresentationContextProviding {
    static let api = "https://api-v2.soundcloud.com"
    static let mobileApi = "https://api-mobile.soundcloud.com"
    static let authApi = "https://api-auth.soundcloud.com"
    static let authWeb = "https://secure.soundcloud.com/web-auth"
    static let clientId = "SSdQ80vM8nLPhbDBylHl2JFK6ElhBr9B"
    static let appId = 384050
    static let redirectUri = "sc://auth"

    private static let obfuscatedSecret = "Pg0bIiANHi88RxlgQWAnFAcyAR4kMgYlMGMYL20eMGs="
    private static let obfuscatorKey = "VkIjYfvMq2U4v0IdSD1vtjuncSVbXnhZtOloUMiR773TMhx1yeYhN8YLnkrx"

    @Published var oauthToken: String? = UserDefaults.standard.string(forKey: "sc_oauth_token")
    @Published var refreshToken: String? = UserDefaults.standard.string(forKey: "sc_refresh_token")
    @Published var username: String? = UserDefaults.standard.string(forKey: "sc_username")
    @Published var statusMessage: String = ""

    private var authSession: ASWebAuthenticationSession?

    var isLoggedIn: Bool { !(oauthToken ?? "").isEmpty }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first { $0.isKeyWindow } ?? ASPresentationAnchor()
    }

    private func base64Url(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private func deobfuscateSecret() -> String {
        guard let decoded = Data(base64Encoded: Self.obfuscatedSecret) else { return "" }
        let keyBytes = Array(Self.obfuscatorKey.utf8)
        let out = decoded.enumerated().map { idx, b in
            idx < keyBytes.count ? b ^ keyBytes[idx] : b
        }
        return String(bytes: out, encoding: .utf8) ?? ""
    }

    private func authSignatureHeader() -> String {
        let raw = Data("\(Self.clientId):\(deobfuscateSecret())".utf8)
        return base64Url(Data(SHA256.hash(data: raw)))
    }

    func startOAuthLogin() {
        var bytes = [UInt8](repeating: 0, count: 32)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let verifier = base64Url(Data(bytes))
        let challenge = base64Url(Data(SHA256.hash(data: Data(verifier.utf8))))
        let deviceId = UserDefaults.standard.string(forKey: "sc_device_id") ?? {
            let id = UUID().uuidString
            UserDefaults.standard.set(id, forKey: "sc_device_id")
            return id
        }()

        var comps = URLComponents(string: Self.authWeb)!
        comps.queryItems = [
            URLQueryItem(name: "client_id", value: Self.clientId),
            URLQueryItem(name: "app_id", value: "\(Self.appId)"),
            URLQueryItem(name: "device_id", value: deviceId),
            URLQueryItem(name: "start_view", value: "sign_in"),
            URLQueryItem(name: "redirect_uri", value: Self.redirectUri),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "ui_evo", value: "true"),
            URLQueryItem(name: "stand_alone", value: "true"),
            URLQueryItem(name: "tracking", value: "local"),
            URLQueryItem(name: "show_confirmation", value: "true"),
            URLQueryItem(name: "theme", value: "dark"),
            URLQueryItem(name: "locale", value: "ru"),
        ]
        guard let url = comps.url else { return }

        let session = ASWebAuthenticationSession(url: url, callbackURLScheme: "sc") { [weak self] callbackUrl, error in
            guard let self else { return }
            if let error {
                Task { @MainActor in self.statusMessage = "Вход отменён: \(error.localizedDescription)" }
                return
            }
            guard let callbackUrl,
                  let items = URLComponents(url: callbackUrl, resolvingAgainstBaseURL: false)?.queryItems,
                  let code = items.first(where: { $0.name == "code" })?.value else {
                Task { @MainActor in self.statusMessage = "Код авторизации не найден" }
                return
            }
            Task { await self.exchangeCode(code: code, verifier: verifier) }
        }
        session.presentationContextProvider = self
        session.prefersEphemeralWebBrowserSession = false
        authSession = session
        session.start()
    }

    func exchangeCode(code: String, verifier: String) async {
        guard let url = URL(string: "\(Self.authApi)/oauth/token") else { return }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.setValue(authSignatureHeader(), forHTTPHeaderField: "Authorization")
        let body = [
            "grant_type=authorization_code",
            "client_id=\(Self.clientId)",
            "code=\(code.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? code)",
            "redirect_uri=\(Self.redirectUri.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? Self.redirectUri)",
            "code_verifier=\(verifier)",
        ].joined(separator: "&")
        req.httpBody = Data(body.utf8)

        do {
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
                  let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let access = json["access_token"] as? String else {
                statusMessage = "Ошибка OAuth обмена"
                return
            }
            saveTokens(access: access, refresh: json["refresh_token"] as? String)
            if let me = await fetchMe() {
                username = me
                UserDefaults.standard.set(me, forKey: "sc_username")
            }
            statusMessage = "Вход выполнен"
        } catch {
            statusMessage = "Ошибка сети: \(error.localizedDescription)"
        }
    }

    func loginWithToken(_ raw: String) async {
        let token = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !token.isEmpty else { return }
        saveTokens(access: token, refresh: nil)
        if let me = await fetchMe() {
            username = me
            UserDefaults.standard.set(me, forKey: "sc_username")
            statusMessage = "Вы вошли как \(me)"
        } else {
            logout()
            statusMessage = "Токен отклонён"
        }
    }

    private func saveTokens(access: String, refresh: String?) {
        oauthToken = access
        UserDefaults.standard.set(access, forKey: "sc_oauth_token")
        if let refresh, !refresh.isEmpty {
            refreshToken = refresh
            UserDefaults.standard.set(refresh, forKey: "sc_refresh_token")
        }
    }

    func logout() {
        oauthToken = nil
        refreshToken = nil
        username = nil
        UserDefaults.standard.removeObject(forKey: "sc_oauth_token")
        UserDefaults.standard.removeObject(forKey: "sc_refresh_token")
        UserDefaults.standard.removeObject(forKey: "sc_username")
    }

    private func getJson(_ urlStr: String, params: [String: String] = [:]) async -> Any? {
        guard var comps = URLComponents(string: urlStr) else { return nil }
        var items = comps.queryItems ?? []
        items.append(URLQueryItem(name: "client_id", value: Self.clientId))
        for (k, v) in params {
            items.append(URLQueryItem(name: k, value: v))
        }
        comps.queryItems = items
        guard let url = comps.url else { return nil }
        var req = URLRequest(url: url)
        req.timeoutInterval = 18
        if let tok = oauthToken, !tok.isEmpty {
            req.setValue("OAuth \(tok)", forHTTPHeaderField: "Authorization")
        }
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200...299).contains(http.statusCode) else { return nil }
        return try? JSONSerialization.jsonObject(with: data)
    }

    func fetchMe() async -> String? {
        guard let obj = await getJson("\(Self.api)/me") as? [String: Any] else { return nil }
        return obj["username"] as? String
    }

    func fetchCharts(genre: String = "all-music", limit: Int = 30) async -> [Track] {
        let obj: [String: Any]?
        if genre == "all-music" {
            obj = await getJson("\(Self.api)/charts", params: [
                "kind": "trending",
                "genre": "soundcloud:genres:all-music",
                "limit": "\(limit)"
            ]) as? [String: Any]
            let items = (obj?["collection"] as? [[String: Any]] ?? []).compactMap { $0["track"] as? [String: Any] }
            return parseTracks(items)
        } else {
            obj = await getJson("\(Self.api)/search/tracks", params: [
                "q": genre,
                "limit": "\(limit)"
            ]) as? [String: Any]
            return parseTracks(obj?["collection"] as? [[String: Any]] ?? [])
        }
    }

    func searchTracks(_ query: String, limit: Int = 30) async -> [Track] {
        guard let obj = await getJson("\(Self.api)/search/tracks", params: [
            "q": query,
            "limit": "\(limit)"
        ]) as? [String: Any] else { return [] }
        return parseTracks(obj["collection"] as? [[String: Any]] ?? [])
    }

    func fetchLikedTracks(limit: Int = 50) async -> [Track] {
        guard isLoggedIn,
              let obj = await getJson("\(Self.api)/me/likes", params: ["limit": "\(limit)"]) as? [String: Any] else {
            return []
        }
        let items = (obj["collection"] as? [[String: Any]] ?? []).compactMap { $0["track"] as? [String: Any] }
        return parseTracks(items)
    }

    func fetchMyPlaylists(limit: Int = 50) async -> [Playlist] {
        guard isLoggedIn,
              let obj = await getJson("\(Self.api)/me/library/all", params: ["limit": "\(limit)"]) as? [String: Any] else {
            return []
        }
        let items = obj["collection"] as? [[String: Any]] ?? []
        return items.compactMap { item in
            let p = (item["playlist"] as? [String: Any]) ?? item
            guard let id = (p["id"] as? NSNumber)?.int64Value else { return nil }
            let user = p["user"] as? [String: Any]
            let art = (p["artwork_url"] as? String) ?? (p["calculated_artwork_url"] as? String)
            return Playlist(
                id: id,
                title: (p["title"] as? String) ?? "Плейлист",
                artist: (user?["username"] as? String) ?? "Unknown",
                trackCount: (p["track_count"] as? NSNumber)?.intValue ?? 0,
                artworkUrl: art,
                urn: (p["urn"] as? String) ?? "soundcloud:playlists:\(id)"
            )
        }
    }

    func fetchPlaylistTracks(playlistId: Int64) async -> [Track] {
        guard let obj = await getJson("\(Self.api)/playlists/\(playlistId)") as? [String: Any] else { return [] }
        let items = obj["tracks"] as? [[String: Any]] ?? []
        var full: [Int64: [String: Any]] = [:]
        var missing: [Int64] = []
        var order: [Int64] = []

        for item in items {
            guard let id = (item["id"] as? NSNumber)?.int64Value else { continue }
            order.append(id)
            if (item["media"] as? [String: Any])?["transcodings"] != nil {
                full[id] = item
            } else {
                missing.append(id)
            }
        }

        for start in stride(from: 0, to: missing.count, by: 50) {
            let chunk = Array(missing[start..<min(start + 50, missing.count)])
            let ids = chunk.map(String.init).joined(separator: ",")
            if let arr = await getJson("\(Self.api)/tracks", params: ["ids": ids]) as? [[String: Any]] {
                for t in arr {
                    if let id = (t["id"] as? NSNumber)?.int64Value {
                        full[id] = t
                    }
                }
            }
        }
        return parseTracks(order.compactMap { full[$0] })
    }

    func setTrackLiked(_ trackId: Int64, liked: Bool) async {
        guard let tok = oauthToken, !tok.isEmpty else { return }
        let endpoint = liked ? "/likes/tracks/create" : "/likes/tracks/delete"
        guard let url = URL(string: "\(Self.mobileApi)\(endpoint)") else { return }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("OAuth \(tok)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let body: [String: Any] = ["likes": [["target_urn": "soundcloud:tracks:\(trackId)"]]]
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)
        _ = try? await URLSession.shared.data(for: req)
    }

    func resolveStreamURL(for track: Track) async -> URL? {
        let ranked = track.transcodings.compactMap { t -> (Int, Transcoding)? in
            let p = t.protocolName.lowercased()
            let m = t.mime.lowercased()
            if p.contains("encrypted") || m.contains("mpegurl") { return nil }
            let score: Int
            if p == "progressive" && m.hasPrefix("audio/mpeg") { score = 100 }
            else if p == "hls" && m.hasPrefix("audio/mpeg") { score = 80 }
            else if p == "hls" && m.hasPrefix("audio/mp4") && t.preset.contains("160") { score = 75 }
            else if p == "hls" && m.hasPrefix("audio/mp4") { score = 70 }
            else if p == "progressive" { score = 50 }
            else { return nil }
            return (score, t)
        }.sorted { $0.0 > $1.0 }

        for (_, tr) in ranked {
            var params: [String: String] = [:]
            if !track.authorization.isEmpty {
                params["track_authorization"] = track.authorization
            }
            if let obj = await getJson(tr.url, params: params) as? [String: Any],
               let u = obj["url"] as? String,
               let url = URL(string: u) {
                return url
            }
        }
        return nil
    }

    private func parseTracks(_ items: [[String: Any]]) -> [Track] {
        items.compactMap { v in
            guard let id = (v["id"] as? NSNumber)?.int64Value else { return nil }
            let policy = (v["policy"] as? String) ?? ""
            if policy == "BLOCK" || policy == "SNIP" { return nil }
            let rawTrans = (v["media"] as? [String: Any])?["transcodings"] as? [[String: Any]] ?? []
            let transcodings = rawTrans.compactMap { t -> Transcoding? in
                guard let url = t["url"] as? String,
                      let fmt = t["format"] as? [String: Any],
                      let proto = fmt["protocol"] as? String,
                      let mime = fmt["mime_type"] as? String else { return nil }
                return Transcoding(
                    url: url,
                    protocolName: proto,
                    mime: mime,
                    preset: (t["preset"] as? String) ?? ""
                )
            }
            let playable = transcodings.contains {
                let p = $0.protocolName.lowercased()
                let m = $0.mime.lowercased()
                return !p.contains("encrypted") && !m.contains("mpegurl") && (p == "progressive" || p == "hls")
            }
            guard playable else { return nil }
            let user = v["user"] as? [String: Any]
            let art = (v["artwork_url"] as? String) ?? (user?["avatar_url"] as? String)
            let dur = (v["full_duration"] as? NSNumber)?.int64Value ?? (v["duration"] as? NSNumber)?.int64Value ?? 0
            return Track(
                id: id,
                title: (v["title"] as? String) ?? "Unknown",
                artist: (user?["username"] as? String) ?? "Unknown",
                durationMs: dur,
                artworkUrl: art,
                authorization: (v["track_authorization"] as? String) ?? "",
                transcodings: transcodings
            )
        }
    }
}
