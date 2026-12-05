package com.anuj.obsidian.data.remote

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.anuj.obsidian.data.model.ExtensionRegistryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class RegistryFetchResult(
    val entries: List<ExtensionRegistryEntry>,
    val errorMessage: String? = null,
    val sourceUrl: String = ExtensionRegistryService.PRIMARY_REGISTRY_URL
)

/**
 * Fetches and parses extension catalog metadata JSON.
 *
 * Security Invariants:
 * - Network registry JSON is treated as untrusted input: HTTPS is required, payload size is capped
 *   at [MAX_REGISTRY_JSON_BYTES] (1 MiB), entry count is capped at [MAX_REGISTRY_ENTRIES], and all
 *   string fields, IDs, URLs, and SHA-256 digests are strictly validated.
 * - Registry entries are metadata-only toggles for built-in Kotlin provider modules; dynamic code
 *   loading (DCL) of external `.dex`, `.jar`, `.apk`, or `.so` binaries is never performed.
 */
object ExtensionRegistryService {
    private const val TAG = "ExtensionRegistry"
    const val PRIMARY_REGISTRY_URL = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/registry.json"
    internal const val MAX_REGISTRY_JSON_BYTES = 1 * 1024 * 1024 // 1 MiB cap for untrusted registry JSON
    internal const val MAX_REGISTRY_ENTRIES = 250
    private val SAFE_EXTENSION_ID_REGEX = Regex("^[a-zA-Z0-9._-]{1,64}$")
    private val SAFE_SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")

    private val BLOCKED_API_KEY_EXTENSIONS = emptySet<String>()

    private data class CachedRegistryEntry(
        val entries: List<ExtensionRegistryEntry>,
        val errorMessage: String?,
        val sourceUrl: String,
        val fetchedAtMs: Long
    )

    private class InFlightRegistryFetch(
        val isForceRefresh: Boolean,
        val deferred: CompletableDeferred<RegistryFetchResult>,
        val waiters: AtomicInteger = AtomicInteger(0)
    ) {
        @Volatile
        var job: Job? = null
    }

    private val cacheByConfigKey = ConcurrentHashMap<String, CachedRegistryEntry>()
    private val inFlightByConfigKey = ConcurrentHashMap<String, InFlightRegistryFetch>()
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastCacheKey: String = ""
    @Volatile
    var lastErrorMessage: String? = null
        private set
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    @VisibleForTesting
    internal const val MAX_CONCURRENT_REPO_FETCHES = 2

    @VisibleForTesting
    @Volatile
    internal var urlFetcherForTesting: (suspend (String) -> Result<String>)? = null

    @VisibleForTesting
    @Volatile
    internal var clockForTesting: (() -> Long)? = null

    private fun currentTimeMs(): Long = clockForTesting?.invoke() ?: System.currentTimeMillis()

