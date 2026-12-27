package com.example.dichthuatgem

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.dichthuatgem.assistant.GemVoiceInteractionService
import com.example.dichthuatgem.gemini.GeminiClient
import com.example.dichthuatgem.settings.LanguageOption
import com.example.dichthuatgem.settings.SettingsRepository
import com.example.dichthuatgem.settings.TranslationTone
import com.example.dichthuatgem.ui.theme.DichThuatGEMTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = SettingsRepository.getInstance(applicationContext)

        // 1-Tap Instant Translate Mode: if API Key & Default Assistant are already configured,
        // tapping DichThuatGEM (e.g. from Xiaomi Smart Sidebar) immediately closes this window
        // and opens the Circle-to-Search translation overlay directly!
        if (tryInstantLaunchIfConfigured(intent, repo)) {
            return
        }

        window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.parseColor("#121318")))
        enableEdgeToEdge()
        setContent {
            DichThuatGEMTheme {
                MainSettingsScreen(
                    repository = repo,
                    onOpenAssistantSettings = { openAssistantSettings() },
                    onOpenBatterySettings = { openAppBatterySettings() },
                    onFinishAndTriggerOverlay = {
                        triggerOverlayOrWarn()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val repo = SettingsRepository.getInstance(applicationContext)
        tryInstantLaunchIfConfigured(intent, repo)
    }

    private fun tryInstantLaunchIfConfigured(
        launchIntent: Intent?,
        repo: SettingsRepository
    ): Boolean {
        val forceSettings = launchIntent?.getBooleanExtra(EXTRA_FORCE_SETTINGS, false) == true ||
            launchIntent?.action == ACTION_OPEN_SETTINGS
        val service = GemVoiceInteractionService.instance
        val assistantReady = service != null && GemVoiceInteractionService.isAssistantActive(this)

        if (repo.shouldAutoTriggerOnLaunch(forceSettings = forceSettings, isAssistantActive = assistantReady)) {
            window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            triggerOverlayAndCloseWindow(service!!)
            return true
        }
        return false
    }

    private fun triggerOverlayOrWarn() {
        val service = GemVoiceInteractionService.instance
        if (service != null) {
            triggerOverlayAndCloseWindow(service)
        } else {
            Toast.makeText(
                this,
                "Dịch vụ nền vừa bị hệ thống tạm ngủ. Hãy chọn lại TransByGem trong Trợ lý mặc định (không cần nhập lại Key)!",
                Toast.LENGTH_LONG
            ).show()
            openAssistantSettings()
        }
    }

    private fun triggerOverlayAndCloseWindow(service: GemVoiceInteractionService) {
        moveTaskToBack(true)
        finishAndRemoveTask()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        service.triggerSessionWithScreenshot(delayMs = 380L)
    }

    private fun openAppBatterySettings() {
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        runCatching { startActivity(appDetails) }
    }

    private fun openAssistantSettings() {
        val voiceIntent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        val defaultAppsIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        runCatching { startActivity(voiceIntent) }
            .recoverCatching { startActivity(defaultAppsIntent) }
    }

    companion object {
        const val EXTRA_FORCE_SETTINGS = "extra_force_settings"
        const val ACTION_OPEN_SETTINGS = "com.example.dichthuatgem.OPEN_SETTINGS"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainSettingsScreen(
    repository: SettingsRepository,
    onOpenAssistantSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onFinishAndTriggerOverlay: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings by repository.settings.collectAsState()

    var isAssistantActive by remember {
        mutableStateOf(GemVoiceInteractionService.isAssistantActive(context))
    }
    var isServiceBound by remember {
        mutableStateOf(GemVoiceInteractionService.instance != null)
    }
    var showApiKey by remember { mutableStateOf(false) }
    var customModelInput by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    var showSourceDropdown by remember { mutableStateOf(false) }
    var showTargetDropdown by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isAssistantActive = GemVoiceInteractionService.isAssistantActive(context)
                isServiceBound = GemVoiceInteractionService.instance != null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val versionName = remember(context) {
                    runCatching {
                        context.packageManager.getPackageInfo(context.packageName, 0).versionName
                    }.getOrNull() ?: "2.0.0"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "TransByGem ✨",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "v$versionName",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Text(
                    text = "Dịch màn hình AI có hồn • Không dùng Trợ năng (An toàn 100% với App Ngân Hàng)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 1. Default Digital Assistant & 1-Tap Instant Launch Setup Card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isAssistantActive) {
                        Color(0xFF132A1E)
                    } else {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (isAssistantActive) Color(0xFF34A853) else Color(0xFFF29900),
                            modifier = Modifier.size(10.dp)
                        ) {}
                        Text(
                            text = if (isAssistantActive) {
                                "Đã bật Trợ lý mặc định (Không dính Trợ năng)"
                            } else {
                                "Bước 1: Đặt làm Trợ lý kỹ thuật số mặc định"
                            },
                            fontWeight = FontWeight.Bold,
                            color = if (isAssistantActive) Color(0xFFB7F397) else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // 1-Tap Instant Launch Switch (for Xiaomi Smart Sidebar!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chạm icon App là mở khung Dịch ngay",
                                fontWeight = FontWeight.SemiBold,
                                color = if (isAssistantActive) Color.White else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Mở từ Thanh bên thông minh sẽ ẩn cửa sổ cài đặt và hiện thẳng giao diện dịch. Muốn vào lại Cài đặt: bấm nút ⚙ trên thanh dịch (hoặc nhấn giữ icon app).",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isAssistantActive) Color(0xFFD9FBE5) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = settings.instantLaunchEnabled,
                            onCheckedChange = { repository.setInstantLaunchEnabled(it) }
                        )
                    }

                    if (isAssistantActive && !isServiceBound) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF3E2A12),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "⚠ Xiaomi vừa cho dịch vụ Trợ lý ngủ đông sau thời gian dài không dùng (API Key của bạn vẫn được lưu an toàn). Bấm 'Khởi động lại Trợ lý' hoặc tắt 'Tiết kiệm pin' cho TransByGem để không bao giờ bị ngủ nữa.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFFE0B2)
                                )
                                OutlinedButton(onClick = onOpenBatterySettings) {
                                    Text("🔋 Tắt hạn chế pin Xiaomi (Không hạn chế)", maxLines = 1)
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = onOpenAssistantSettings,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = when {
                                    isAssistantActive && !isServiceBound -> "🔄 Khởi động lại"
                                    isAssistantActive -> "Cài đặt Trợ lý"
                                    else -> "Chọn Trợ lý"
                                },
                                maxLines = 1
                            )
                        }
                        if (isAssistantActive && isServiceBound) {
                            Button(
                                onClick = onFinishAndTriggerOverlay,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("🚀 Dịch ngay", maxLines = 1)
                            }
                        }
                    }
                }
            }

            // 2. Persistent API Key Card
            Card(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Gemini API Key (Tự động lưu cứng)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (settings.apiKey.isNotBlank()) {
                            val masked = if (settings.apiKey.length > 8) {
                                "${settings.apiKey.take(4)}••••${settings.apiKey.takeLast(4)}"
                            } else {
                                "✓ Đã lưu"
                            }
                            Text(
                                text = "✓ $masked",
                                color = Color(0xFF4CAF50),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    OutlinedTextField(
                        value = settings.apiKey,
                        onValueChange = { repository.updateApiKey(it) },
                        label = { Text("Dán mã AIza... từ Google AI Studio") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(onClick = { showApiKey = !showApiKey }) {
                                Text(if (showApiKey) "Ẩn" else "Hiện")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                if (!pasted.isNullOrBlank()) {
                                    repository.updateApiKey(pasted)
                                    statusBanner = true to "Đã dán và lưu API Key thành công!"
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text("Dán từ bộ nhớ tạm")
                        }
                        if (settings.apiKey.isNotBlank()) {
                            TextButton(onClick = { repository.updateApiKey("") }) {
                                Text("Xóa Key")
                            }
                        }
                    }
                }
            }

            // 3. Instant Model Switcher Card
            Card(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Model Gemini AI (Đổi tức thì, không mất Key)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Đang dùng: ${settings.selectedModel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        settings.availableModels.forEach { modelId ->
                            val selected = modelId == settings.selectedModel
                            FilterChip(
                                selected = selected,
                                onClick = { repository.selectModel(modelId) },
                                label = {
                                    Text(
                                        text = modelId,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = customModelInput,
                            onValueChange = { customModelInput = it },
                            label = { Text("Nhập tên Model khác") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (customModelInput.isNotBlank()) {
                                    repository.selectModel(customModelInput)
                                    customModelInput = ""
                                    statusBanner = true to "Đã chọn Model mới ngay lập tức!"
                                }
                            }
                        ) {
                            Text("Chọn")
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = {
                                isBusy = true
                                statusBanner = null
                                scope.launch {
                                    try {
                                        val fetched = GeminiClient.fetchAvailableModels(settings.apiKey)
                                        repository.mergeModels(fetched)
                                        statusBanner = true to "Đã cập nhật ${fetched.size} Model Gemini từ Google!"
                                    } catch (e: Exception) {
                                        statusBanner = false to (e.message ?: "Lỗi tải danh sách Model")
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("🔄 Tải Model", maxLines = 1)
                        }

                        Button(
                            enabled = !isBusy,
                            onClick = {
                                isBusy = true
                                statusBanner = null
                                scope.launch {
                                    try {
                                        val msg = GeminiClient.testModelConnection(
                                            apiKeyRaw = settings.apiKey,
                                            modelRaw = settings.selectedModel
                                        )
                                        statusBanner = true to msg
                                    } catch (e: Exception) {
                                        statusBanner = false to (e.message ?: "Lỗi kết nối Gemini")
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text("⚡ Dịch thử", maxLines = 1)
                        }
                    }

                    statusBanner?.let { (ok, message) ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (ok) Color(0xFF163222) else Color(0xFF3E1920),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = message,
                                color = if (ok) Color(0xFFB9F6CA) else Color(0xFFFFCDD2),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }

            // 4. Default Language Pair & Tone Card
            Card(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Ngôn ngữ & Văn phong dịch AI",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showSourceDropdown = true }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("Từ ngôn ngữ", style = MaterialTheme.typography.labelSmall)
                                Text(settings.sourceLanguage.displayName, fontWeight = FontWeight.SemiBold)
                            }
                            DropdownMenu(
                                expanded = showSourceDropdown,
                                onDismissRequest = { showSourceDropdown = false }
                            ) {
                                LanguageOption.entries.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text(lang.displayName) },
                                        onClick = {
                                            repository.setLanguages(lang, settings.targetLanguage)
                                            showSourceDropdown = false
                                        }
                                    )
                                }
                            }
                        }

                        TextButton(onClick = { repository.swapLanguages() }) {
                            Text("⇄", style = MaterialTheme.typography.titleLarge)
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showTargetDropdown = true }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("Sang ngôn ngữ", style = MaterialTheme.typography.labelSmall)
                                Text(settings.targetLanguage.displayName, fontWeight = FontWeight.SemiBold)
                            }
                            DropdownMenu(
                                expanded = showTargetDropdown,
                                onDismissRequest = { showTargetDropdown = false }
                            ) {
                                LanguageOption.entries.filter { it.canBeTarget }.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text(lang.displayName) },
                                        onClick = {
                                            repository.setLanguages(settings.sourceLanguage, lang)
                                            showTargetDropdown = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "Chế độ giọng văn Gemini:",
                        style = MaterialTheme.typography.labelLarge
                    )

                    TranslationTone.entries.forEach { tone ->
                        val selected = settings.tone == tone
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { repository.setTone(tone) }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = if (selected) "✓ ${tone.title}" else tone.title,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = tone.instruction,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
