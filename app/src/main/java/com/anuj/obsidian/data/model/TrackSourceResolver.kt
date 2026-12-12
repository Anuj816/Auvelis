package com.anuj.obsidian.data.model

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.util.AlacAudioDecoder
import java.io.File

/**
 * Authoritative central source resolver for converting TrackLocation and DownloadedTrack
 * into playable Uris and Media3 MediaItems.
 */
object TrackSourceResolver {

    fun resolveUri(context: Context, location: TrackLocation, track: DownloadedTrack): Uri {
        return when (location) {
            is TrackLocation.MediaStore -> location.contentUri
            is TrackLocation.SAF -> location.safUri
            is TrackLocation.LocalFile -> {
                val file = File(location.absolutePath)
                if (file.exists()) {
                    Uri.fromFile(file)
                } else if (track.localFilePath.isNotBlank() && File(track.localFilePath).exists()) {
                    Uri.fromFile(File(track.localFilePath))
                } else {
                    Uri.EMPTY
                }
            }
            is TrackLocation.AppPrivateFile -> {
                val appFile = File(context.filesDir, location.relativePath)
                if (appFile.exists()) {
                    Uri.fromFile(appFile)
                } else {
                    val cacheFile = File(context.cacheDir, location.relativePath)
                    if (cacheFile.exists()) Uri.fromFile(cacheFile) else Uri.EMPTY
                }
            }
            is TrackLocation.RemoteUri -> {
                Uri.parse(upgradePublicHttpToHttps(location.url))
            }
        }
    }

    internal fun upgradePublicHttpToHttps(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return trimmed
        val host = runCatching { Uri.parse(trimmed).host.orEmpty() }.getOrDefault("")
        return if (isLiteralPrivateOrLocalHost(host)) trimmed else "https://" + trimmed.substring(7)
    }

    internal fun isLiteralPrivateOrLocalHost(host: String): Boolean {
        var start = 0
        var end = host.length
        while (start < end && host[start] <= ' ') start++
        while (end > start && host[end - 1] <= ' ') end--
        if (start < end && host[start] == '[') start++
        if (end > start && host[end - 1] == ']') end--
        val len = end - start
        if (len <= 0) return false

        // Hostname checks without lowercase/substring allocations
        if ((len == 9 && host.regionMatches(start, "localhost", 0, 9, ignoreCase = true)) ||
            (len >= 6 && host.regionMatches(end - 6, ".local", 0, 6, ignoreCase = true)) ||
            (len >= 4 && host.regionMatches(end - 4, ".lan", 0, 4, ignoreCase = true)) ||
            (len >= 10 && host.regionMatches(end - 10, ".home.arpa", 0, 10, ignoreCase = true))
        ) {
            return true
        }

        // Fast zero-alloc IPv6 literal checks (::1, fc00::/7, fd00::/8, fe80::/10, optional %zone)
        if (host.indexOf(':', start) in start until end) {
            val zoneIdx = host.indexOf('%', start)
            val ipEnd = if (zoneIdx in start until end) zoneIdx else end
            val ipLen = ipEnd - start
            if (ipLen < 3) return false
            // Verify every character in the IPv6 literal portion is valid hex, ':', or '.'
            for (i in start until ipEnd) {
                val ch = host[i]
                val valid = ch == ':' || ch == '.' || ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
                if (!valid) return false
            }
            if (ipLen == 3 && host[start] == ':' && host[start + 1] == ':' && host[start + 2] == '1') {
                return true
            }
            val c0 = host[start].lowercaseChar()
            if (c0 == 'f' && ipLen >= 4) {
                val c1 = host[start + 1].lowercaseChar()
                // fc00::/7 (fc00..fdff)
                if ((c1 == 'c' || c1 == 'd') &&
                    (host[start + 2] in '0'..'9' || host[start + 2].lowercaseChar() in 'a'..'f') &&
                    (host[start + 3] in '0'..'9' || host[start + 3].lowercaseChar() in 'a'..'f') &&
                    (ipLen == 4 || host[start + 4] == ':')
                ) {
                    return true
                }
                // fe80::/10 (fe80..febf)
                if (c1 == 'e' && ipLen >= 5) {
                    val c2 = host[start + 2].lowercaseChar()
                    val c3 = host[start + 3].lowercaseChar()
                    if ((c2 in '8'..'9' || c2 == 'a' || c2 == 'b') &&
                        (c3 in '0'..'9' || c3 in 'a'..'f') &&
                        host[start + 4] == ':'
                    ) {
                        return true
                    }
                }
            }
            return false
        }

        // Fast zero-alloc IPv4 dotted-quad parser (strictly 4 octets 0..255)
        var octetIdx = 0
        var octetVal = 0
        var digitsInOctet = 0
        var b0 = -1
        var b1 = -1
        for (i in start until end) {
            val ch = host[i]
            if (ch == '.') {
                if (digitsInOctet == 0 || octetIdx >= 3) return false
                if (octetIdx == 0) b0 = octetVal else if (octetIdx == 1) b1 = octetVal
                octetIdx++
                octetVal = 0
                digitsInOctet = 0
            } else if (ch in '0'..'9') {
                octetVal = octetVal * 10 + (ch - '0')
                if (octetVal > 255) return false
                digitsInOctet++
            } else {
                return false
            }
        }
        if (octetIdx != 3 || digitsInOctet == 0) return false
        return when {
            b0 == 10 -> true
            b0 == 127 -> true
            b0 == 169 && b1 == 254 -> true
            b0 == 172 && b1 in 16..31 -> true
            b0 == 192 && b1 == 168 -> true
            else -> false
        }
    }

