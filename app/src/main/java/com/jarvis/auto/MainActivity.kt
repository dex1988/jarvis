package com.jarvis.auto

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.app.role.RoleManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.car.app.connection.CarConnection
import java.net.URI
import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.AiProvider
import com.jarvis.auto.data.ProviderConfig
import com.jarvis.auto.provider.ProviderModel
import com.jarvis.auto.voice.ConversationState
import com.jarvis.auto.voice.JarvisVoiceInteractionService
import com.jarvis.auto.voice.WakeWordService
import com.jarvis.auto.voice.WakeWordStatus
import java.util.Locale

private val Navy = Color(0xFF050B14)
private val Panel = Color(0xFF0D1724)
private val Cyan = Color(0xFF43D9F5)
private val Muted = Color(0xFF8DA4B9)

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var availableVoices by mutableStateOf<List<String>>(emptyList())
    private var assistantVoiceLaunch by mutableStateOf(false)
    private var assistantRoleHeld by mutableStateOf(false)
    private var speechAudioFocus: AudioFocusRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        assistantVoiceLaunch = intent.getBooleanExtra(JarvisVoiceInteractionService.EXTRA_START_ASSISTANT_VOICE, false)
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) {
                tts?.setAudioAttributes(speechAudioAttributes())
                availableVoices = tts?.voices.orEmpty()
                    .filter { it.locale.language in setOf("en", "nb", "no") }
                    .map { it.name }
                    .sorted()
            }

        }
        setContent {
            val vm: MainViewModel = viewModel()
            val state by vm.state.collectAsState()
            var screen by remember { mutableStateOf("assistant") }
            var keyInput by remember { mutableStateOf("") }
            var keyProviderId by remember { mutableStateOf(AiProvider.GEMINI.id) }
            var showKeyDialog by remember { mutableStateOf(false) }
            var enableWakeWordAfterRole by remember { mutableStateOf(false) }
            var autoCarModeOwned by remember { mutableStateOf(false) }
            val carConnectionType by remember { CarConnection(this).type }
                .observeAsState(initial = CarConnection.CONNECTION_TYPE_NOT_CONNECTED)
            val wakeWordStatus by WakeWordStatus.status.collectAsState()
            val roleManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                getSystemService(RoleManager::class.java)
            } else {
                null
            }
            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions(),
            ) { grants ->
                if (grants[Manifest.permission.RECORD_AUDIO] == true) {
                    startVoiceCapture(vm, state.settings.language)
                } else {
                    vm.setStatus(ConversationState.ERROR)
                }
            }
            val wakeWordPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions(),
            ) { grants ->
                val notificationsAllowed = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                if (grants[Manifest.permission.RECORD_AUDIO] == true && notificationsAllowed) {
                    vm.updateSettings { it.copy(wakeWordEnabled = true) }
                } else {
                    vm.setStatus(ConversationState.ERROR)
                }
            }
            val roleRequestLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                if (result.resultCode == RESULT_OK && enableWakeWordAfterRole) {
                    enableWakeWordAfterRole = false
                    wakeWordPermissionLauncher.launch(voicePermissions())
                } else {
                    enableWakeWordAfterRole = false
                }
            }
            val askForVoicePermissions: () -> Unit = {
                permissionLauncher.launch(voicePermissions())
            }
            val toggleWakeWord: () -> Unit = {
                if (state.settings.wakeWordEnabled) {
                    WakeWordService.stopNow(this)
                    vm.updateSettings { it.copy(wakeWordEnabled = false) }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    roleManager?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true &&
                    !roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
                ) {
                    enableWakeWordAfterRole = true
                    roleRequestLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
                } else {
                    wakeWordPermissionLauncher.launch(voicePermissions())
                }
            }

            LaunchedEffect(state.settings.wakeWordEnabled) {
                if (state.settings.wakeWordEnabled) {
                    resumeWakeWord(state.settings)
                } else {
                    WakeWordService.stopNow(this@MainActivity)
                }
            }
            LaunchedEffect(carConnectionType, state.settings.automaticCarMode, state.settings.carMode) {
                val connected = carConnectionType == CarConnection.CONNECTION_TYPE_PROJECTION
                when {
                    !state.settings.automaticCarMode -> {
                        if (autoCarModeOwned && state.settings.carMode) {
                            vm.updateSettings { it.copy(carMode = false) }
                        }
                        autoCarModeOwned = false
                    }
                    connected && !state.settings.carMode -> {
                        autoCarModeOwned = true
                        vm.updateSettings { it.copy(carMode = true) }
                    }
                    !connected && autoCarModeOwned -> {
                        if (state.settings.carMode) vm.updateSettings { it.copy(carMode = false) }
                        autoCarModeOwned = false
                    }
                }
            }
            LaunchedEffect(assistantVoiceLaunch) {
                if (assistantVoiceLaunch) {
                    assistantVoiceLaunch = false
                    askForVoicePermissions()
                }
            }

            LaunchedEffect(state.settings.textToSpeechVoice, availableVoices) {
                val selected = state.settings.textToSpeechVoice
                if (selected.isNotBlank()) {
                    tts?.voices?.firstOrNull { it.name == selected }?.let { tts?.voice = it }
                }
                tts?.setSpeechRate(state.settings.speechRate)
                tts?.setPitch(state.settings.speechPitch)
            }
            LaunchedEffect(state.transcript.lastOrNull()?.text, state.status) {
                val last = state.transcript.lastOrNull()
                if (last?.role == "assistant" && state.status == ConversationState.SPEAKING) {
                    val viewModel = vm
                    WakeWordService.stopNow(this@MainActivity)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            runOnUiThread {
                                abandonSpeechAudioFocus()
                                viewModel.setStatus(ConversationState.READY)
                                if (state.settings.followUpListening) {
                                    startVoiceCapture(viewModel, state.settings.language)
                                } else {
                                    resumeWakeWord(state.settings)
                                }
                            }
                        }
                        @Suppress("OVERRIDE_DEPRECATION")
                        override fun onError(utteranceId: String?) {
                            runOnUiThread {
                                abandonSpeechAudioFocus()
                                viewModel.setStatus(ConversationState.READY)
                                resumeWakeWord(state.settings)
                            }
                        }
                    })
                    if (!requestSpeechAudioFocus()) {
                        vm.setStatus(ConversationState.READY)
                        resumeWakeWord(state.settings)
                        return@LaunchedEffect
                    }
                    val speechOptions = Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, state.settings.speechVolume)
                    }
                    if (tts?.speak(last.text, TextToSpeech.QUEUE_FLUSH, speechOptions, "jarvis-${System.currentTimeMillis()}") != TextToSpeech.SUCCESS) {
                        abandonSpeechAudioFocus()
                        vm.setStatus(ConversationState.READY)
                        resumeWakeWord(state.settings)
                    }
                }
            }

            JarvisTheme {
                Surface(
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                    color = Navy,
                ) {
                    when (screen) {
                        "settings" -> SettingsScreen(
                            state = state,
                            voices = availableVoices,
                            wakeWordStatus = wakeWordStatus,
                            assistantRoleHeld = assistantRoleHeld,
                            onBack = { screen = "assistant" },
                            onShowKeyDialog = { providerId ->
                                keyProviderId = providerId
                                keyInput = ""
                                showKeyDialog = true
                            },
                            onDeleteKey = vm::deleteApiKey,
                            onRefreshModels = vm::refreshModels,
                            onTestProvider = vm::testProviderConnection,
                            onUpdate = vm::updateSettings,
                            onUpdateProvider = vm::updateProviderConfig,
                            onMoveProvider = vm::moveProvider,
                            onClearHistory = vm::clearHistory,
                            onRequestAssistantRole = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                    roleManager?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true
                                ) {
                                    roleRequestLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
                                }
                            },
                            onToggleWakeWord = toggleWakeWord,
                            onPreviewVoice = {
                                WakeWordService.stopNow(this)
                                if (!requestSpeechAudioFocus()) {
                                    resumeWakeWord(state.settings)
                                    return@SettingsScreen
                                }
                                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                    override fun onStart(utteranceId: String?) = Unit
                                    override fun onDone(utteranceId: String?) {
                                        runOnUiThread {
                                            abandonSpeechAudioFocus()
                                            resumeWakeWord(state.settings)
                                        }
                                    }
                                    @Suppress("OVERRIDE_DEPRECATION")
                                    override fun onError(utteranceId: String?) {
                                        runOnUiThread {
                                            abandonSpeechAudioFocus()
                                            resumeWakeWord(state.settings)
                                        }
                                    }
                                })
                                val options = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, state.settings.speechVolume) }
                                if (tts?.speak("Hello. I am ${state.settings.assistantName}, ready when you are.", TextToSpeech.QUEUE_FLUSH, options, "jarvis-preview") != TextToSpeech.SUCCESS) {
                                    abandonSpeechAudioFocus()
                                    resumeWakeWord(state.settings)
                                }
                            },
                        )
                        "diagnostics" -> DiagnosticsScreen(
                            state = state,
                            carConnectionType = carConnectionType,
                            wakeWordStatus = wakeWordStatus,
                            assistantRoleHeld = assistantRoleHeld,
                            onBack = { screen = "assistant" },
                            onTestProvider = vm::testProviderConnection,
                            onCopy = {
                                val report = buildDiagnosticsReport(state, carConnectionType)
                                getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("JARVIS diagnostics", report))
                            },
                            onExport = {
                                val report = buildDiagnosticsReport(state, carConnectionType)
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "JARVIS diagnostics")
                                    putExtra(Intent.EXTRA_TEXT, report)
                                }
                                startActivity(Intent.createChooser(share, "Export sanitized diagnostics"))
                            },
                        )
                        else -> AssistantScreen(
                            state = state,
                            onListen = askForVoicePermissions,
                            onStop = {
                                recognizer?.cancel()
                                tts?.stop()
                                abandonSpeechAudioFocus()
                                vm.cancelRequest()
                                stopService(Intent(this, com.jarvis.auto.voice.VoiceSessionService::class.java))
                                WakeWordService.stopNow(this)
                                vm.updateSettings { it.copy(wakeWordEnabled = false) }
                                vm.setStatus(ConversationState.READY)
                            },
                            onSend = vm::sendMessage,
                            onSettings = { screen = "settings" },
                            onDiagnostics = { screen = "diagnostics" },
                            onToggleCarMode = { vm.updateSettings { it.copy(carMode = !it.carMode) } },
                            onClearError = vm::clearError,
                        )
                    }
                    if (showKeyDialog) {
                        AlertDialog(
                            onDismissRequest = { showKeyDialog = false },
                            title = { Text("${AiProvider.fromId(keyProviderId)?.label ?: "Provider"} API key") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Stored encrypted with Android Keystore. Never included in logs.")
                                    BasicTextField(
                                        value = keyInput,
                                        onValueChange = { keyInput = it },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(12.dp),
                                        textStyle = TextStyle(color = Color.White),
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    if (keyInput.isNotBlank()) {
                                        vm.saveApiKey(keyProviderId, keyInput)
                                        keyInput = ""
                                        showKeyDialog = false
                                    }
                                }) { Text("Save securely") }
                            },
                            dismissButton = { TextButton(onClick = { showKeyDialog = false }) { Text("Cancel") } },
                        )
                    }
                }
            }
        }
    }

    private fun startVoiceCapture(vm: MainViewModel, language: String = Locale.getDefault().toLanguageTag()) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            vm.setStatus(ConversationState.ERROR)
            return
        }
        WakeWordService.stopNow(this)
        val serviceIntent = Intent(this, com.jarvis.auto.voice.VoiceSessionService::class.java)
        try {
            startForegroundService(serviceIntent)
        } catch (_: SecurityException) {
            vm.setStatus(ConversationState.ERROR)
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = vm.setStatus(ConversationState.LISTENING)
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = vm.setStatus(ConversationState.PROCESSING)
                override fun onError(error: Int) {
                    vm.setStatus(ConversationState.READY)
                    stopService(serviceIntent)
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (text.isNullOrBlank()) {
                        vm.setStatus(ConversationState.READY)
                    } else {
                        vm.sendMessage(text)
                    }
                    stopService(serviceIntent)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.ifBlank { Locale.getDefault().toLanguageTag() })
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            startListening(intent)
        }
    }

    private fun speechAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AudioAttributes.USAGE_ASSISTANT
                } else {
                    AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                },
            )
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun requestSpeechAudioFocus(): Boolean {
        abandonSpeechAudioFocus()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAudioAttributes())
            .setOnAudioFocusChangeListener { }
            .setWillPauseWhenDucked(false)
            .build()
        if (getSystemService(AudioManager::class.java).requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false
        }
        speechAudioFocus = request
        return true
    }

    private fun abandonSpeechAudioFocus() {
        speechAudioFocus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        speechAudioFocus = null
    }

    private fun resumeWakeWord(settings: AssistantSettings) {
        if (!settings.wakeWordEnabled) return
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, WakeWordService::class.java)
                    .setAction(WakeWordService.ACTION_START)
                    .putExtra(WakeWordService.EXTRA_LANGUAGE, settings.language),
            )
        } catch (_: SecurityException) {
            WakeWordStatus.update("Unavailable: Android denied microphone foreground service")
        } catch (_: IllegalStateException) {
            WakeWordStatus.update("Unavailable: Android blocked a background microphone service start")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        assistantVoiceLaunch = intent.getBooleanExtra(JarvisVoiceInteractionService.EXTRA_START_ASSISTANT_VOICE, false)
    }

    override fun onResume() {
        super.onResume()
        assistantRoleHeld = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        abandonSpeechAudioFocus()
        super.onDestroy()
    }

    private fun buildDiagnosticsReport(state: JarvisUiState, carConnectionType: Int): String = listOf(
        "JARVIS sanitized diagnostics",
        "Android: API ${Build.VERSION.SDK_INT} · ${Build.VERSION.RELEASE}",
        "Application: ${packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"}",
        "Microphone permission: ${if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "granted" else "not granted"}",
        "Assistant role: ${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)) "active" else "not active"}",
        "Wake-word setting: ${if (state.settings.wakeWordEnabled) WakeWordStatus.status.value else "off"}",
        "Android Auto connection: ${carConnectionLabel(carConnectionType)}",
        "Follow-up listening: ${state.settings.followUpListening}",
        "Automatic Car Mode: ${state.settings.automaticCarMode}",
        "Preferred model: ${state.settings.model.ifBlank { "none" }}",
        "Active provider: ${state.activeProviderId?.let(AiProvider::fromId)?.label ?: "none"}",
        "Active model: ${state.activeModel ?: "none"}",
        "Requested model: ${state.requestedModel ?: "none yet"}",
        "Providers: ${state.settings.providers.joinToString { config ->
            "${AiProvider.fromId(config.providerId)?.label ?: config.providerId} enabled=${config.enabled} freeOnly=${config.freeOnly} keySaved=${state.providerKeys[config.providerId] == true}"
        }}",
        "Automatic model fallback: ${state.settings.automaticModelFallback}",
        "Fallback attempts: ${state.fallbackAttempts}",
        "Fallback cooldown remaining: ${state.fallbackCooldownUntilMillis?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) } ?: 0L} ms",
        "API endpoint: ${sanitizedEndpoint(state.requestEndpoint)}",
        "HTTP status: ${state.httpStatusCode?.toString() ?: "not available"}",
        "Fallback trigger HTTP status: ${state.fallbackTriggerHttpStatusCode?.toString() ?: "not applicable"}",
        "Request duration: ${state.requestDurationMillis?.let { "$it ms" } ?: "not available"}",
        "Timeouts: connect ${com.jarvis.auto.gemini.GeminiApi.CONNECT_TIMEOUT_SECONDS}s · read ${com.jarvis.auto.gemini.GeminiApi.READ_TIMEOUT_SECONDS}s · no shorter call timeout",
        "Sanitized error: ${state.sanitizedErrorResponse ?: "none"}",
        "Last status: ${state.lastRequestStatus}",
        "Voice engine: Android SpeechRecognizer + Android TextToSpeech",
        "Bluetooth audio output: ${bluetoothCarConnectionLabel(getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::isBluetoothAudioDevice))}",
        "Spoken audio: assistant audio focus with transient media ducking; focus is abandoned after speech to permit playback restoration",
        "Steering-wheel assistant button: no public Samsung app API; system behavior requires device/vehicle testing",
    ).joinToString("\n")
}

