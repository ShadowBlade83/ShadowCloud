package com.shadowcloud.app.data

import kotlinx.serialization.Serializable

@Serializable
data class Transcoding(
    val url: String,
    val protocol: String,
    val mimeType: String,
    val preset: String = ""
) {
    private fun isMp3(): Boolean =
        mimeType == "audio/mpeg" || mimeType.startsWith("audio/mpeg;")

    /**
     * Higher rank is better. Ported directly from soundiya's `Transcoding::rank()`.
     */
    fun rank(preferHighQuality: Boolean = true): Pair<Int, StreamCodec>? {
        val proto = protocol.lowercase()
        val mime = mimeType.lowercase()
        // Never attempt DRM-encrypted streams (Go+ only).
        if (proto.contains("encrypted") || mime.contains("encrypted")) return null
        val hls = proto == "hls"
        return when {
            hls && mime.startsWith("audio/mp4") && preset.startsWith("aac_") -> {
                val kbps = preset.removePrefix("aac_").trimEnd('k').toIntOrNull() ?: 0
                val score = if (preferHighQuality) 1000 + kbps else 1000 - kbps
                score to StreamCodec.AAC
            }
            hls && mime.startsWith("audio/mp4") -> 950 to StreamCodec.AAC
            hls && (mime.contains("opus") || mime.startsWith("audio/ogg")) -> 600 to StreamCodec.OPUS
            isMp3() && proto == "progressive" -> 500 to StreamCodec.MP3
            isMp3() && hls -> 400 to StreamCodec.MP3
            else -> null
        }
    }
}

@Serializable
enum class StreamCodec { AAC, MP3, OPUS }

@Serializable
data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val artistId: Long = 0L,
    val artistAvatarUrl: String? = null,
    val artworkUrl: String? = null,
    val durationMs: Long = 0L,
    val playbackCount: Long = 0L,
    val likesCount: Long = 0L,
    val commentCount: Long = 0L,
    val genre: String = "",
    val permalinkUrl: String = "",
    val authorization: String = "",
    val transcodings: List<Transcoding> = emptyList()
) {
    fun highResArtwork(): String? = artworkUrl
        ?.replace("-large.", "-t500x500.")
        ?.replace("-t200x200.", "-t500x500.")
        ?.replace("http://", "https://")

    fun mediumArtwork(): String? = artworkUrl
        ?.replace("-large.", "-t300x300.")
        ?.replace("http://", "https://")
}

@Serializable
data class UserProfile(
    val id: Long,
    val username: String,
    val fullName: String = "",
    val avatarUrl: String? = null,
    val description: String = "",
    val followersCount: Long = 0L,
    val followingsCount: Long = 0L,
    val trackCount: Long = 0L,
    val city: String = "",
    val countryCode: String = "",
    val verified: Boolean = false
) {
    fun highResAvatar(): String? = avatarUrl
        ?.replace("-large.", "-t500x500.")
        ?.replace("http://", "https://")
}

@Serializable
data class Playlist(
    val id: Long,
    val title: String,
    val artist: String,
    val artistId: Long = 0L,
    val artworkUrl: String? = null,
    val trackCount: Int = 0,
    val durationMs: Long = 0L,
    val isAlbum: Boolean = false,
    val isSystemPlaylist: Boolean = false,
    val urn: String = "",
    val description: String = "",
    val tracks: List<Track> = emptyList()
) {
    fun effectiveUrn(): String =
        urn.ifBlank { "soundcloud:playlists:$id" }

    fun highResArtwork(): String? = artworkUrl
        ?.replace("-large.", "-t500x500.")
        ?.replace("http://", "https://")
}

@Serializable
data class Comment(
    val id: Long,
    val body: String,
    val timestampMs: Long,
    val username: String,
    val avatarUrl: String? = null
)

data class StreamInfo(
    val url: String,
    val hls: Boolean,
    val codec: StreamCodec
)

data class DiagnosticResult(
    val step: String,
    val ok: Boolean,
    val detail: String,
    val latencyMs: Long = 0L
)

sealed class ResolveResult {
    data class SingleTrack(val track: Track) : ResolveResult()
    data class PlaylistResult(val playlist: Playlist) : ResolveResult()
    data class UserResult(val user: UserProfile, val tracks: List<Track>) : ResolveResult()
}
