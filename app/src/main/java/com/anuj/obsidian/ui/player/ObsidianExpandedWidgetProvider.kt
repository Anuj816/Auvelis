package com.anuj.obsidian.ui.player

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.launch

class ObsidianExpandedWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (!ObsidianWidgetProvider.isAllowedWidgetAction(action)) {
            Log.w("ObsidianExpandedWidget", "Ignoring unexpected broadcast action on expanded widget provider: $action")
            return
        }
        if (ObsidianWidgetProvider.isForgedWidgetUpdate(context, intent, ObsidianExpandedWidgetProvider::class.java)) {
            Log.w("ObsidianExpandedWidget", "Ignoring forged APPWIDGET_UPDATE on expanded widget provider")
            return
        }
        super.onReceive(context, intent)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        ObsidianWidgetProvider.invalidateWidgetPresenceCache(hasWidgets = true)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        ObsidianWidgetProvider.invalidateWidgetPresenceCache(hasWidgets = null)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        ObsidianWidgetProvider.invalidateWidgetPresenceCache(hasWidgets = null)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        ObsidianWidgetProvider.invalidateWidgetPresenceCache(hasWidgets = true)
        val appCtx = context.applicationContext
        val pendingResult = runCatching { goAsync() }.getOrNull()
        ObsidianWidgetProvider.widgetIoScope.launch {
            try {
                ObsidianWidgetProvider.updateAllProviderInstances(appCtx, immediate = true, forceFullRebuild = true)
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isNotEmpty()) {
            ObsidianWidgetProvider.invalidateWidgetPresenceCache(hasWidgets = true)
        }
        val appCtx = context.applicationContext
        val queuedVersion = ObsidianWidgetProvider.widgetStateVersion.get()
        val pendingResult = runCatching { goAsync() }.getOrNull()
        ObsidianWidgetProvider.widgetIoScope.launch {
            try {
                // Same coalescing guard as the compact provider: a newer state already
                // superseding this queued rebuild makes it redundant.
                if (ObsidianWidgetProvider.widgetStateVersion.get() != queuedVersion &&
                    ObsidianWidgetProvider.lastPublishedSnapshot != null
                ) {
                    return@launch
                }
                ObsidianWidgetProvider.updateAllProviderInstances(appCtx, immediate = true, forceFullRebuild = true)
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }
}