@Composable
private fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = Cyan,
            onPrimary = Navy,
            background = Navy,
            surface = Panel,
            onSurface = Color.White,
        ),
        content = content,
    )
}

@Composable
private fun AssistantScreen(
    state: JarvisUiState,
    onListen: () -> Unit,
    onStop: () -> Unit,
    onSend: (String) -> Unit,
    onSettings: () -> Unit,
    onDiagnostics: () -> Unit,
    onToggleCarMode: () -> Unit,
    onClearError: () -> Unit,
) {
    var typedText by remember { mutableStateOf("") }
    val carMode = state.settings.carMode
    Column(
        modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Navy, Color(0xFF081827)))).padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("J A R V I S", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    "INDEPENDENT VOICE ASSISTANT",
                    color = Muted,
                    fontSize = 10.sp,
                    letterSpacing = 1.1.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onToggleCarMode) { Text(if (carMode) "CAR MODE ON" else "CAR MODE", color = Cyan) }
                if (!carMode) TextButton(onClick = onSettings) {
                    Text("SETTINGS", color = Cyan, maxLines = 1, softWrap = false)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (state.status == ConversationState.ERROR) Color(0xFFFF647C) else Cyan))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(statusLabel(state.status), color = Muted, fontSize = 12.sp)
                val primaryConfig = state.settings.providers.firstOrNull { it.enabled }
                val primaryProvider = primaryConfig?.providerId?.let(AiProvider::fromId)
                val primaryModel = if (primaryProvider == AiProvider.GEMINI) {
                    state.settings.model.ifBlank { primaryConfig?.model.orEmpty() }
                } else {
                    primaryConfig?.model.orEmpty()
                }
                Text(
                    "Primary: ${primaryProvider?.label ?: "None"} · ${primaryModel.ifBlank { "Auto model" }}",
                    color = Muted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val activeProvider = state.activeProviderId?.let(AiProvider::fromId)?.label
                Text(
                    "Active: ${activeProvider ?: "No provider"} · ${state.activeModel ?: "No model"}",
                    color = Muted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.status == ConversationState.RECONNECTING) {
                    Text(state.lastRequestStatus, color = Cyan, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(if (carMode) 12.dp else 22.dp))
        AiCore(
            state.status,
            onListen,
            carMode,
            state.status !in setOf(ConversationState.PROCESSING, ConversationState.RECONNECTING),
        )
        if (carMode) {
            Button(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(64.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8A2134)),
            ) {
                Text("STOP JARVIS", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text("ANDROID SPEECH RECOGNITION  ·  MULTI-PROVIDER AI  ·  ANDROID TTS", color = Muted, fontSize = 9.sp, textAlign = TextAlign.Center)
        if (!carMode) {
            Spacer(Modifier.height(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = onListen,
                    enabled = state.status !in setOf(ConversationState.PROCESSING, ConversationState.RECONNECTING),
                ) { Text("MICROPHONE", maxLines = 1, softWrap = false) }
                Button(onClick = onStop, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263747))) {
                    Text("STOP", maxLines = 1, softWrap = false)
                }
                TextButton(onClick = onDiagnostics) { Text("DIAGNOSTICS", maxLines = 1, softWrap = false) }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = typedText,
                    onValueChange = { typedText = it },
                    singleLine = true,
                    modifier = Modifier.weight(1f).background(Panel, RoundedCornerShape(18.dp)).padding(14.dp),
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                    decorationBox = { inner ->
                        if (typedText.isEmpty()) Text("Type a message…", color = Muted, fontSize = 15.sp)
                        inner()
                    },
                )
                TextButton(onClick = { if (typedText.isNotBlank()) { onSend(typedText); typedText = "" } }) {
                    Text("SEND", color = Cyan, maxLines = 1, softWrap = false)
                }
            }
        }
        if (state.error != null) {
            Card(Modifier.fillMaxWidth().padding(top = 12.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF351B27))) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                    Text(
                        state.error,
                        Modifier.weight(1f).heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                        color = Color(0xFFFFB8C2),
                        fontSize = 12.sp,
                    )
                    TextButton(onClick = onClearError) { Text("DISMISS") }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (state.transcript.isEmpty()) {
            Text(
                if (state.providerKeys.values.any { it }) "Ready when you are." else "Add an AI provider key in Settings to begin.",
                color = Muted,
                modifier = Modifier.padding(vertical = 12.dp),
                textAlign = TextAlign.Center,
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.streamingResponse?.takeIf(String::isNotEmpty)?.let { response ->
                    item {
                        Card(
                            Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF102634)),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text("JARVIS · STREAMING", color = Cyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(4.dp))
                                Text(response, color = Color.White, fontSize = if (carMode) 18.sp else 15.sp)
                            }
                        }
                    }
                }
                items(state.transcript.asReversed()) { item ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = if (item.role == "assistant") Color(0xFF102634) else Panel),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (item.role == "assistant") "JARVIS" else "YOU", color = Cyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(item.text, color = Color.White, fontSize = if (carMode) 18.sp else 15.sp)
                        }
                    }
                }
            }
        }
        if (!carMode) TextButton(onClick = onSettings) { Text("SETTINGS  ·  VOICE  ·  PERSONALITY", color = Muted) }
    }
}

