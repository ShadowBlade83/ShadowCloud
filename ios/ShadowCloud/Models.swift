import Foundation
import SwiftUI

enum AppLanguage: String, CaseIterable, Identifiable {
    case system = "system"
    case ru = "ru"
    case en = "en"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .system: return "System"
        case .ru: return "Русский"
        case .en: return "English"
        }
    }

    var isRussian: Bool {
        switch self {
        case .ru: return true
        case .en: return false
        case .system:
            return Locale.preferredLanguages.first?.lowercased().hasPrefix("ru") ?? false
        }
    }

    func tr(_ ru: String, _ en: String) -> String {
        isRussian ? ru : en
    }
}

enum UiStyle: String, CaseIterable, Identifiable {
    case iosLiquidGlass = "ios_glass"
    case androidMaterial = "material"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .iosLiquidGlass: return "iOS Liquid Glass"
        case .androidMaterial: return "Android Material 3"
        }
    }
}

struct Transcoding: Codable, Hashable {
    let url: String
    let protocolName: String
    let mime: String
    let preset: String
}

struct Track: Codable, Identifiable, Hashable {
    let id: Int64
    let title: String
    let artist: String
    let durationMs: Int64
    let artworkUrl: String?
    let authorization: String
    let transcodings: [Transcoding]

    var highResArtwork: String? {
        artworkUrl?
            .replacingOccurrences(of: "-large.", with: "-t500x500.")
            .replacingOccurrences(of: "-small.", with: "-t300x300.")
            .replacingOccurrences(of: "-tiny.", with: "-t300x300.")
    }

    var durationFormatted: String {
        let total = max(0, Int(durationMs / 1000))
        return String(format: "%d:%02d", total / 60, total % 60)
    }
}

struct Playlist: Codable, Identifiable, Hashable {
    let id: Int64
    let title: String
    let artist: String
    let trackCount: Int
    let artworkUrl: String?
    let urn: String
}

enum AppTheme {
    // Material You Purple (Dark) exact palette from Android Theme.kt
    static let m3Bg = Color(red: 0x14 / 255, green: 0x12 / 255, blue: 0x18 / 255)
    static let m3SurfaceLow = Color(red: 0x1D / 255, green: 0x1B / 255, blue: 0x20 / 255)
    static let m3SurfaceHigh = Color(red: 0x2B / 255, green: 0x29 / 255, blue: 0x30 / 255)
    static let m3Primary = Color(red: 0xCF / 255, green: 0xBC / 255, blue: 0xFF / 255)
    static let m3OnPrimary = Color(red: 0x38 / 255, green: 0x1E / 255, blue: 0x72 / 255)
    static let m3PrimaryContainer = Color(red: 0x4F / 255, green: 0x37 / 255, blue: 0x8A / 255)
    static let m3OnSurface = Color(red: 0xE6 / 255, green: 0xE0 / 255, blue: 0xE9 / 255)
    static let m3OnSurfaceVariant = Color(red: 0xCA / 255, green: 0xC4 / 255, blue: 0xCF / 255)
    static let m3Heart = Color(red: 0xEF / 255, green: 0xB8 / 255, blue: 0xC8 / 255)
}

@MainActor
final class LocalLikesStore: ObservableObject {
    @Published private(set) var tracks: [Track] = []
    private let key = "shadowcloud_local_likes_v1"

    init() {
        if let data = UserDefaults.standard.data(forKey: key),
           let decoded = try? JSONDecoder().decode([Track].self, from: data) {
            self.tracks = decoded
        }
    }

    var likedIds: Set<Int64> {
        Set(tracks.map(\.id))
    }

    func isLiked(_ id: Int64) -> Bool {
        tracks.contains { $0.id == id }
    }

    @discardableResult
    func toggle(_ track: Track) -> Bool {
        if let idx = tracks.firstIndex(where: { $0.id == track.id }) {
            tracks.remove(at: idx)
            save()
            return false
        } else {
            tracks.insert(track, at: 0)
            save()
            return true
        }
    }

    private func save() {
        if let data = try? JSONEncoder().encode(tracks) {
            UserDefaults.standard.set(data, forKey: key)
        }
    }
}
