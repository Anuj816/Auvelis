package com.anuj.obsidian.data.remote.nas

import android.util.Base64
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLDecoder

/**
 * WebDAV Client for Nextcloud, ownCloud, Synology, TrueNAS, and standard WebDAV audio shares.
 */
class WebDavClient(
    val serverUrl: String,
    val username: String = "",
    val password: String = ""
) {
    private companion object {
        val AUDIO_EXTENSIONS = setOf("flac", "mp3", "m4a", "wav", "ogg", "opus", "alac", "aiff", "aac")
        val LOSSLESS_EXTENSIONS = setOf("flac", "wav", "alac", "aiff")
        val HREF_TAG_REGEX = Regex(
            """<(?:[a-zA-Z0-9_]+:)?href>([^<]+)</(?:[a-zA-Z0-9_]+:)?href>""",
            RegexOption.IGNORE_CASE
        )
    }

    private fun cleanBaseUrl(): String = LanHttpTransport.normalizeServerUrl(serverUrl)

    fun getBasicAuthHeader(): String? {
        if (username.isBlank() && password.isBlank()) return null
        val creds = "$username:$password"
        val encoded = Base64.encodeToString(creds.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "Basic $encoded"
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val base = cleanBaseUrl()
            val headers = buildMap {
                put("Depth", "0")
                getBasicAuthHeader()?.let { put("Authorization", it) }
            }
            val resp = LanHttpTransport.request(base, method = "PROPFIND", headers = headers, timeoutMs = 8000)
            if (resp.isSuccessful) {
                Result.success("WebDAV Server connected successfully (HTTP ${resp.code})")
            } else if (resp.code == 401) {
                Result.failure(Exception("Authentication required (HTTP 401 Unauthorized)"))
            } else {
                Result.failure(Exception("WebDAV server returned HTTP ${resp.code}"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun listAudioFiles(
        serverName: String = "WebDAV NAS",
        maxDepth: Int = 3,
        maxTracks: Int = 300
    ): Result<List<DownloadedTrack>> = withContext(Dispatchers.IO) {
        try {
            val root = cleanBaseUrl().trimEnd('/') + "/"
            val visited = HashSet<String>()
            val queue = ArrayDeque<Pair<String, Int>>()
            queue.add(root to 0)
            visited.add(root)

            val discovered = ArrayList<DownloadedTrack>()
            val propfindBody = """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:displayname/><D:resourcetype/><D:getcontentlength/></D:prop></D:propfind>"""
                .toByteArray(Charsets.UTF_8)

            while (queue.isNotEmpty() && discovered.size < maxTracks) {
                val (dirUrl, depth) = queue.removeFirst()
                val headers = buildMap {
                    put("Depth", "1")
                    put("Content-Type", "application/xml; charset=utf-8")
                    getBasicAuthHeader()?.let { put("Authorization", it) }
                }
                val resp = LanHttpTransport.request(
                    urlString = dirUrl,
                    method = "PROPFIND",
                    headers = headers,
                    bodyBytes = propfindBody,
                    timeoutMs = 12000
                )
                if (!resp.isSuccessful) continue
                val xml = resp.bodyString()
                val hrefMatches = HREF_TAG_REGEX.findAll(xml)

                val rootUri = runCatching { URI(dirUrl) }.getOrNull() ?: continue
                for (m in hrefMatches) {
                    val rawHref = m.groupValues[1].trim()
                    val resolvedUrl = runCatching { rootUri.resolve(rawHref).toString() }.getOrNull() ?: continue
                    val normalized = resolvedUrl.trimEnd('/')
                    if (normalized == dirUrl.trimEnd('/')) continue

                    val isDir = rawHref.endsWith("/")
                    if (isDir) {
                        val dirCanonical = "$normalized/"
                        if (depth < maxDepth && visited.add(dirCanonical)) {
                            queue.add(dirCanonical to (depth + 1))
                        }
                    } else {
                        val ext = rawHref.substringAfterLast('.', "").substringBefore('?').lowercase()
                        if (ext in AUDIO_EXTENSIONS) {
                            val decodedName = runCatching {
                                URLDecoder.decode(rawHref.substringAfterLast('/'), "UTF-8")
                            }.getOrElse { rawHref.substringAfterLast('/') }
                            val baseTitle = decodedName.substringBeforeLast('.')
                            val parts = baseTitle.split(" - ", limit = 2)
                            val artist = if (parts.size == 2) parts[0].trim() else serverName
                            val title = if (parts.size == 2) parts[1].trim() else baseTitle.trim()
                            val parentFolder = runCatching {
                                URLDecoder.decode(rawHref.trimEnd('/').substringBeforeLast('/').substringAfterLast('/'), "UTF-8")
                            }.getOrDefault("NAS Share")
                            val isLossless = ext in LOSSLESS_EXTENSIONS

                            discovered.add(
                                DownloadedTrack(
                                    title = title.ifBlank { decodedName },
                                    artist = artist.ifBlank { serverName },
                                    album = parentFolder.ifBlank { "WebDAV Share" },
                                    durationSeconds = 0,
                                    format = ext.uppercase(),
                                    bitDepth = if (isLossless) "16-bit" else "",
                                    sampleRate = "44.1 kHz",
                                    bitrateKbps = if (isLossless) 1411 else 320,
                                    localFilePath = resolvedUrl,
                                    providerSource = "WebDAV: $serverName",
                                    tagsLoaded = true
                                )
                            )
                            if (discovered.size >= maxTracks) break
                        }
                    }
                }
            }
            Result.success(discovered)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