@Composable
private fun AiCore(status: ConversationState, onListen: () -> Unit, carMode: Boolean, enabled: Boolean) {
    val transition = rememberInfiniteTransition(label = "core")
    val pulse by transition.animateFloat(
        initialValue = 0.96f,
        targetValue = if (carMode) 0.96f else if (status == ConversationState.LISTENING || status == ConversationState.SPEAKING) 1.08f else 1.015f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    Box(
        Modifier.size(if (carMode) 245.dp else 200.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2 * pulse
            drawCircle(Cyan.copy(alpha = 0.08f), radius = radius * 1.35f)
            drawCircle(Color(0xFF0B2433), radius = radius * 0.95f)
            drawCircle(Cyan.copy(alpha = 0.6f), radius = radius * 0.95f, style = Stroke(width = 2.dp.toPx()))
            drawCircle(Color(0xFF1E99BA).copy(alpha = 0.4f), radius = radius * 0.72f, style = Stroke(width = 1.dp.toPx()))
        }
        Button(
            onClick = onListen,
            modifier = Modifier.size(if (carMode) 156.dp else 126.dp),
            shape = CircleShape,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF123749)),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (status == ConversationState.LISTENING) "LISTENING" else "TALK", fontSize = if (carMode) 19.sp else 16.sp, fontWeight = FontWeight.Bold)
                Text("TAP TO SPEAK", fontSize = 9.sp, color = Muted)
            }
        }
    }
    Text(statusLabel(status), color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
}

