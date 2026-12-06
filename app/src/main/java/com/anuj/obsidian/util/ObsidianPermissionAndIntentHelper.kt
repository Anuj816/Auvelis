package com.anuj.obsidian.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

enum class ObsidianPermissionType {
    MEDIA_LIBRARY,
    NOTIFICATIONS,
    RECORD_AUDIO
}

data class PermissionBatchOutcome(
    val mediaDenied: Boolean = false,
    val notificationsDenied: Boolean = false,
    val recordAudioDenied: Boolean = false
)

enum class MusicAccessStatus {
    READY,
    NEEDS_INITIAL_ACCESS,
    MEDIA_PERMISSION_REVOKED,
    SAF_FOLDER_ACCESS_REVOKED,
    NO_LIBRARY_SCANNED
}

@androidx.compose.runtime.Immutable
data class MusicAccessReport(
    val status: MusicAccessStatus,
    val hasMediaPermission: Boolean,
    val wasMediaPermissionEverGranted: Boolean,
    val revokedSafFolders: List<Pair<String, String>>,
    val hasValidSafFolder: Boolean,
    val localTrackCount: Int
)

object ObsidianPermissionHelper {

    private const val PREFS_NAME = "obsidian_permission_state"
    private const val KEY_MEDIA_EVER_GRANTED = "media_permission_ever_granted"
    @Volatile
    private var cachedMediaEverGranted: Boolean? = null

