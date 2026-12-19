package com.anuj.obsidian.ui.components.mornye

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ShortText
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File

/** The text a song is shared as: its title, then its artist when it has one. */
fun songShareText(title: String, artist: String): String {
    val name = title.trim()
    val by = artist.trim()
    return if (by.isEmpty()) name else "$name - $by"
}

/** Opens the system share sheet for plain text. */
fun shareText(context: Context, text: String, subject: String? = null) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, subject ?: "Share"))
    }
}

/** Copies text and shows the system "copied" confirmation. */
fun copyToClipboard(context: Context, text: String, label: String = "Auvelis") {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * Shares a bitmap as a PNG. It is staged under cache/shared_art, one of the
 * paths declared for the app's FileProvider.
 */
fun shareImage(
    context: Context,
    bitmap: Bitmap,
    fileName: String = "auvelis-card.png",
    subject: String? = null
) {
    val dir = File(context.cacheDir, "shared_art").apply { mkdirs() }
    val file = File(dir, fileName)
    runCatching {
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }.onFailure { return }
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, subject ?: "Share image"))
    }
}

/**
 * Shares an audio file. The file must live under a path the app's FileProvider
 * declares (for example cache/shared_tracks); otherwise nothing is shared.
 */
fun shareAudioFile(context: Context, file: File, subject: String? = null) {
    if (!file.exists()) return
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "audio/*"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, subject ?: "Share audio"))
    }
}

/**
 * Mornye song share sheet: artwork header plus share/copy actions, built on
 * [MornyeActionSheet]. Ported from Mornye's song_share_sheet.
 */
@Composable
fun MornyeSongShareSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    title: String,
    artist: String,
    artworkModel: Any?,
    audioFile: File? = null,
    extraActions: List<MornyeSheetAction> = emptyList()
) {
    val context = LocalContext.current
    val text = songShareText(title, artist)
    val actions = buildList {
        add(
            MornyeSheetAction(
                label = "Share song name",
                icon = Icons.Default.ShortText,
                onClick = {
                    shareText(context, text, subject = title)
                    onDismiss()
                }
            )
        )
        add(
            MornyeSheetAction(
                label = "Copy song name",
                icon = Icons.Default.ContentCopy,
                onClick = {
                    copyToClipboard(context, text, label = title)
                    onDismiss()
                }
            )
        )
        if (audioFile != null) {
            add(
                MornyeSheetAction(
                    label = "Share audio file",
                    icon = Icons.Default.AudioFile,
                    onClick = {
                        shareAudioFile(context, audioFile, subject = text)
                        onDismiss()
                    }
                )
            )
        }
        addAll(extraActions)
    }
    MornyeActionSheet(
        visible = visible,
        onDismiss = onDismiss,
        title = "Share",
        subtitle = text,
        artworkModel = artworkModel,
        actions = actions
    )
}