@Composable
private fun SettingsScreen(
    state: JarvisUiState,
    voices: List<String>,
    wakeWordStatus: String,
    assistantRoleHeld: Boolean,
    onBack: () -> Unit,
    onShowKeyDialog: (String) -> Unit,
    onDeleteKey: (String) -> Unit,
    onRefreshModels: (String) -> Unit,
    onTestProvider: (String) -> Unit,
    onUpdate: ((AssistantSettings) -> AssistantSettings) -> Unit,
    onUpdateProvider: (String, (ProviderConfig) -> ProviderConfig) -> Unit,
    onMoveProvider: (String, Int) -> Unit,
    onClearHistory: () -> Unit,
    onRequestAssistantRole: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onPreviewVoice: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Navy).padding(horizontal = 18.dp)) {
        TextButton(onClick = onBack) { Text("←  BACK", color = Cyan) }
        Text(
            "Settings",
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp),
        ) {
            item {
                SettingsCard("SYSTEM ASSISTANT · ANDROID") {
                    Text(
                        "Set JARVIS as Android's default assistant to use system assistant gestures and buttons exposed by this device.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    OutlinedButton(onClick = onRequestAssistantRole) {
                        Text(if (assistantRoleHeld) "JARVIS IS DEFAULT ASSISTANT" else "CHOOSE JARVIS AS DEFAULT")
                    }
                    ToggleRow("Hey JARVIS · on-device listening", state.settings.wakeWordEnabled, onToggleWakeWord)
                    Text(
                        "$wakeWordStatus. Uses the installed on-device speech recognizer; it is not a dedicated low-power hotword model. Availability and battery use depend on the device.",
                        color = Muted,
                        fontSize = 11.sp,
                    )
                    ToggleRow("Listen for a follow-up after each reply", state.settings.followUpListening) {
                        onUpdate { it.copy(followUpListening = !it.followUpListening) }
                    }
                    Text(
                        "JARVIS waits until its spoken reply finishes before reopening the microphone.",
                        color = Muted,
                        fontSize = 11.sp,
                    )
                    ToggleRow("Automatic Car Mode on Android Auto connection", state.settings.automaticCarMode) {
                        onUpdate { it.copy(automaticCarMode = !it.automaticCarMode) }
                    }
                    Text(
                        "Android Auto connection detection does not make the JARVIS phone interface appear on the car display.",
                        color = Muted,
                        fontSize = 11.sp,
                    )
                }
            }
            item {
                SettingsCard("AI PROVIDERS · PRIORITY FAILOVER") {
                    ToggleRow("Automatic Provider Failover", state.settings.automaticModelFallback) {
                        onUpdate { it.copy(automaticModelFallback = !it.automaticModelFallback) }
                    }
                    Text(
                        "Move a provider to set its priority. Groq is the recommended primary; Gemini 3.8 Flash is the backup. Failover is bounded and keeps one final reply in conversation history.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    state.settings.providers.forEachIndexed { index, config ->
                        val provider = AiProvider.fromId(config.providerId) ?: return@forEachIndexed
                        Column(
                            Modifier.fillMaxWidth().background(Color(0xFF08111D), RoundedCornerShape(10.dp)).padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "${index + 1}. ${provider.label}${if (index == 0) " · PRIMARY" else ""}",
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        if (state.providerKeys[provider.id] == true) "API key encrypted on this device"
                                        else "API key not configured",
                                        color = Muted,
                                        fontSize = 11.sp,
                                    )
                                }
                                TextButton(onClick = { onMoveProvider(provider.id, -1) }, enabled = index > 0) {
                                    Text("↑", color = Cyan)
                                }
                                TextButton(
                                    onClick = { onMoveProvider(provider.id, 1) },
                                    enabled = index < state.settings.providers.lastIndex,
                                ) { Text("↓", color = Cyan) }
                            }
                            ToggleRow("Enable ${provider.label}", config.enabled) {
                                onUpdateProvider(provider.id) { it.copy(enabled = !it.enabled) }
                            }
                            ToggleRow("Free Only", config.freeOnly) {
                                onUpdateProvider(provider.id) { it.copy(freeOnly = !it.freeOnly) }
                            }
                            if (provider == AiProvider.CUSTOM) {
                                Text("HTTPS OpenAI-compatible base URL", color = Color.White, fontSize = 12.sp)
                                BasicTextField(
                                    value = config.endpoint,
                                    onValueChange = { value ->
                                        onUpdateProvider(provider.id) { it.copy(endpoint = value.take(300)) }
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(10.dp),
                                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                                    decorationBox = { inner ->
                                        if (config.endpoint.isEmpty()) Text("https://your-provider.example/v1", color = Muted)
                                        inner()
                                    },
                                )
                            }
                            ModelPicker(
                                models = state.providerModels[provider.id].orEmpty(),
                                selected = if (provider == AiProvider.GEMINI) state.settings.model else config.model,
                                onSelect = { model -> onUpdateProvider(provider.id) { it.copy(model = model) } },
                            )
                            Text(
                                state.providerDiagnostics[provider.id] ?: "Model list not refreshed",
                                color = Muted,
                                fontSize = 11.sp,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(onClick = { onShowKeyDialog(provider.id) }) {
                                    Text(if (state.providerKeys[provider.id] == true) "REPLACE KEY" else "ADD KEY")
                                }
                                if (state.providerKeys[provider.id] == true) {
                                    TextButton(onClick = { onDeleteKey(provider.id) }) {
                                        Text("DELETE KEY", color = Color(0xFFFF7185))
                                    }
                                }
                                TextButton(
                                    onClick = { onRefreshModels(provider.id) },
                                    enabled = state.providerKeys[provider.id] == true,
                                ) { Text("DISCOVER MODELS") }
                                TextButton(
                                    onClick = { onTestProvider(provider.id) },
                                    enabled = state.providerKeys[provider.id] == true &&
                                        state.status !in setOf(ConversationState.PROCESSING, ConversationState.RECONNECTING),
                                ) { Text("TEST") }
                            }
                            Text("Keys are sent only to this provider. ${provider.label} receives prompts and conversation context when selected or used during failover.", color = Muted, fontSize = 10.sp)
                        }
                    }
                    Text(
                        "Free Only admits models only when the provider explicitly reports zero input and output pricing (or provides a :free model). Unknown pricing is treated as paid. Groq's recommended openai/gpt-oss-120b is paid in its current catalog, so Free Only will not select it.",
                        color = Muted,
                        fontSize = 11.sp,
                    )
                }
            }
            item {
                SettingsCard("VOICE · ANDROID TEXT TO SPEECH") {
                    Text("Speech input uses Android SpeechRecognizer. Spoken replies use voices installed on this phone.", color = Muted, fontSize = 12.sp)
                    VoicePicker(voices, state.settings.textToSpeechVoice) { value -> onUpdate { it.copy(textToSpeechVoice = value) } }
                    OutlinedButton(onClick = onPreviewVoice) { Text("PREVIEW DEVICE VOICE") }
                    SettingSlider("Speech speed", state.settings.speechRate, 0.6f..1.5f, { "%.1fx".format(it) }) { value ->
                        onUpdate { it.copy(speechRate = value) }
                    }
                    SettingSlider("Speech pitch", state.settings.speechPitch, 0.7f..1.4f, { "%.1f".format(it) }) { value ->
                        onUpdate { it.copy(speechPitch = value) }
                    }
                    SettingSlider("Speech volume", state.settings.speechVolume, 0f..1f, { "${(it * 100).toInt()}%" }) { value ->
                        onUpdate { it.copy(speechVolume = value) }
                    }
                    Text("Gemini Live is not active in this version. Gemini voice presets (e.g. Charon) are therefore not offered as working settings.", color = Muted, fontSize = 11.sp)
                }
            }
            item {
                SettingsCard("PERSONALITY") {
                    Text("Assistant name", color = Color.White, fontSize = 13.sp)
                    BasicTextField(
                        value = state.settings.assistantName,
                        onValueChange = { name -> onUpdate { it.copy(assistantName = name.take(40)) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF08111D), RoundedCornerShape(8.dp)).padding(10.dp),
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                    )
                    PresetPicker(state.settings.preset) { preset ->
                        onUpdate { current ->
                            val values = when (preset) {
                                "Professional" -> current.copy(humor = 10f, sarcasm = 5f, formality = 90f, friendliness = 55f, enthusiasm = 35f, responseLength = 45f, directness = 80f)
                                "Sarcastic" -> current.copy(humor = 85f, sarcasm = 90f, formality = 20f, friendliness = 45f, enthusiasm = 40f, responseLength = 25f, directness = 80f)
                                "Friendly" -> current.copy(humor = 45f, sarcasm = 10f, formality = 20f, friendliness = 95f, enthusiasm = 75f, responseLength = 40f, directness = 55f)
                                "Minimalist" -> current.copy(humor = 20f, sarcasm = 5f, formality = 50f, friendliness = 45f, enthusiasm = 20f, responseLength = 5f, directness = 95f)
                                "JARVIS" -> AssistantSettings()
                                else -> current
                            }
                            values.copy(preset = preset)
                        }
                    }
                    listOf(
                        "Humor" to state.settings.humor,
                        "Sarcasm" to state.settings.sarcasm,
                        "Formality" to state.settings.formality,
                        "Friendliness" to state.settings.friendliness,
                        "Enthusiasm" to state.settings.enthusiasm,
                        "Response length" to state.settings.responseLength,
                        "Directness" to state.settings.directness,
                    ).forEach { (label, value) ->
                        SettingSlider(label, value, 0f..100f, { "${it.toInt()}%" }) { changed ->
                            onUpdate { current ->
                                val updated = when (label) {
                                    "Humor" -> current.copy(humor = changed)
                                    "Sarcasm" -> current.copy(sarcasm = changed)
                                    "Formality" -> current.copy(formality = changed)
                                    "Friendliness" -> current.copy(friendliness = changed)
                                    "Enthusiasm" -> current.copy(enthusiasm = changed)
                                    "Response length" -> current.copy(responseLength = changed)
                                    else -> current.copy(directness = changed)
                                }
                                updated.copy(preset = "Custom")
                            }
                        }
                    }
                }
            }
            item {
                SettingsCard("BEHAVIOUR & PRIVACY") {
                    LanguagePicker(state.settings.language) { language -> onUpdate { it.copy(language = language) } }
                    ToggleRow("Address me as sir", state.settings.addressAsSir) { onUpdate { it.copy(addressAsSir = it.addressAsSir.not()) } }
                    ToggleRow("Save conversation history", state.settings.saveHistory) {
                        onUpdate { it.copy(saveHistory = !it.saveHistory) }
                    }
                    Text("When enabled, recent turns are stored locally on this device. Conversation content is not included in exported diagnostics.", color = Muted, fontSize = 11.sp)
                    InstructionsEditor(state.settings.customInstructions) { text -> onUpdate { it.copy(customInstructions = text, preset = "Custom") } }
                    TextButton(onClick = onClearHistory) { Text("DELETE CURRENT CONVERSATION", color = Color(0xFFFF7185)) }
                }
            }
            item { Text("Car mode uses a simplified phone interface; no settings can be changed through the projected car display.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 24.dp)) }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            content()
        }
    }
}

