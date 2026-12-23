import SwiftUI

@main
struct ShadowCloudApp: App {
    @StateObject private var api = SoundCloudAPI()
    @StateObject private var player = AudioPlayer()
    @StateObject private var localLikes = LocalLikesStore()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(api)
                .environmentObject(player)
                .environmentObject(localLikes)
                .preferredColorScheme(.dark)
        }
    }
}
