import AVFoundation
import Foundation
import MediaPlayer

@MainActor
final class AudioPlayer: ObservableObject {
    @Published var currentTrack: Track?
    @Published var queue: [Track] = []
    @Published var currentIndex: Int = 0
    @Published var isPlaying: Bool = false
    @Published var isLoading: Bool = false
    @Published var positionSec: Double = 0
    @Published var durationSec: Double = 0
    @Published var shuffle: Bool = false
    @Published var errorMessage: String?

    private var player: AVPlayer?
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?

    init() {
        configureAudioSession()
        configureRemoteCommands()
    }

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.resume() }
            return .success
        }
        center.pauseCommand.isEnabled = true
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.pause() }
            return .success
        }
        center.nextTrackCommand.isEnabled = true
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.playOffset(1) }
            return .success
        }
        center.previousTrackCommand.isEnabled = true
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.playOffset(-1) }
            return .success
        }
        center.changePlaybackPositionCommand.isEnabled = true
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let ev = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            Task { @MainActor in self?.seek(to: ev.positionTime) }
            return .success
        }
    }

    private weak var apiRef: SoundCloudAPI?

    func play(track: Track, in newQueue: [Track], api: SoundCloudAPI) {
        apiRef = api
        queue = newQueue.isEmpty ? [track] : newQueue
        currentIndex = queue.firstIndex(where: { $0.id == track.id }) ?? 0
        currentTrack = queue[currentIndex]
        durationSec = Double(track.durationMs) / 1000.0
        positionSec = 0
        errorMessage = nil
        isLoading = true

        Task {
            guard let url = await api.resolveStreamURL(for: track) else {
                isLoading = false
                errorMessage = "Поток недоступен"
                return
            }
            startPlayback(url: url, track: track)
        }
    }

    private func startPlayback(url: URL, track: Track) {
        cleanupObservers()
        let item = AVPlayerItem(url: url)
        let av = AVPlayer(playerItem: item)
        player = av

        let interval = CMTime(seconds: 0.4, preferredTimescale: 600)
        timeObserver = av.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            guard let self else { return }
            self.positionSec = time.seconds.isFinite ? max(0, time.seconds) : 0
            if let dur = self.player?.currentItem?.duration.seconds, dur.isFinite, dur > 0 {
                self.durationSec = dur
            }
            self.updateNowPlayingInfo()
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.playOffset(1) }
        }

        av.play()
        isPlaying = true
        isLoading = false
        updateNowPlayingInfo()
    }

    func togglePlayPause() {
        guard let player else { return }
        if isPlaying {
            player.pause()
            isPlaying = false
        } else {
            player.play()
            isPlaying = true
        }
        updateNowPlayingInfo()
    }

    func pause() {
        player?.pause()
        isPlaying = false
        updateNowPlayingInfo()
    }

    func resume() {
        player?.play()
        isPlaying = true
        updateNowPlayingInfo()
    }

    func seek(to seconds: Double) {
        let clamped = max(0, min(seconds, max(durationSec, 1)))
        positionSec = clamped
        player?.seek(to: CMTime(seconds: clamped, preferredTimescale: 600))
        updateNowPlayingInfo()
    }

    func playOffset(_ delta: Int) {
        guard !queue.isEmpty, let api = apiRef else { return }
        let next = (currentIndex + delta + queue.count) % queue.count
        play(track: queue[next], in: queue, api: api)
    }

    func jumpTo(_ index: Int) {
        guard queue.indices.contains(index), let api = apiRef else { return }
        play(track: queue[index], in: queue, api: api)
    }

    func moveQueue(from source: IndexSet, to destination: Int) {
        let curId = currentTrack?.id
        queue.move(fromOffsets: source, toOffset: destination)
        if let curId, let idx = queue.firstIndex(where: { $0.id == curId }) {
            currentIndex = idx
        }
    }

    func shuffleQueue() {
        guard queue.count > 1 else { return }
        if queue.indices.contains(currentIndex) {
            let cur = queue.remove(at: currentIndex)
            queue.shuffle()
            queue.insert(cur, at: 0)
            currentIndex = 0
        } else {
            queue.shuffle()
            currentIndex = 0
        }
        shuffle = true
    }

    func removeFromQueue(at index: Int) {
        guard queue.indices.contains(index), index != currentIndex else { return }
        queue.remove(at: index)
        if index < currentIndex { currentIndex -= 1 }
    }

    private func updateNowPlayingInfo() {
        guard let track = currentTrack else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPMediaItemPropertyPlaybackDuration: durationSec,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: positionSec,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        _ = track
    }

    private func cleanupObservers() {
        if let timeObserver {
            player?.removeTimeObserver(timeObserver)
            self.timeObserver = nil
        }
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
    }
}