@Composable
private fun ModelPicker(
    models: List<ProviderModel>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = models.isNotEmpty()) {
            Text(selected.ifBlank { if (models.isEmpty()) "DISCOVER MODELS FIRST" else "SELECT MODEL" }, maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            models.forEach { model ->
                DropdownMenuItem(
                    text = {
                        Text(
                            model.id + if (model.free) " · FREE" else "",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        onSelect(model.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, display: (Float) -> String, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = Color.White, fontSize = 13.sp)
            Text(display(value), color = Cyan, fontSize = 12.sp)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color = Color.White, fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = { onChange() })
    }
}

@Composable
private fun PresetPicker(current: String, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("PRESET: $current") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf("JARVIS", "Professional", "Sarcastic", "Friendly", "Minimalist", "Custom").forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { select(option); expanded = false })
            }
        }
    }
}

@Composable
private fun LanguagePicker(current: String, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("LANGUAGE: ${if (current == "nb-NO") "Norwegian" else "English"}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf("en-US" to "English", "nb-NO" to "Norwegian").forEach { (code, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { select(code); expanded = false })
            }
        }
    }
}

@Composable
private fun VoicePicker(voices: List<String>, current: String, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = voices.isNotEmpty()) {
            Text(current.ifBlank { "CHOOSE INSTALLED DEVICE VOICE" })
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            voices.forEach { voice -> DropdownMenuItem(text = { Text(voice) }, onClick = { select(voice); expanded = false }) }
        }
    }
    if (voices.isEmpty()) Text("No matching installed English or Norwegian system voices detected.", color = Muted, fontSize = 11.sp)
}

