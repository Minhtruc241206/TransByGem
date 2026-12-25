package com.example.dichthuatgem.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.example.dichthuatgem.MainActivity

class AssistActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val fromTile = intent?.getBooleanExtra(EXTRA_FROM_TILE, false) == true
        val service = GemVoiceInteractionService.instance

        if (service != null) {
            val delay = if (fromTile) 380L else 60L
            service.triggerSessionWithScreenshot(delayMs = delay)
        } else {
            val setupIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_NEED_DEFAULT_ASSISTANT, true)
            }
            startActivity(setupIntent)
        }

        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_FROM_TILE = "extra_from_tile"
        const val EXTRA_NEED_DEFAULT_ASSISTANT = "extra_need_default_assistant"
    }
}
