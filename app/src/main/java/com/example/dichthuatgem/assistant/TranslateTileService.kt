package com.example.dichthuatgem.assistant

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class TranslateTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            val ready = GemVoiceInteractionService.isAssistantActive(this)
            tile.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = "TransByGem"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = if (ready) "Chạm để dịch" else "Cần bật Trợ lý"
            }
            tile.updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val service = GemVoiceInteractionService.instance
        if (service != null) {
            // Collapse Quick Settings shade first, then capture the underlying app without foreground self-trigger
            runCatching {
                val closeShade = Intent("android.intent.action.CLOSE_SYSTEM_DIALOGS")
                sendBroadcast(closeShade)
            }
            service.triggerSessionWithScreenshot(delayMs = 350L)
            return
        }

        val trampolineIntent = Intent(this, AssistActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            putExtra(AssistActivity.EXTRA_FROM_TILE, true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                1001,
                trampolineIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(trampolineIntent)
        }
    }
}