@Composable
private fun InstructionsEditor(value: String, onChange: (String) -> Unit) {
    Column {
        Text("System instructions", color = Color.White, fontSize = 13.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().height(150.dp).background(Color(0xFF08111D), RoundedCornerShape(8.dp)).padding(10.dp),
            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
            decorationBox = { inner -> if (value.isEmpty()) Text("Enter custom instructions…", color = Muted); inner() },
        )
    }
}

@Composable
private fun DiagnosticsScreen(
    state: JarvisUiState,
    carConnectionType: Int,
    wakeWordStatus: String,
    assistantRoleHeld: Boolean,
    onBack: () -> Unit,
    onTestProvider: (String) -> Unit,
    onCopy: () -> Unit,
    onExport: () -> Unit,
) {
    val context = LocalContext.current
    val micAllowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val audioManager = context.getSystemService(AudioManager::class.java)
    val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).map(::deviceLabel)
    val outputDeviceInfos = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val outputDevices = outputDeviceInfos.map(::deviceLabel)
    val bluetoothOutputs = outputDeviceInfos.filter(::isBluetoothAudioDevice)
    val activeRoute = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        audioManager.communicationDevice?.let(::deviceLabel) ?: "System-selected media route"
    } else {
        "System-selected route (API < 31)"
    }
    val versionName = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    Column(Modifier.fillMaxSize().background(Navy).padding(horizontal = 20.dp)) {
        TextButton(onClick = onBack) { Text("←  BACK", color = Cyan) }
        Text(
            "Diagnostics",
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
        val diagnostics = listOf(
            "Android" to "API ${Build.VERSION.SDK_INT} · ${Build.VERSION.RELEASE}",
            "App version" to "$versionName${if (BuildConfig.DEBUG) " (debug)" else ""}",
            "Microphone permission" to if (micAllowed) "Granted" else "Not granted",
            "Available audio inputs" to inputDevices.ifEmpty { listOf("No input devices reported") }.joinToString(", "),
            "Available audio outputs" to outputDevices.ifEmpty { listOf("No output devices reported") }.joinToString(", "),
            "Active communication route" to activeRoute,
            "Bluetooth / car microphone" to if (inputDevices.any { "bluetooth" in it.lowercase() }) "Bluetooth input device is visible; actual speech route is system-controlled" else "No Bluetooth input reported; Android selects the available microphone",
            "Bluetooth car audio" to bluetoothCarConnectionLabel(bluetoothOutputs),
            "Android Auto connection" to carConnectionLabel(carConnectionType),
            "Assistant role" to if (assistantRoleHeld) "JARVIS is the selected default assistant" else "JARVIS is not the selected default assistant",
            "On-device wake word" to if (state.settings.wakeWordEnabled) wakeWordStatus else "Off",
            "Follow-up listening" to if (state.settings.followUpListening) "Enabled; begins after TTS completes" else "Disabled",
            "Automatic Car Mode" to if (state.settings.automaticCarMode) "Enabled for Android Auto projection connections" else "Disabled",
            "Foreground voice session" to "Microphone foreground service runs only after a user action; Android may restrict background starts",
            "Provider connection" to state.lastRequestStatus,
            "Primary provider" to (state.settings.providers.firstOrNull { it.enabled }?.providerId?.let(AiProvider::fromId)?.label ?: "None enabled"),
            "Active provider" to (state.activeProviderId?.let(AiProvider::fromId)?.label ?: "None selected"),
            "Active model" to (state.activeModel ?: "None selected"),
            "Actually requested model" to (state.requestedModel ?: "No request sent"),
            "Automatic model fallback" to if (state.settings.automaticModelFallback) "Enabled" else "Disabled",
            "Fallback attempts" to state.fallbackAttempts.toString(),
            "Fallback cooldown remaining" to "${state.fallbackCooldownUntilMillis?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) } ?: 0L} ms",
            "API endpoint" to sanitizedEndpoint(state.requestEndpoint),
            "HTTP status" to (state.httpStatusCode?.toString() ?: "Not available"),
            "Fallback trigger HTTP status" to (state.fallbackTriggerHttpStatusCode?.toString() ?: "Not applicable"),
            "Request duration" to (state.requestDurationMillis?.let { "$it ms" } ?: "Not available"),
            "Timeout configuration" to "Connect ${com.jarvis.auto.gemini.GeminiApi.CONNECT_TIMEOUT_SECONDS}s · read ${com.jarvis.auto.gemini.GeminiApi.READ_TIMEOUT_SECONDS}s · no shorter outer timeout",
            "Sanitized error response" to (state.sanitizedErrorResponse ?: "None"),
            "Voice engine" to "Android SpeechRecognizer + Android TextToSpeech (Gemini Live inactive)",
            "Android Auto" to "Connection is detected with AndroidX CarConnection. JARVIS does not declare an Android Auto projection category.",
            "Audio focus" to "TTS requests transient focus with ducking; releasing focus allows media playback to restore.",
            "Steering-wheel button" to "No public Samsung app API is available; compatibility depends on device/vehicle configuration.",
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(diagnostics) { (label, detail) ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(label, color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(detail, color = Color.White, fontSize = 13.sp)
                    }
                }
            }
            items(state.settings.providers) { config ->
                val provider = AiProvider.fromId(config.providerId) ?: return@items
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(provider.label, color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Enabled: ${config.enabled} · Free Only: ${config.freeOnly} · Key: ${state.providerKeys[provider.id] == true}",
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                        Text(
                            state.providerDiagnostics[provider.id] ?: "Not tested",
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                        OutlinedButton(
                            onClick = { onTestProvider(provider.id) },
                            enabled = state.providerKeys[provider.id] == true &&
                                state.status !in setOf(ConversationState.PROCESSING, ConversationState.RECONNECTING),
                        ) { Text("TEST ${provider.label.uppercase()}") }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onCopy) { Text("COPY DIAGNOSTICS", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = onExport) { Text("EXPORT", maxLines = 1, softWrap = false) }
                    }
                    Text(
                        "Diagnostics exclude API credentials and conversation content.",
                        color = Muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                }
            }
        }
    }
}

