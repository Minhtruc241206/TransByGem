package com.example.dichthuatgem.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import com.example.dichthuatgem.MainActivity
import com.example.dichthuatgem.overlay.CircleToSearchOverlay
import com.example.dichthuatgem.overlay.ScreenshotState
import com.example.dichthuatgem.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class GemVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return GemVoiceInteractionSession(this)
    }
}

class GemVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val lifecycleOwner = SessionLifecycleOwner()
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenshotFlow = MutableStateFlow<ScreenshotState>(ScreenshotState.Waiting)
    private val sessionCounter = MutableStateFlow(0)
    private var missingTimeoutJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        lifecycleOwner.onCreate()
        configureFullScreenWindow()
        runCatching { setDisabledShowContext(0) }
        Log.d("DichThuatGEM_VIS", "Session onCreate disabledContext=${runCatching { disabledShowContext }.getOrNull()}")
    }

    override fun onCreateContentView(): View {
        configureFullScreenWindow()
        window?.window?.decorView?.let { decor ->
            lifecycleOwner.attachToView(decor)
        }

        val repo = SettingsRepository.getInstance(context)

        return ComposeView(context).apply {
            lifecycleOwner.attachToView(this)
            setContent {
                val screenState by screenshotFlow.collectAsState()
                val sessionId by sessionCounter.collectAsState()

                CircleToSearchOverlay(
                    sessionId = sessionId,
                    screenshotState = screenState,
                    settingsRepository = repo,
                    onOpenAppSettings = {
                        openActivityAndHide(Intent(context, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            putExtra(MainActivity.EXTRA_FORCE_SETTINGS, true)
                        })
                    },
                    onOpenAssistantSettings = {
                        val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        openActivityAndHide(intent)
                    },
                    onDismiss = { hide() }
                )
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val hasScreenshotFlag = (showFlags and SHOW_WITH_SCREENSHOT) != 0
        Log.d("DichThuatGEM_VIS", "Session onShow showFlags=$showFlags hasScreenshotFlag=$hasScreenshotFlag")

        configureFullScreenWindow()
        sessionCounter.value += 1
        screenshotFlow.value = ScreenshotState.Waiting
        lifecycleOwner.onShow()

        missingTimeoutJob?.cancel()
        missingTimeoutJob = sessionScope.launch {
            delay(2500L)
            if (screenshotFlow.value is ScreenshotState.Waiting) {
                Log.w("DichThuatGEM_VIS", "Timed out waiting for onHandleScreenshot")
                screenshotFlow.value = ScreenshotState.Missing
            }
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        super.onHandleScreenshot(screenshot)
        Log.d("DichThuatGEM_VIS", "Session onHandleScreenshot: null=${screenshot == null} size=${screenshot?.width}x${screenshot?.height} config=${screenshot?.config}")
        missingTimeoutJob?.cancel()
        if (screenshot == null) {
            screenshotFlow.value = ScreenshotState.Missing
            return
        }
        val softwareBitmap = if (screenshot.config == Bitmap.Config.HARDWARE) {
            screenshot.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            screenshot
        }
        screenshotFlow.value = if (softwareBitmap != null) {
            ScreenshotState.Ready(softwareBitmap)
        } else {
            ScreenshotState.Missing
        }
    }

    companion object {
        const val KEY_INTERNAL_RETRY = "internal_retry_screenshot"
    }

    override fun onHide() {
        missingTimeoutJob?.cancel()
        lifecycleOwner.onHide()
        super.onHide()
    }

    override fun onDestroy() {
        missingTimeoutJob?.cancel()
        sessionScope.cancel()
        lifecycleOwner.onDestroy()
        super.onDestroy()
    }

    private fun openActivityAndHide(intent: Intent) {
        runCatching { context.startActivity(intent) }
        hide()
    }

    private fun configureFullScreenWindow() {
        val dlg = window ?: return
        dlg.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                hide()
                true
            } else {
                false
            }
        }
        val win = dlg.window ?: return
        WindowCompat.setDecorFitsSystemWindows(win, false)
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        win.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
        win.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            win.attributes = win.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}
