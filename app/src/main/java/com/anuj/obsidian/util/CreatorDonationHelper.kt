package com.anuj.obsidian.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString

object CreatorDonationHelper {
    const val CREATOR_UPI_ID = "9466142854@fam"
    const val CREATOR_NAME = "Anuj"
    val PRESET_AMOUNTS: List<String> = listOf("49", "99", "199", "499")

    fun copyCreatorUpiId(
        context: Context,
        clipboardManager: ClipboardManager
    ) {
        clipboardManager.setText(AnnotatedString(CREATOR_UPI_ID))
        Toast.makeText(context, "Copied UPI ID: $CREATOR_UPI_ID", Toast.LENGTH_SHORT).show()
    }

    fun launchCreatorUpiDonation(
        context: Context,
        clipboardManager: ClipboardManager,
        amountInr: String? = null
    ) {
        clipboardManager.setText(AnnotatedString(CREATOR_UPI_ID))
        val uriBuilder = Uri.parse("upi://pay").buildUpon()
            .appendQueryParameter("pa", CREATOR_UPI_ID)
            .appendQueryParameter("pn", CREATOR_NAME)
            .appendQueryParameter("tn", "Donate to Auvelis Creator (Anuj)")
            .appendQueryParameter("cu", "INR")
        if (!amountInr.isNullOrBlank()) {
            uriBuilder.appendQueryParameter("am", amountInr)
        }
        val upiIntent = Intent(Intent.ACTION_VIEW, uriBuilder.build()).apply {
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        try {
            context.startActivity(upiIntent)
        } catch (_: Throwable) {
            Toast.makeText(
                context,
                "No UPI app found. Copied $CREATOR_UPI_ID to clipboard!",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
