package com.example.dichthuatgem.assistant

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.util.Log

class GemVoiceInteractionService : VoiceInteractionService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onReady() {
        super.onReady()
        instance = this
        runCatching { setDisabledShowContext(0) }
        Log.d(TAG, "onReady: disabledShowContext=${runCatching { getDisabledShowContext() }.getOrNull()}")
    }

    override fun onShutdown() {
        if (instance === this) {
            instance = null
        }
        super.onShutdown()
    }

    fun triggerSessionWithScreenshot(delayMs: Long = 0L, isRetry: Boolean = false) {
        val action = Runnable {
            runCatching {
                setDisabledShowContext(0)
                val flags = VoiceInteractionSession.SHOW_WITH_ASSIST or
                    VoiceInteractionSession.SHOW_WITH_SCREENSHOT
                val args = Bundle().apply {
                    putBoolean(GemVoiceInteractionSession.KEY_INTERNAL_RETRY, isRetry)
                }
                Log.d(TAG, "Calling showSession with flags=$flags isRetry=$isRetry (disabled=${getDisabledShowContext()})")
                showSession(args, flags)
            }.onFailure {
                Log.e(TAG, "showSession failed", it)
            }
        }
        if (delayMs <= 0L) {
            mainHandler.post(action)
        } else {
            mainHandler.postDelayed(action, delayMs)
        }
    }

    companion object {
        private const val TAG = "DichThuatGEM_VIS"

        @Volatile
        var instance: GemVoiceInteractionService? = null
            private set

        fun isAssistantActive(context: Context): Boolean {
            if (instance != null) return true
            val component = ComponentName(context, GemVoiceInteractionService::class.java)
            val viaApi = runCatching { isActiveService(context, component) }.getOrDefault(false)
            if (viaApi) return true

            val secureSetting = runCatching {
                Settings.Secure.getString(context.contentResolver, "assistant")
            }.getOrNull().orEmpty()
            return secureSetting.contains(context.packageName)
        }
    }
}