    fun mediaReadPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    fun hasMediaPermission(context: Context): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            context,
            mediaReadPermission()
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            markMediaPermissionGranted(context)
        }
        return granted
    }

    fun markMediaPermissionGranted(context: Context) {
        if (cachedMediaEverGranted == true) return
        cachedMediaEverGranted = true
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MEDIA_EVER_GRANTED, true)
                .apply()
        }
    }

    fun wasMediaPermissionEverGranted(context: Context): Boolean {
        cachedMediaEverGranted?.let { return it }
        val stored = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_MEDIA_EVER_GRANTED, false)
        }.getOrDefault(false)
        cachedMediaEverGranted = stored
        return stored
    }

    fun findRevokedSafFolders(
        context: Context,
        linkedMusicFolders: List<Pair<String, String>>
    ): List<Pair<String, String>> {
        if (linkedMusicFolders.isEmpty()) return emptyList()
        val persistedReadableUris = runCatching {
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toSet()
        }.getOrDefault(emptySet())
        return linkedMusicFolders.filter { (uriStr, _) ->
            uriStr.startsWith("content://", ignoreCase = true) && !persistedReadableUris.contains(uriStr)
        }
    }

    fun evaluateMusicAccessStatus(
        hasMediaPermission: Boolean,
        wasMediaPermissionEverGranted: Boolean,
        revokedSafFolderCount: Int,
        validSafFolderCount: Int,
        localTrackCount: Int
    ): MusicAccessStatus {
        return when {
            revokedSafFolderCount > 0 -> MusicAccessStatus.SAF_FOLDER_ACCESS_REVOKED
            !hasMediaPermission && wasMediaPermissionEverGranted -> MusicAccessStatus.MEDIA_PERMISSION_REVOKED
            !hasMediaPermission && validSafFolderCount == 0 -> MusicAccessStatus.NEEDS_INITIAL_ACCESS
            localTrackCount <= 0 -> MusicAccessStatus.NO_LIBRARY_SCANNED
            else -> MusicAccessStatus.READY
        }
    }

    fun inspectMusicAccess(
        context: Context,
        linkedMusicFolders: List<Pair<String, String>>,
        localTrackCount: Int
    ): MusicAccessReport {
        val hasMedia = hasMediaPermission(context)
        val wasEverGranted = wasMediaPermissionEverGranted(context)
        val revokedSaf = findRevokedSafFolders(context, linkedMusicFolders)
        val validSafCount = linkedMusicFolders.count { (uriStr, _) ->
            uriStr.startsWith("content://", ignoreCase = true) &&
                revokedSaf.none { it.first == uriStr }
        }
        val status = evaluateMusicAccessStatus(
            hasMediaPermission = hasMedia,
            wasMediaPermissionEverGranted = wasEverGranted,
            revokedSafFolderCount = revokedSaf.size,
            validSafFolderCount = validSafCount,
            localTrackCount = localTrackCount
        )
        return MusicAccessReport(
            status = status,
            hasMediaPermission = hasMedia,
            wasMediaPermissionEverGranted = wasEverGranted,
            revokedSafFolders = revokedSaf,
            hasValidSafFolder = validSafCount > 0,
            localTrackCount = localTrackCount
        )
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasRecordAudioPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Classifies Activity Result API permission outcomes independently so denying notifications
     * never triggers a media-library error message.
     */
    fun classifyResults(results: Map<String, Boolean>): PermissionBatchOutcome {
        val readMediaAudio = "android.permission.READ_MEDIA_AUDIO"
        val postNotifications = "android.permission.POST_NOTIFICATIONS"
        val mediaDenied = results.entries.any { (perm, granted) ->
            !granted && (perm == readMediaAudio ||
                perm == Manifest.permission.READ_EXTERNAL_STORAGE ||
                perm == Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val notificationsDenied = results[postNotifications] == false
        val recordAudioDenied = results[Manifest.permission.RECORD_AUDIO] == false

        return PermissionBatchOutcome(
            mediaDenied = mediaDenied,
            notificationsDenied = notificationsDenied,
            recordAudioDenied = recordAudioDenied
        )
    }

    fun createAppSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun createLaunchMainActivityIntent(context: Context, resumeFromTile: Boolean = false): Intent {
        val appCtx = context.applicationContext ?: context
        return Intent(appCtx, com.anuj.obsidian.MainActivity::class.java).apply {
            component = android.content.ComponentName(appCtx, com.anuj.obsidian.MainActivity::class.java)
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (resumeFromTile) {
                putExtra("obsidian_tile_resume", true)
            }
        }
    }

    fun createLaunchMainActivityPendingIntent(
        context: Context,
        requestCode: Int = 0,
        resumeFromTile: Boolean = false
    ): android.app.PendingIntent {
        val appCtx = context.applicationContext ?: context
        val effectiveReqCode = if (resumeFromTile && requestCode == 0) 405 else requestCode
        val intent = createLaunchMainActivityIntent(appCtx, resumeFromTile = resumeFromTile)
        val flags = android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        // Android 15+ (API 35+) forbids setting pendingIntentBackgroundActivityStartMode when
        // creating a PendingIntent (it is only valid when sending one) and throws
        // IllegalArgumentException. Use standard PendingIntent.getActivity cleanly across all APIs.
        return android.app.PendingIntent.getActivity(appCtx, effectiveReqCode, intent, flags)
    }
}

sealed class AudioUriValidationResult {
    data class Valid(val uri: Uri, val mimeType: String?) : AudioUriValidationResult()
    data class Rejected(val reasonResId: Int) : AudioUriValidationResult()
}

/**
 * Validates incoming View / Share URIs cleanly before opening external audio.
 * - Accepts content:// URIs or file:// URIs strictly inside app-owned directories.
 * - Verifies MIME type starts with "audio/" (or app-owned audio extension / application/ogg).
 */
object ExternalIntentValidator {

    private val AUDIO_EXTENSIONS = setOf(
        "flac", "wav", "mp3", "m4a", "aac", "ogg", "opus",
        "wma", "aiff", "aif", "alac", "dsf", "dff", "ape",
        "wv", "mpc", "mka", "m4b", "oga", "caf"
    )

    fun extractAudioUri(intent: Intent?): Uri? {
        if (intent == null) return null
        val data = intent.data
        if (data != null) return data
        if (intent.action == Intent.ACTION_SEND) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        }
        return null
    }

    fun validate(context: Context, uri: Uri?, intentType: String?): AudioUriValidationResult {
        if (uri == null) {
            return AudioUriValidationResult.Rejected(com.anuj.obsidian.R.string.external_intent_invalid_uri)
        }

        val scheme = uri.scheme?.lowercase().orEmpty()
        when (scheme) {
            "content" -> {
                val resolvedMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                val mime = resolvedMime ?: intentType
                if (!isSupportedAudioMime(mime, uri)) {
                    return AudioUriValidationResult.Rejected(com.anuj.obsidian.R.string.external_intent_not_audio)
                }
                return AudioUriValidationResult.Valid(uri, mime)
            }
            "file" -> {
                val path = uri.path
                if (path.isNullOrBlank() || !isAppOwnedPath(context, File(path))) {
                    return AudioUriValidationResult.Rejected(com.anuj.obsidian.R.string.external_intent_invalid_uri)
                }
                val resolvedMime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: intentType
                if (!isSupportedAudioMime(resolvedMime, uri)) {
                    return AudioUriValidationResult.Rejected(com.anuj.obsidian.R.string.external_intent_not_audio)
                }
                return AudioUriValidationResult.Valid(uri, resolvedMime)
            }
            else -> {
                return AudioUriValidationResult.Rejected(com.anuj.obsidian.R.string.external_intent_invalid_uri)
            }
        }
    }

    fun isAppOwnedPath(context: Context, candidate: File): Boolean {
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: return false
        val ownedRoots = buildList {
            add(context.filesDir)
            add(context.cacheDir)
            context.getExternalFilesDir(null)?.let { add(it) }
            context.externalCacheDir?.let { add(it) }
        }.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }

        return ownedRoots.any { root ->
            canonicalCandidate == root || canonicalCandidate.path.startsWith(root.path + File.separator)
        }
    }

    fun isSupportedAudioMime(mimeType: String?, uri: Uri? = null): Boolean {
        val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (normalized.isNotBlank()) {
            return normalized.startsWith("audio/") || normalized == "application/ogg"
        }
        // Only fall back to extension check when resolver & intent provide no concrete MIME on app-owned file
        if (uri?.scheme?.equals("file", ignoreCase = true) == true) {
            val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return ext in AUDIO_EXTENSIONS
        }
        return false
    }
}