    internal fun normalizeRepoUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return ""
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return trimmed
            val host = uri.host?.lowercase() ?: return trimmed
            val portPart = when {
                uri.port == -1 -> ""
                scheme == "https" && uri.port == 443 -> ""
                scheme == "http" && uri.port == 80 -> ""
                else -> ":${uri.port}"
            }
            val rawPath = uri.rawPath.orEmpty()
            val normalizedPath = if (rawPath.length > 1) rawPath.trimEnd('/') else rawPath.trimEnd('/')
            val queryPart = uri.rawQuery?.let { "?$it" }.orEmpty()
            val fragmentPart = uri.rawFragment?.let { "#$it" }.orEmpty()
            "$scheme://$host$portPart$normalizedPath$queryPart$fragmentPart"
        } catch (_: Exception) {
            trimmed.trimEnd('/')
        }
    }

    internal fun buildEffectiveRepoUrls(customRepoUrls: List<String>): List<String> {
        val seenNormalized = LinkedHashSet<String>()
        val result = mutableListOf<String>()
        for (raw in customRepoUrls) {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) continue
            val normalized = normalizeRepoUrl(trimmed)
            if (normalized.isNotBlank() && seenNormalized.add(normalized)) {
                result.add(normalized)
            }
        }
        val normalizedPrimary = normalizeRepoUrl(PRIMARY_REGISTRY_URL)
        if (seenNormalized.add(normalizedPrimary)) {
            result.add(normalizedPrimary)
        }
        return result
    }

    internal fun buildCacheKey(customRepoUrls: List<String>): String =
        buildEffectiveRepoUrls(customRepoUrls).joinToString("\n")

    fun invalidateCache(customRepoUrls: List<String>? = null) {
        if (customRepoUrls == null) {
            cacheByConfigKey.clear()
        } else {
            cacheByConfigKey.remove(buildCacheKey(customRepoUrls))
        }
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        cacheByConfigKey.clear()
        inFlightByConfigKey.values.forEach { it.job?.cancel() }
        inFlightByConfigKey.clear()
        lastCacheKey = ""
        lastErrorMessage = null
        urlFetcherForTesting = null
        clockForTesting = null
    }

    private fun fallbackDisplayNameForId(id: String, rawName: String = ""): String {
        val cleanRaw = rawName.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        if (cleanRaw != null && !cleanRaw.equals(id, ignoreCase = true)) return cleanRaw
        return when (id.lowercase()) {
            "spotify-web" -> "Spotify Web"
            "amazon", "amzn" -> "Amazon Music"
            "apple-music" -> "Apple Music"
            "soundcloud" -> "SoundCloud"
            "ytmusic-spotiflac", "ytmusic", "youtube-music" -> "YouTube Music"
            "deezer" -> "Deezer"
            "qobuz-web", "qobuz" -> "Qobuz"
            "tidal-web", "tidal" -> "Tidal"
            "jiosaavn" -> "JioSaavn"
            "bugs-music" -> "Bugs Music"
            "melon-music" -> "Melon Music"
            "genie-music" -> "Genie Music"
            else -> cleanRaw ?: id.replace("-", " ").replaceFirstChar { it.uppercase() }.ifBlank { "Extension" }
        }
    }

    suspend fun fetchRegistryWithResult(
        customRepoUrls: List<String> = emptyList(),
        forceRefresh: Boolean = false
    ): RegistryFetchResult {
        currentCoroutineContext().ensureActive()

        val allRepoUrls = buildEffectiveRepoUrls(customRepoUrls)
        val cacheKey = allRepoUrls.joinToString("\n")
        lastCacheKey = cacheKey

        val now = currentTimeMs()
        if (!forceRefresh) {
            val cached = cacheByConfigKey[cacheKey]
            if (cached != null && cached.entries.isNotEmpty() && (now - cached.fetchedAtMs) < CACHE_TTL_MS) {
                return RegistryFetchResult(
                    entries = cached.entries,
                    errorMessage = cached.errorMessage,
                    sourceUrl = cached.sourceUrl
                )
            }
        }

        val flight = acquireOrJoinInFlight(
            cacheKey = cacheKey,
            allRepoUrls = allRepoUrls,
            customRepoUrls = customRepoUrls,
            forceRefresh = forceRefresh
        )

        return try {
            flight.deferred.await()
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (flight.waiters.decrementAndGet() <= 0) {
                inFlightByConfigKey.remove(cacheKey, flight)
                flight.job?.cancel()
            }
        }
    }

    private fun acquireOrJoinInFlight(
        cacheKey: String,
        allRepoUrls: List<String>,
        customRepoUrls: List<String>,
        forceRefresh: Boolean
    ): InFlightRegistryFetch {
        synchronized(inFlightByConfigKey) {
            val existing = inFlightByConfigKey[cacheKey]
            if (existing != null && !existing.deferred.isCompleted && (existing.isForceRefresh || !forceRefresh)) {
                existing.waiters.incrementAndGet()
                return existing
            }
            val created = InFlightRegistryFetch(
                isForceRefresh = forceRefresh,
                deferred = CompletableDeferred()
            )
            created.waiters.incrementAndGet()
            inFlightByConfigKey[cacheKey] = created
            created.job = fetchScope.launch {
                try {
                    val result = executeRegistryFetch(
                        cacheKey = cacheKey,
                        allRepoUrls = allRepoUrls,
                        customRepoUrls = customRepoUrls
                    )
                    created.deferred.complete(result)
                } catch (e: CancellationException) {
                    created.deferred.cancel(e)
                    throw e
                } catch (t: Throwable) {
                    created.deferred.completeExceptionally(t)
                } finally {
                    inFlightByConfigKey.remove(cacheKey, created)
                }
            }
            return created
        }
    }

    private data class SingleRepoFetchOutcome(
        val entries: List<ExtensionRegistryEntry>,
        val error: String?
    )

    private suspend fun fetchSingleRepoUrl(
        url: String,
        customFetcher: (suspend (String) -> Result<String>)?
    ): SingleRepoFetchOutcome {
        currentCoroutineContext().ensureActive()
        if (!url.startsWith("https://", ignoreCase = true)) {
            return SingleRepoFetchOutcome(emptyList(), "Skipped non-HTTPS registry URL: $url")
        }
        return try {
            if (customFetcher != null) {
                val fetched = customFetcher(url)
                fetched.fold(
                    onSuccess = { body ->
                        val parsed = parseRegistryJson(body)
                        if (parsed.isEmpty()) {
                            SingleRepoFetchOutcome(emptyList(), "Registry at $url returned 0 valid extension entries")
                        } else {
                            SingleRepoFetchOutcome(parsed, null)
                        }
                    },
                    onFailure = { err ->
                        if (err is CancellationException) throw err
                        SingleRepoFetchOutcome(
                            emptyList(),
                            "Failed fetching registry from $url: ${err.message ?: err.javaClass.simpleName}"
                        )
                    }
                )
            } else {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Auvelis-Mobile/2.6.1 (Android; Auvelis Engine)")
                    .build()

                MusicApiService.apiClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val contentLength = response.body?.contentLength() ?: -1L
                        if (contentLength > MAX_REGISTRY_JSON_BYTES) {
                            return SingleRepoFetchOutcome(
                                emptyList(),
                                "Registry response too large ($contentLength bytes) from $url"
                            )
                        }
                        val source = response.body?.source()
                        val body = if (source != null) {
                            source.request(MAX_REGISTRY_JSON_BYTES.toLong() + 1L)
                            if (source.buffer.size > MAX_REGISTRY_JSON_BYTES) {
                                return SingleRepoFetchOutcome(
                                    emptyList(),
                                    "Registry response exceeded ${MAX_REGISTRY_JSON_BYTES} bytes from $url"
                                )
                            }
                            source.buffer.readUtf8()
                        } else {
                            ""
                        }
                        val parsed = parseRegistryJson(body)
                        if (parsed.isEmpty()) {
                            SingleRepoFetchOutcome(emptyList(), "Registry at $url returned 0 valid extension entries")
                        } else {
                            SingleRepoFetchOutcome(parsed, null)
                        }
                    } else {
                        val errMsg = "HTTP ${response.code} fetching registry ($url)"
                        Log.w(TAG, errMsg)
                        SingleRepoFetchOutcome(emptyList(), errMsg)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "Failed fetching registry from $url: ${e.message ?: e.javaClass.simpleName}"
            Log.e(TAG, errMsg)
            SingleRepoFetchOutcome(emptyList(), errMsg)
        }
    }

    private suspend fun executeRegistryFetch(
        cacheKey: String,
        allRepoUrls: List<String>,
        customRepoUrls: List<String>
    ): RegistryFetchResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        val customFetcher = urlFetcherForTesting
        val outcomes: List<SingleRepoFetchOutcome> = if (allRepoUrls.size <= 1) {
            allRepoUrls.map { url -> fetchSingleRepoUrl(url, customFetcher) }
        } else {
            val semaphore = Semaphore(permits = MAX_CONCURRENT_REPO_FETCHES)
            coroutineScope {
                allRepoUrls.map { url ->
                    async {
                        semaphore.withPermit {
                            fetchSingleRepoUrl(url, customFetcher)
                        }
                    }
                }.awaitAll()
            }
        }

        // Merge strictly in original allRepoUrls index order to keep entry priority & errors deterministic.
        val combinedEntries = mutableListOf<ExtensionRegistryEntry>()
        val errors = mutableListOf<String>()
        for (outcome in outcomes) {
            if (outcome.entries.isNotEmpty()) {
                combinedEntries.addAll(outcome.entries)
            }
            if (outcome.error != null) {
                errors.add(outcome.error)
            }
        }

        val normalizedPrimary = normalizeRepoUrl(PRIMARY_REGISTRY_URL)
        val hasCustomUrl = customRepoUrls.any {
            val norm = normalizeRepoUrl(it)
            norm.isNotBlank() && norm != normalizedPrimary
        }
        val sourceUrl = allRepoUrls.firstOrNull() ?: PRIMARY_REGISTRY_URL

        if (combinedEntries.isNotEmpty()) {
            val distinctEntries = combinedEntries
                .filterNot { BLOCKED_API_KEY_EXTENSIONS.contains(it.id) }
                .distinctBy { it.id }
            val errorMsg = if (hasCustomUrl && errors.isNotEmpty()) errors.firstOrNull() else null
            lastErrorMessage = errorMsg
            cacheByConfigKey[cacheKey] = CachedRegistryEntry(
                entries = distinctEntries,
                errorMessage = errorMsg,
                sourceUrl = sourceUrl,
                fetchedAtMs = currentTimeMs()
            )
            return@withContext RegistryFetchResult(
                entries = distinctEntries,
                errorMessage = errorMsg,
                sourceUrl = sourceUrl
            )
        }

        val failureMessage = errors.joinToString(" • ").ifBlank { "Unable to reach extension registry" }
        lastErrorMessage = failureMessage

        // Preserve any previously valid cached result for this configuration rather than replacing it with fallback data.
        val previousValid = cacheByConfigKey[cacheKey]
        if (previousValid != null && previousValid.entries.isNotEmpty()) {
            return@withContext RegistryFetchResult(
                entries = previousValid.entries,
                errorMessage = failureMessage,
                sourceUrl = previousValid.sourceUrl
            )
        }

        return@withContext RegistryFetchResult(
            entries = buildFallbackEntries(),
            errorMessage = failureMessage,
            sourceUrl = sourceUrl
        )
    }

    suspend fun fetchRegistry(
        customRepoUrls: List<String> = emptyList(),
        forceRefresh: Boolean = false
    ): List<ExtensionRegistryEntry> = fetchRegistryWithResult(customRepoUrls, forceRefresh).entries

    private fun buildFallbackEntries(): List<ExtensionRegistryEntry> {
        return com.anuj.obsidian.data.local.AppDatabase.DEFAULT_EXTENSIONS.map { ext ->
            val resolvedName = fallbackDisplayNameForId(ext.id, ext.displayName.ifBlank { ext.name })
            ExtensionRegistryEntry(
                id = ext.id,
                name = resolvedName,
                displayName = resolvedName,
                version = ext.version,
                author = ext.author,
                description = ext.description,
                downloadUrl = ext.downloadUrl,
                sha256 = ext.sha256,
                iconUrl = ext.iconUrl,
                category = ext.category,
                tags = ext.capabilities.split(",").map { it.trim() }.filter { it.isNotBlank() },
                downloads = 2500 + (ext.id.hashCode() % 5000).let { if (it < 0) -it else it },
                updatedAt = "2026-10-29",
                minAppVersion = ext.minAppVersion.ifBlank { "2.0.0" }
            )
        }
    }

    private fun sanitizeHttpsAssetUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.length > 512) return ""
        if (!trimmed.startsWith("https://", ignoreCase = true)) return ""
        return runCatching {
            val uri = URI(trimmed)
            if (uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) trimmed else ""
        }.getOrDefault("")
    }

    fun parseRegistryJson(jsonStr: String): List<ExtensionRegistryEntry> {
        if (jsonStr.isBlank() || jsonStr.length > MAX_REGISTRY_JSON_BYTES) {
            return emptyList()
        }
        val entries = mutableListOf<ExtensionRegistryEntry>()
        try {
            val rootObj = try { JSONObject(jsonStr) } catch (_: Exception) { null }
            val extensionsArray: JSONArray? = if (rootObj != null) {
                rootObj.optJSONArray("extensions") ?: rootObj.optJSONArray("plugins")
            } else {
                try { JSONArray(jsonStr) } catch (_: Exception) { null }
            }

            if (extensionsArray != null) {
                val limit = extensionsArray.length().coerceAtMost(MAX_REGISTRY_ENTRIES)
                for (i in 0 until limit) {
                    val obj = extensionsArray.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isBlank() || !SAFE_EXTENSION_ID_REGEX.matches(id) || BLOCKED_API_KEY_EXTENSIONS.contains(id)) {
                        continue
                    }

                    val rawName = obj.optString("name", "").trim().take(80)
                    val rawDisplayName = obj.optString("display_name", obj.optString("displayName", "")).trim().take(80)
                    val resolvedDisplayName = rawDisplayName.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                        ?: fallbackDisplayNameForId(id, rawName)
                    val resolvedName = rawName.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                        ?: resolvedDisplayName

                    val version = obj.optString("version", "1.0.0").trim().take(32).ifBlank { "1.0.0" }
                    val author = obj.optString("author", "auvelis").trim().take(64).ifBlank { "auvelis" }
                    val description = obj.optString("description", "").trim().take(500)
                    val downloadUrl = sanitizeHttpsAssetUrl(obj.optString("download_url", obj.optString("downloadUrl", "")))
                    val rawSha256 = obj.optString("sha256", "").trim()
                    val sha256 = if (SAFE_SHA256_REGEX.matches(rawSha256)) rawSha256.lowercase() else ""
                    val iconUrl = sanitizeHttpsAssetUrl(obj.optString("icon_url", obj.optString("iconUrl", ""))).takeIf {
                        it.isNotBlank()
                    }
                    val category = obj.optString("category", "integration").trim().take(40).ifBlank { "integration" }
                    val tagsArray = obj.optJSONArray("tags")
                    val tags = if (tagsArray != null) {
                        val tagLimit = tagsArray.length().coerceAtMost(16)
                        List(tagLimit) { tagsArray.optString(it, "").trim().take(32) }.filter { it.isNotBlank() }
                    } else emptyList()
                    val downloads = obj.optInt("downloads", 1200).coerceIn(0, 100_000_000)
                    val updatedAt = obj.optString("updated_at", "2026-10-29").trim().take(32).ifBlank { "2026-10-29" }
                    val minAppVersion = obj.optString("min_app_version", obj.optString("minAppVersion", "2.0.0"))
                        .trim()
                        .take(32)
                        .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                        ?: "2.0.0"

                    entries.add(
                        ExtensionRegistryEntry(
                            id = id,
                            name = resolvedName,
                            displayName = resolvedDisplayName,
                            version = version,
                            author = author,
                            description = description,
                            downloadUrl = downloadUrl,
                            sha256 = sha256,
                            iconUrl = iconUrl,
                            category = category,
                            tags = tags,
                            downloads = downloads,
                            updatedAt = updatedAt,
                            minAppVersion = minAppVersion
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing registry JSON: ${e.message}")
        }
        return entries
    }

    fun getCachedRegistry(customRepoUrls: List<String> = emptyList()): List<ExtensionRegistryEntry> {
        val key = if (customRepoUrls.isNotEmpty()) {
            buildCacheKey(customRepoUrls)
        } else {
            lastCacheKey.ifBlank { buildCacheKey(emptyList()) }
        }
        val cached = cacheByConfigKey[key]?.entries
        if (!cached.isNullOrEmpty()) {
            return cached
        }
        return buildFallbackEntries()
    }
}