private fun deviceLabel(device: AudioDeviceInfo): String {
    val type = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth communication"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth media"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        else -> "Audio device ${device.type}"
    }
    return "$type (${device.productName})"
}

private fun voicePermissions(): Array<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

private fun isBluetoothAudioDevice(device: AudioDeviceInfo): Boolean =
    device.type in setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    ) || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        device.type in setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)

private fun bluetoothCarConnectionLabel(devices: List<AudioDeviceInfo>): String {
    if (devices.isEmpty()) return "No Bluetooth audio device reported"
    val names = devices.joinToString { it.productName }
    val likelyVehicle = devices.any { device ->
        device.productName.toString().contains(
            Regex("car|vehicle|auto|hands.?free|head.?unit|car.?kit", RegexOption.IGNORE_CASE),
        )
    }
    return if (likelyVehicle) {
        "Likely car/head-unit audio: $names; Android controls routing"
    } else {
        "Bluetooth audio connected (vehicle identity unknown): $names"
    }
}

private fun carConnectionLabel(type: Int): String = when (type) {
    CarConnection.CONNECTION_TYPE_PROJECTION -> "Android Auto projection connected"
    CarConnection.CONNECTION_TYPE_NATIVE -> "Android Automotive OS connected"
    else -> "Not connected"
}

private fun sanitizedEndpoint(value: String): String = runCatching {
    val uri = URI(value)
    val host = uri.host ?: return@runCatching "not available"
    val port = if (uri.port >= 0) ":${uri.port}" else ""
    "${uri.scheme}://$host$port/…"
}.getOrDefault("not available")

private fun statusLabel(status: ConversationState): String = when (status) {
    ConversationState.DISCONNECTED -> "DISCONNECTED"
    ConversationState.READY -> "READY"
    ConversationState.LISTENING -> "LISTENING"
    ConversationState.PROCESSING -> "THINKING"
    ConversationState.SPEAKING -> "SPEAKING"
    ConversationState.RECONNECTING -> "RECONNECTING"
    ConversationState.ERROR -> "ACTION REQUIRED"
}