    /**
     * Verifies a concrete resolved [java.net.InetAddress] belongs to a private, loopback,
     * link-local, or IPv6 ULA (`fc00::/7`) range — used to block DNS rebinding to public IPs
     * on private-LAN cleartext HTTP transports.
     */
    internal fun isPrivateOrLocalInetAddress(address: java.net.InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) {
            return true
        }
        val bytes = address.address ?: return false
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            return b0 == 10 ||
                b0 == 127 ||
                (b0 == 169 && b1 == 254) ||
                (b0 == 172 && b1 in 16..31) ||
                (b0 == 192 && b1 == 168)
        }
        if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // IPv6 ULA fc00::/7
            if ((b0 and 0xFE) == 0xFC) return true
            // IPv6 link-local fe80::/10
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
        }
        return false
    }

    fun resolveMediaItem(
        context: Context,
        location: TrackLocation,
        track: DownloadedTrack,
        expectedMediaId: String = track.id.toString()
    ): MediaItem {
        val uri = resolveUri(context, location, track)
        val directPath = FastAlbumArtHelper.resolveArtworkPathSync(context, track)
        val resolvedArtUri = when {
            directPath.startsWith("content://") -> directPath
            directPath.startsWith("http://", ignoreCase = true) || directPath.startsWith("https://", ignoreCase = true) ->
                upgradePublicHttpToHttps(directPath)
            directPath.startsWith("/") -> "file://$directPath"
            directPath.startsWith("file://") -> directPath
            track.albumArtUrl.startsWith("http://", ignoreCase = true) || track.albumArtUrl.startsWith("https://", ignoreCase = true) ->
                upgradePublicHttpToHttps(track.albumArtUrl)
            track.albumArtUrl.startsWith("content://") -> track.albumArtUrl
            track.albumArtUrl.startsWith("file://") -> track.albumArtUrl
            track.albumArtUrl.startsWith("/") -> "file://${track.albumArtUrl}"
            else -> "obsidian://art?trackId=${track.id}&art=${Uri.encode(track.albumArtUrl)}&path=${Uri.encode(track.localFilePath)}"
        }

        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)

        try {
            metadataBuilder.setArtworkUri(Uri.parse(resolvedArtUri))
        } catch (e: Exception) {
            android.util.Log.w("TrackSourceResolver", "Invalid artwork URI '$resolvedArtUri' for track ${track.id}: ${e.message}")
        }

        return MediaItem.Builder()
            .setUri(uri)
            .setMediaId(expectedMediaId)
            .setMediaMetadata(metadataBuilder.build())
            .setTag(track)
            .build()
    }

    fun resolveMediaItem(
        context: Context,
        queueEntry: QueueEntry
    ): MediaItem {
        return resolveMediaItem(
            context = context,
            location = queueEntry.location,
            track = queueEntry.track,
            expectedMediaId = queueEntry.entryId
        )
    }
}
