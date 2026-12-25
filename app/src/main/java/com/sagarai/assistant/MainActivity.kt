package com.sagarai.assistant

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.AudioRecord
import android.media.AudioFormat
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.AudioAttributes
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date
import java.io.File
import android.provider.Settings

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private lateinit var secureKeyStore: SecureKeyStore
    private val aiBrain = AiBrain()
    private lateinit var actionDispatcher: ActionDispatcher

    private var heardText by mutableStateOf("Tap the microphone and speak.")
    private var pendingVoiceTranscript by mutableStateOf("")
    private var showVoiceTranscriptDialog by mutableStateOf(false)
    private var reviewBeforeSend by mutableStateOf(true)
    private var showApiKeyPrompt by mutableStateOf(false)
    private var apiKeyPromptProvider by mutableStateOf("OpenAI")
    private var cloudNeuralTts by mutableStateOf(true)
    private var handsFreeBargeIn by mutableStateOf(false)
    private var chatMemorySummary by mutableStateOf("")
    private var voiceMemorySummary by mutableStateOf("")
    private var chatExchangeCount = 0
    private var voiceExchangeCount = 0
    private var lastChatSummaryCount = 0
    private var lastVoiceSummaryCount = 0
    private var cloudTtsPlayer: MediaPlayer? = null
    private var cloudTtsFile: File? = null
    @Volatile private var bargeInMonitoring = false
    private var bargeInRecorder: AudioRecord? = null
    private var bargeInThread: Thread? = null
    private var bargeInEchoCanceler: AcousticEchoCanceler? = null
    private var bargeInNoiseSuppressor: NoiseSuppressor? = null
    private var statusText by mutableStateOf("Sagar-AI systems ready")
    private var jsonLog by mutableStateOf("{ }")
    private var showQuotaActions by mutableStateOf(false)
    private var isListening by mutableStateOf(false)
    private var recognitionStarting = false
    private var isTtsSpeaking = false
    private var speechSequence = 0L
    private var finalSpeechUtteranceId = ""
    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val recognitionAudioFocusListener = AudioManager.OnAudioFocusChangeListener { }
    private var activeSession by mutableStateOf(false)
    private var storyText by mutableStateOf("")
    private var storyStatus by mutableStateOf("")
    private var storyBusy by mutableStateOf(false)
    private var wakeWord by mutableStateOf("jarvis")
    private var voiceQualityNote by mutableStateOf("Checking installed voice quality…")
    private val sessionHandler = Handler(Looper.getMainLooper())
    private var lastSessionActivity = 0L
    private val sessionTimeout = Runnable { if (activeSession && System.currentTimeMillis() - lastSessionActivity >= 120000L) sleepActiveSession() }
    private val followUpRunnable = Runnable { if (activeSession && System.currentTimeMillis() - lastSessionActivity < 120000L && !isListening && !recognitionStarting && !isTtsSpeaking && textToSpeech?.isSpeaking != true) requestOrStartListening() }
    private val storyStopListenRunnable = Runnable { if (activeSession && storyText.isNotBlank() && textToSpeech?.isSpeaking != true && !isListening && !recognitionStarting) requestOrStartListening() }
    private var alwaysListen by mutableStateOf(false)
    private var pendingWakeEnable = false
    private var showSettings by mutableStateOf(false)
    private var selectedProvider by mutableStateOf("OpenAI")
    private var openAiModel by mutableStateOf("gpt-4.1-mini")
    private var geminiModel by mutableStateOf("gemini-3.8-flash")
    private var apiKeyInput by mutableStateOf("")
    private var settingsMessage by mutableStateOf("")
    private var pendingTorchCommand: AssistantCommand? = null
    private var pendingCallCommand: AssistantCommand? = null
    private var pendingCallNumber by mutableStateOf("")
    private var pendingCallName by mutableStateOf("")
    private var pendingCallClarification by mutableStateOf(false)
    private val localState by lazy { getSharedPreferences("sagar_ai_local_state", MODE_PRIVATE) }
    private var busyMode by mutableStateOf(false)
    private var missedSummary by mutableStateOf("No missed-call summary recorded yet.")
    private var missedSummaryInput by mutableStateOf("")
    private var accessibilityEnabled by mutableStateOf(false)
    private var showAccessibilityDialog by mutableStateOf(false)
    private var accessibilityPromptReason by mutableStateOf("This action needs Sagar-AI Accessibility Service.")
    private var pendingAccessibilityCommand: AssistantCommand? = null
    private var permissionRefresh by mutableStateOf(0)
    private var missedCallDetails by mutableStateOf("")
    private var zomatoQuery by mutableStateOf("")
    private var socialCaption by mutableStateOf("")
    private var workflowMessage by mutableStateOf("")
    private var isGeneratingCaption by mutableStateOf(false)
    private var isSummarizingCall by mutableStateOf(false)
    private var voiceSpeed by mutableStateOf(0.94f)
    private var voicePitch by mutableStateOf(0.98f)
    private var voiceGender by mutableStateOf("female")
    private var ttsHindi by mutableStateOf(true)
    private var chatQuestion by mutableStateOf("")
    private var chatHistory by mutableStateOf(listOf<Pair<String, String>>())
    private var voiceConversationHistory by mutableStateOf(listOf<Pair<String, String>>())
    private var chatStatus by mutableStateOf("")
    private var isChatBusy by mutableStateOf(false)
    private var photoEditPrompt by mutableStateOf("")
    private var photoEditMessage by mutableStateOf("")
    private var selectedPhotoUri by mutableStateOf<Uri?>(null)
    private var selectedPhotoBitmap by mutableStateOf<ImageBitmap?>(null)
    private var editedPhotoBitmap by mutableStateOf<ImageBitmap?>(null)
    private var isEditingPhoto by mutableStateOf(false)

    private val photoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        selectedPhotoUri = uri
        selectedPhotoBitmap = uri?.let { decodePhotoPreview(it) }
        editedPhotoBitmap = null
        photoEditMessage = if (uri == null) "No photo selected." else
            if (selectedPhotoBitmap != null) "Photo selected. Add an editing instruction."
            else "Could not preview this photo. Please choose another image."
    }

    private val audioPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingWakeEnable) {
            pendingWakeEnable = false
            requestNotificationPermissionAndStartWake()
        } else if (granted) { beginActiveSession(); startListening() }
        else {
            pendingWakeEnable = false
            alwaysListen = false
            localState.edit().putBoolean("always_listen", false).apply()
            statusText = "Microphone permission is required for voice commands."
        }
    }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startJarvisWakeService() else {
            alwaysListen = false
            localState.edit().putBoolean("always_listen", false).apply()
            statusText = "Notification permission is required for the persistent wake-listener notification."
        }
    }

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val command = pendingTorchCommand
        pendingTorchCommand = null
        if (granted && command != null) executeAndroidAction(command)
        else if (!granted) statusText = "Camera permission denied; torch action was not run."
    }

    private val callPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val command = pendingCallCommand
        if (granted && command != null) resolveCallAndConfirm(command)
        else {
            pendingCallCommand = null
            if (!granted) {
                statusText = "Phone permission denied; no call was placed."
                speak(statusText)
            }
        }
    }

    private val contactsPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val command = pendingCallCommand
        if (granted && command != null) requestCallPhonePermission(command)
        else {
            pendingCallCommand = null
            pendingCallClarification = true
            statusText = "Contacts permission denied. Say the full phone number to continue, or enable Contacts permission in Android Settings."
            speak(statusText)
        }
    }

    private val callLogPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) loadLastMissedCall()
        else {
            workflowMessage = "Call-log permission denied. You can still add a manual summary note."
            statusText = workflowMessage
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureKeyStore = SecureKeyStore(this)
        actionDispatcher = ActionDispatcher(this)
        selectedProvider = secureKeyStore.getProvider()
        openAiModel = localState.getString("openai_model", "gpt-4.1-mini") ?: "gpt-4.1-mini"
        geminiModel = localState.getString("gemini_model", "gemini-3.8-flash") ?: "gemini-3.8-flash"
        busyMode = localState.getBoolean("busy_mode", false)
        voiceSpeed = localState.getFloat("tts_voice_speed", 0.94f).coerceIn(0.85f, 1.05f)
        voicePitch = localState.getFloat("tts_voice_pitch", 0.98f).coerceIn(0.90f, 1.10f)
        voiceGender = localState.getString("tts_voice_gender", "female") ?: "female"
        reviewBeforeSend = localState.getBoolean("review_before_send", false)
        cloudNeuralTts = localState.getBoolean("cloud_neural_tts", true)
        handsFreeBargeIn = localState.getBoolean("hands_free_barge_in", false)
        chatMemorySummary = localState.getString("chat_memory_summary", "").orEmpty()
        voiceMemorySummary = localState.getString("voice_memory_summary", "").orEmpty()
        chatExchangeCount = localState.getInt("chat_exchange_count", 0)
        voiceExchangeCount = localState.getInt("voice_exchange_count", 0)
        lastChatSummaryCount = localState.getInt("chat_summary_count", 0)
        lastVoiceSummaryCount = localState.getInt("voice_summary_count", 0)
        chatHistory = loadChatHistory()
        voiceConversationHistory = loadConversationHistory("voice_conversation_history")
        ttsHindi = localState.getBoolean("tts_hindi_locale", true)
        wakeWord = localState.getString(JarvisWakeService.KEY_WAKE_WORD, "jarvis") ?: "jarvis"
        alwaysListen = localState.getBoolean("always_listen", false)
        missedSummary = localState.getString("last_missed_summary", "No missed-call summary recorded yet.")
            ?: "No missed-call summary recorded yet."
        accessibilityEnabled = isAccessibilityServiceEnabled()
        textToSpeech = TextToSpeech(this, this)

        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        recognitionStarting = false
                        isListening = true
                        statusText = "Listening…"
                    }
                    override fun onBeginningOfSpeech() { statusText = "I'm listening" }
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() {
                        isListening = false
                        recognitionStarting = false
                        abandonRecognitionAudioFocus()
                        statusText = "Sending transcript to $selectedProvider…"
                    }
                    override fun onError(error: Int) {
                        isListening = false
                        recognitionStarting = false
                        abandonRecognitionAudioFocus()
                        if (activeSession) {
                            val retryDelay = when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH -> 1400L
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 1800L
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> 2400L
                                else -> 2000L
                            }
                            scheduleFollowUpListen(retryDelay)
                        } else if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            statusText = "Speech recognition interrupted. Tap the microphone to try again."
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        isListening = false
                        recognitionStarting = false
                        abandonRecognitionAudioFocus()
                        val result = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                        if (!result.isNullOrBlank()) {
                            val normalized = aiBrain.normalizeTranscript(result)
                            heardText = normalized
                            pendingVoiceTranscript = normalized
                            markSessionActivity()
                            if (reviewBeforeSend) showVoiceTranscriptDialog = true
                            else {
                                pendingVoiceTranscript = ""
                                processTranscript(normalized)
                            }
                        } else if (activeSession) {
                            scheduleFollowUpListen(400L)
                        } else {
                            statusText = "I couldn't understand. Please try again."
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty()
                        if (partial.isNotBlank()) {
                            heardText = partial
                            statusText = "Listening…"
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
            }
        } else {
            statusText = "Speech recognition is not available on this device."
        }

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF07111F)) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0xFF102A43), Color(0xFF07111F), Color(0xFF02060C))
                                )
                            )
                            .verticalScroll(rememberScrollState())
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (showApiKeyPrompt) {
                            AlertDialog(
                                onDismissRequest = { showApiKeyPrompt = false },
                                title = { Text("$apiKeyPromptProvider API key required") },
                                text = { Text("Sagar-AI cannot contact $apiKeyPromptProvider yet. Save your API key in Settings; it will be encrypted locally and verified before use.") },
                                confirmButton = {
                                    Button(onClick = {
                                        selectedProvider = apiKeyPromptProvider
                                        secureKeyStore.saveProvider(apiKeyPromptProvider)
                                        apiKeyInput = ""
                                        showSettings = true
                                        showApiKeyPrompt = false
                                        settingsMessage = "Add your $apiKeyPromptProvider API key, then tap SAVE ENCRYPTED API KEY."
                                    }) { Text("OPEN SETTINGS") }
                                },
                                dismissButton = { TextButton(onClick = { showApiKeyPrompt = false }) { Text("NOT NOW") } }
                            )
                        }
                        if (showVoiceTranscriptDialog) {
                            AlertDialog(
                                onDismissRequest = {
                                    showVoiceTranscriptDialog = false
                                    pendingVoiceTranscript = ""
                                    if (activeSession) scheduleFollowUpListen(500L)
                                },
                                title = { Text("Review voice transcript") },
                                text = {
                                    Column {
                                        Text("Check names or words that speech recognition may have misheard. Nothing runs until you tap Send.",
                                            color = Color(0xFF9DB7CC), fontSize = 12.sp)
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedTextField(
                                            value = pendingVoiceTranscript,
                                            onValueChange = { pendingVoiceTranscript = it },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text("Edit transcript") },
                                            minLines = 2
                                        )
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = {
                                        val finalText = aiBrain.normalizeTranscript(pendingVoiceTranscript)
                                        showVoiceTranscriptDialog = false
                                        pendingVoiceTranscript = ""
                                        if (finalText.isNotBlank()) processTranscript(finalText)
                                        else if (activeSession) scheduleFollowUpListen(400L)
                                    }, enabled = pendingVoiceTranscript.isNotBlank()) { Text("SEND") }
                                },
                                dismissButton = {
                                    TextButton(onClick = {
                                        showVoiceTranscriptDialog = false
                                        pendingVoiceTranscript = ""
                                        if (activeSession) scheduleFollowUpListen(500L)
                                    }) { Text("CANCEL") }
                                }
                            )
                        }
                        if (showAccessibilityDialog) {
                            AlertDialog(
                                onDismissRequest = { showAccessibilityDialog = false },
                                title = { Text("Enable Sagar-AI Accessibility") },
                                text = { Text("$accessibilityPromptReason\n\nSettings mein Installed apps / Downloaded apps ke andar Sagar-AI ko ON karein, phir yahan wapas aayein. Android permission ko app khud enable nahi kar sakta.") },
                                confirmButton = {
                                    TextButton(onClick = {
                                        showAccessibilityDialog = false
                                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }) { Text("OPEN SETTINGS") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showAccessibilityDialog = false }) { Text("NOT NOW") }
                                }
                            )
                        }
                        Spacer(Modifier.height(24.dp))
                        Text(
                            "SAGAR-AI",
                            color = Color(0xFF54D6FF),
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 5.sp
                        )
                        Text(
                            "PERSONAL AI ASSISTANT",
                            color = Color(0xFF9DB7CC),
                            fontSize = 11.sp,
                            letterSpacing = 3.sp
                        )
                        Spacer(Modifier.height(22.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { showSettings = !showSettings }) {
                                Text(if (showSettings) "CLOSE SETTINGS" else "⚙ SETTINGS", color = Color(0xFF54D6FF))
                            }
                        }


                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("ALWAYS LISTEN ($wakeWord)", color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("Keep the wake-word listener active with a persistent notification.", color = Color(0xFF9DB7CC), fontSize = 11.sp)
                                }
                                Switch(
                                    checked = alwaysListen,
                                    onCheckedChange = { enabled ->
                                        alwaysListen = enabled
                                        localState.edit().putBoolean("always_listen", enabled).apply()
                                        if (enabled) {
                                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                                pendingWakeEnable = true
                                                audioPermission.launch(Manifest.permission.RECORD_AUDIO)
                                            } else requestNotificationPermissionAndStartWake()
                                        } else {
                                            stopService(Intent(this@MainActivity, JarvisWakeService::class.java))
                                            statusText = "Wake-word listening disabled."
                                        }
                                    }
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("ALWAYS-ON / PERMISSIONS SETUP", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Text("Complete the Android permissions. OEM Autostart/background controls vary by device.", color = Color(0xFF9DB7CC), fontSize = 11.sp)
                                Spacer(Modifier.height(8.dp))
                                Text("RECORD_AUDIO · " + if (permissionRefresh >= 0 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "Granted" else "Required", color = Color.White, fontSize = 12.sp)
                                Text("READ_CONTACTS · " + if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) "Granted" else "Needed for contact calls", color = Color.White, fontSize = 12.sp)
                                Text("CALL_PHONE · " + if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) "Granted" else "Needed for confirmed calls", color = Color.White, fontSize = 12.sp)
                                Text("SYSTEM_ALERT_WINDOW · " + if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this@MainActivity)) "Granted" else "Optional wake banner", color = Color.White, fontSize = 12.sp)
                                Text("Battery optimization · " + if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "Exempt" else "Not exempt (optional)", color = Color.White, fontSize = 12.sp)
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(onClick = {
                                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE), 880)
                                }, modifier = Modifier.fillMaxWidth()) { Text("REQUEST RUNTIME PERMISSIONS") }
                                OutlinedButton(onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                                    } else statusText = "Overlay permission is already enabled."
                                }, modifier = Modifier.fillMaxWidth()) { Text("OPEN OVERLAY PERMISSION") }
                                OutlinedButton(onClick = { openBatteryOptimizationSetup() }, modifier = Modifier.fillMaxWidth()) { Text("BATTERY OPTIMIZATION SETTINGS") }
                                OutlinedButton(onClick = {
                                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                                }, modifier = Modifier.fillMaxWidth()) { Text("APP INFO · AUTOSTART / BACKGROUND") }
                                Text("Honest wake status: Android SpeechRecognizer is not a dedicated zero-gap hardware DSP hotword engine like Hey Google. Sagar-AI uses a foreground service and short recognition windows with cooldowns; OEM battery/autostart restrictions can still pause it.", color = Color(0xFFFFC66D), fontSize = 10.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("BUSY MODE", color = Color.White, fontWeight = FontWeight.Bold)
                                        Text(
                                            if (busyMode) "Notifications and proactive prompts should stay quiet."
                                            else "Normal assistant mode",
                                            color = Color(0xFF9DB7CC),
                                            fontSize = 11.sp
                                        )
                                    }
                                    Switch(
                                        checked = busyMode,
                                        onCheckedChange = { enabled ->
                                            busyMode = enabled
                                            localState.edit().putBoolean("busy_mode", enabled).apply()
                                            statusText = if (enabled) "Busy Mode enabled" else "Busy Mode disabled"
                                        }
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("LAST MISSED CALL SUMMARY", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(6.dp))
                                Text(missedSummary, color = Color.White, fontSize = 13.sp)
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = missedSummaryInput,
                                    onValueChange = { missedSummaryInput = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Add a local note (optional)") },
                                    placeholder = { Text("Caller / time / follow-up note") },
                                    minLines = 2
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { requestMissedCallAccess() }) {
                                        Text("READ LAST MISSED CALL")
                                    }
                                    Button(
                                        onClick = { summarizeMissedCall() },
                                        enabled = missedCallDetails.isNotBlank() && !isSummarizingCall
                                    ) {
                                        Text(if (isSummarizingCall) "BRIEFING…" else "AI HINGLISH BRIEF")
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        val note = missedSummaryInput.trim()
                                        if (note.isNotEmpty()) {
                                            missedSummary = note
                                            localState.edit().putString("last_missed_summary", note).apply()
                                            missedSummaryInput = ""
                                        }
                                    },
                                    enabled = missedSummaryInput.isNotBlank()
                                ) { Text("SAVE SUMMARY NOTE", color = Color(0xFF54D6FF)) }
                                Text(
                                    "Call-log access is optional and permission-gated. Only the latest missed caller number/time is read; no call audio is accessed.",
                                    color = Color(0xFF9DB7CC),
                                    fontSize = 10.sp
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("APP WORKFLOWS", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(8.dp))
                                Text("Zomato search helper", color = Color.White, fontWeight = FontWeight.SemiBold)
                                OutlinedTextField(
                                    value = zomatoQuery,
                                    onValueChange = { zomatoQuery = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Restaurant / dish search") },
                                    singleLine = true
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { openWorkflowApp("com.application.zomato", "Zomato") }) {
                                        Text("OPEN ZOMATO")
                                    }
                                    Button(
                                        onClick = {
                                            if (!isAccessibilityServiceEnabled()) {
                                                accessibilityEnabled = false
                                                accessibilityPromptReason = "Filling the Zomato search field needs Sagar-AI Accessibility Service."
                                                showAccessibilityDialog = true
                                                workflowMessage = "Enable Sagar-AI Accessibility to fill this search."
                                            } else if (SagarAccessibilityService.fillSearchInActiveApp("com.application.zomato", zomatoQuery.trim())) {
                                                "Search text filled. Review it and tap Search yourself."
                                            } else {
                                                "Search field not found. Open Zomato, go to its search screen, then try again."
                                            }
                                        },
                                        enabled = zomatoQuery.isNotBlank()
                                    ) { Text("FILL SEARCH") }
                                }
                                Spacer(Modifier.height(12.dp))
                                Text("Instagram / Facebook caption", color = Color.White, fontWeight = FontWeight.SemiBold)
                                OutlinedTextField(
                                    value = socialCaption,
                                    onValueChange = { socialCaption = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Caption draft") },
                                    minLines = 2
                                )
                                Button(
                                    onClick = { generateSocialCaption() },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !isGeneratingCaption
                                ) { Text(if (isGeneratingCaption) "GENERATING…" else "GENERATE AI CAPTION") }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { openWorkflowApp("com.instagram.android", "Instagram") }) {
                                        Text("OPEN INSTAGRAM")
                                    }
                                    OutlinedButton(onClick = { openWorkflowApp("com.facebook.katana", "Facebook") }) {
                                        Text("OPEN FACEBOOK")
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { fillSocialCaption("com.instagram.android", "Instagram") },
                                        enabled = socialCaption.isNotBlank()
                                    ) { Text("FILL INSTAGRAM") }
                                    Button(
                                        onClick = { fillSocialCaption("com.facebook.katana", "Facebook") },
                                        enabled = socialCaption.isNotBlank()
                                    ) { Text("FILL FACEBOOK") }
                                }
                                Text(
                                    "Open the app and navigate to its composer first. Sagar-AI only fills the caption; review and tap Post/Share yourself.",
                                    color = Color(0xFF9DB7CC),
                                    fontSize = 10.sp
                                )
                                if (workflowMessage.isNotBlank()) {
                                    Text(workflowMessage, color = Color(0xFF8FE6C2), fontSize = 11.sp)
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("CONVERSATIONAL CHAT", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Text("Ask anything naturally. Chat replies never execute phone actions.", color = Color(0xFF9DB7CC), fontSize = 11.sp)
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { startActivity(Intent(this@MainActivity, BuilderActivity::class.java)) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("✦  AI WEBSITE & APP BUILDER · LIVE PREVIEW") }
                                Spacer(Modifier.height(8.dp))
                                chatHistory.takeLast(6).forEach { (question, answer) ->
                                    Text("You: $question", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Spacer(Modifier.height(3.dp))
                                    Text("Sagar-AI: $answer", color = Color(0xFFB9E8FF), fontSize = 13.sp)
                                    Spacer(Modifier.height(10.dp))
                                }
                                OutlinedTextField(
                                    value = chatQuestion,
                                    onValueChange = { chatQuestion = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Ask a question") },
                                    placeholder = { Text("Explain something, brainstorm, or just chat…") },
                                    minLines = 2
                                )
                                Button(
                                    onClick = { sendChatMessage() },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = chatQuestion.isNotBlank() && !isChatBusy
                                ) { Text(if (isChatBusy) "THINKING…" else "SEND CHAT MESSAGE") }
                                if (chatStatus.isNotBlank()) Text(chatStatus, color = Color(0xFF9DB7CC), fontSize = 11.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("PHOTO EDITING · GEMINI", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Text("Choose a photo and describe the edit. Image output depends on your Gemini key and model access.", color = Color(0xFF9DB7CC), fontSize = 11.sp)
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { photoPicker.launch("image/*") },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(if (selectedPhotoBitmap == null) "CHOOSE PHOTO FROM GALLERY" else "CHANGE PHOTO") }
                                selectedPhotoBitmap?.let { bitmap ->
                                    Spacer(Modifier.height(8.dp))
                                    Text("Selected photo", color = Color.White, fontWeight = FontWeight.SemiBold)
                                    Image(bitmap = bitmap, contentDescription = "Selected photo",
                                        modifier = Modifier.fillMaxWidth().height(190.dp), contentScale = ContentScale.Fit)
                                }
                                OutlinedTextField(
                                    value = photoEditPrompt,
                                    onValueChange = { photoEditPrompt = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Editing prompt") },
                                    placeholder = { Text("e.g. Make this a cinematic golden-hour portrait…") },
                                    minLines = 2
                                )
                                OutlinedButton(
                                    onClick = { photoEditPrompt = heardText },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = heardText.isNotBlank()
                                ) { Text("USE LAST VOICE TRANSCRIPT AS PROMPT") }
                                Button(
                                    onClick = { editSelectedPhoto() },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = selectedPhotoUri != null && photoEditPrompt.isNotBlank() && !isEditingPhoto
                                ) { Text(if (isEditingPhoto) "EDITING PHOTO…" else "EDIT PHOTO WITH GEMINI") }
                                editedPhotoBitmap?.let { bitmap ->
                                    Spacer(Modifier.height(8.dp))
                                    Text("Edited result", color = Color(0xFF8FE6C2), fontWeight = FontWeight.SemiBold)
                                    Image(bitmap = bitmap, contentDescription = "Gemini edited photo preview",
                                        modifier = Modifier.fillMaxWidth().height(220.dp), contentScale = ContentScale.Fit)
                                }
                                if (photoEditMessage.isNotBlank()) Text(photoEditMessage, color = Color(0xFF9DB7CC), fontSize = 11.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("ACCESSIBILITY SERVICE", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    if (accessibilityEnabled) "Sagar-AI service is enabled"
                                    else "Service is not enabled",
                                    color = if (accessibilityEnabled) Color(0xFF8FE6C2) else Color.White,
                                    fontSize = 13.sp
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("OPEN ACCESSIBILITY SETTINGS") }
                                Text(
                                    "Enable Sagar-AI manually. Screen reading and helper actions stay opt-in.",
                                    color = Color(0xFF9DB7CC),
                                    fontSize = 10.sp
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))

                        if (showSettings) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                color = Color(0xFF102235)
                            ) {
                                Column(Modifier.padding(18.dp)) {
                                    Text("AI PROVIDER", color = Color.White, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (selectedProvider == "OpenAI") {
                                            Button(onClick = { }) { Text("OpenAI ✓") }
                                        } else {
                                            OutlinedButton(onClick = {
                                                selectedProvider = "OpenAI"
                                                secureKeyStore.saveProvider(selectedProvider)
                                            }) { Text("OpenAI") }
                                        }
                                        if (selectedProvider == "Gemini") {
                                            Button(onClick = { }) { Text("Gemini ✓") }
                                        } else {
                                            OutlinedButton(onClick = {
                                                selectedProvider = "Gemini"
                                                secureKeyStore.saveProvider(selectedProvider)
                                            }) { Text("Gemini") }
                                        }
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Text("MODEL · $selectedProvider", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                    OutlinedTextField(
                                        value = if (selectedProvider == "Gemini") geminiModel else openAiModel,
                                        onValueChange = { value ->
                                            if (selectedProvider == "Gemini") {
                                                geminiModel = value.trim()
                                                localState.edit().putString("gemini_model", geminiModel).apply()
                                            } else {
                                                openAiModel = value.trim()
                                                localState.edit().putString("openai_model", openAiModel).apply()
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("Model ID") },
                                        supportingText = { Text("OpenAI: gpt-4.1-mini · Gemini: gemini-3.8-flash. Unsupported models fall back when possible.") }
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Text("API KEY", color = Color.White, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(6.dp))
                                    OutlinedTextField(
                                        value = apiKeyInput,
                                        onValueChange = { apiKeyInput = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        label = { Text("$selectedProvider API key") }
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = {
                                            try {
                                                secureKeyStore.saveApiKey(selectedProvider, apiKeyInput.trim())
                                                check(secureKeyStore.readApiKey(selectedProvider) == apiKeyInput.trim()) {
                                                    "Saved key could not be read back securely."
                                                }
                                                apiKeyInput = ""
                                                showApiKeyPrompt = false
                                                settingsMessage = "API key encrypted, saved and verified on this device."
                                            } catch (error: Exception) {
                                                settingsMessage = error.localizedMessage ?: "Could not save API key."
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = apiKeyInput.isNotBlank()
                                    ) { Text("SAVE ENCRYPTED API KEY") }
                                    TextButton(
                                        onClick = {
                                            secureKeyStore.clearApiKey(selectedProvider)
                                            apiKeyInput = ""
                                            settingsMessage = "Saved API key cleared from this device."
                                        }
                                    ) { Text("Remove saved API key", color = Color(0xFFFF9C9C)) }
                                    Text(
                                        if (secureKeyStore.hasApiKey(selectedProvider)) "✓ $selectedProvider API key is saved securely"
                                        else "No $selectedProvider API key saved on this device",
                                        color = if (secureKeyStore.hasApiKey(selectedProvider)) Color(0xFF8FE6C2) else Color(0xFFFFC66D),
                                        fontSize = 11.sp
                                    )
                                    if (settingsMessage.isNotBlank()) {
                                        Text(settingsMessage, color = Color(0xFF8FE6C2), fontSize = 12.sp)
                                    }
                                    Text(
                                        "The key is encrypted with Android Keystore and is never written into the project or GitHub.",
                                        color = Color(0xFF9DB7CC),
                                        fontSize = 11.sp
                                    )
                                    Spacer(Modifier.height(18.dp))
                                    Text("WAKE WORD", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                    Text("Current wake word: $wakeWord", color = Color.White, fontSize = 13.sp)
                                    TextButton(onClick = {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                                            settingsMessage = "Allow display over other apps, then return here. Without it, wake uses notification fallback."
                                        } else settingsMessage = "Wake popup permission is enabled."
                                    }) { Text("ENABLE TOP WAKE POP-UP", color = Color(0xFF54D6FF)) }
                                    OutlinedTextField(value = wakeWord, onValueChange = { wakeWord = it.lowercase(Locale.ROOT).take(24) }, modifier = Modifier.fillMaxWidth(), label = { Text("Custom wake word") }, singleLine = true)
                                    OutlinedButton(onClick = { saveWakeWord(wakeWord) }, modifier = Modifier.fillMaxWidth()) { Text("SAVE WAKE WORD") }
                                    Spacer(Modifier.height(12.dp))
                                    Text("VOICE INPUT", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(Modifier.weight(1f)) {
                                            Text(if (reviewBeforeSend) "Review before Send" else "Auto-send final transcript",
                                                color = Color.White, fontWeight = FontWeight.Medium)
                                            Text(if (reviewBeforeSend) "Edit the recognized words before any command runs."
                                                else "Final transcript is sent automatically; calls still require explicit confirmation.",
                                                color = Color(0xFF9DB7CC), fontSize = 10.sp)
                                        }
                                        Switch(checked = reviewBeforeSend, onCheckedChange = {
                                            reviewBeforeSend = it
                                            localState.edit().putBoolean("review_before_send", it).apply()
                                        })
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Hands-free barge-in", color = Color.White, fontWeight = FontWeight.Medium)
                                            Text("Detect your voice while Sagar-AI speaks. Off by default to avoid speaker echo.",
                                                color = Color(0xFF9DB7CC), fontSize = 10.sp)
                                        }
                                        Switch(checked = handsFreeBargeIn, onCheckedChange = {
                                            handsFreeBargeIn = it
                                            localState.edit().putBoolean("hands_free_barge_in", it).apply()
                                            if (!it) stopHandsFreeBargeInMonitor()
                                            else if (isTtsSpeaking) startHandsFreeBargeInMonitor()
                                        })
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Cloud neural voice", color = Color.White, fontWeight = FontWeight.Medium)
                                            Text("OpenAI neural Hindi/Indian-English voice; Android TTS is the offline/API fallback.",
                                                color = Color(0xFF9DB7CC), fontSize = 10.sp)
                                        }
                                        Switch(checked = cloudNeuralTts, onCheckedChange = {
                                            cloudNeuralTts = it
                                            localState.edit().putBoolean("cloud_neural_tts", it).apply()
                                        })
                                    }
                                    Text("VOICE OUTPUT", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                    Text("Voice Speed: ${String.format(Locale.US, "%.2f", voiceSpeed)}×", color = Color.White, fontSize = 13.sp)
                                    Text("Voice Pitch: ${String.format(Locale.US, "%.2f", voicePitch)}×", color = Color.White, fontSize = 13.sp)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(if (voiceGender == "female") "Female voice · Ladki ki awaaz" else "Male voice · Ladke ki awaaz", color = Color.White, fontWeight = FontWeight.Medium)
                                            Text("Uses the closest matching installed neural/device voice when the TTS engine exposes gender metadata.", color = Color(0xFF9DB7CC), fontSize = 10.sp)
                                        }
                                        Switch(
                                            checked = voiceGender == "male",
                                            onCheckedChange = { male ->
                                                voiceGender = if (male) "male" else "female"
                                                localState.edit().putString("tts_voice_gender", voiceGender).apply()
                                                applyTtsPreferences()
                                            }
                                        )
                                    }
                                    Slider(
                                        value = voicePitch,
                                        onValueChange = { value ->
                                            voicePitch = value
                                            localState.edit().putFloat("tts_voice_pitch", value).apply()
                                            applyTtsPreferences()
                                        },
                                        valueRange = 0.90f..1.10f,
                                        steps = 7
                                    )
                                    Slider(
                                        value = voiceSpeed,
                                        onValueChange = { value ->
                                            voiceSpeed = value
                                            localState.edit().putFloat("tts_voice_speed", value).apply()
                                            applyTtsPreferences()
                                        },
                                        valueRange = 0.85f..1.05f,
                                        steps = 6
                                    )
                                    Text(
                                        if (!cloudNeuralTts) "Cloud neural voice disabled · using Android TTS."
                                        else if (secureKeyStore.hasApiKey("OpenAI")) "Cloud neural voice ready · OpenAI key saved; Android fallback enabled."
                                        else "Cloud neural voice selected · save an OpenAI key to activate it; Android TTS remains available.",
                                        color = Color(0xFF9DB7CC), fontSize = 10.sp
                                    )
                                    Text(voiceQualityNote, color = Color(0xFFFFC66D), fontSize = 11.sp)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Hindi / Hinglish voice", color = Color.White, fontWeight = FontWeight.Medium)
                                            Text("Turn off to prefer English (India).", color = Color(0xFF9DB7CC), fontSize = 10.sp)
                                        }
                                        Switch(
                                            checked = ttsHindi,
                                            onCheckedChange = { enabled ->
                                                ttsHindi = enabled
                                                localState.edit().putBoolean("tts_hindi_locale", enabled).apply()
                                                applyTtsPreferences()
                                            }
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = Color(0xFF102235)
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(statusText, color = Color(0xFF54D6FF), fontSize = 14.sp)
                                Spacer(Modifier.height(12.dp))
                                Text(heardText, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        if (activeSession) Text("Conversation active · pauses after 2 min idle", color = Color(0xFF69E6A6), fontSize = 12.sp)
                        if (storyText.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text("STORY", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                            Text(storyText, color = Color.White, fontSize = 14.sp)
                            Text(storyStatus, color = Color(0xFF9DB7CC), fontSize = 11.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { speakStory(storyText) }) { Text("RETRY STORY VOICE") }
                                TextButton(onClick = { stopStoryPlayback() }) { Text("STOP STORY") }
                            }
                        }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Button(
                            onClick = { requestOrStartListening() },
                            enabled = !isListening || isTtsSpeaking || textToSpeech?.isSpeaking == true,
                            modifier = Modifier.fillMaxWidth().height(60.dp)
                        ) {
                            Text(
                                when {
                                    isListening -> "LISTENING…"
                                    isTtsSpeaking || textToSpeech?.isSpeaking == true -> "INTERRUPT & SPEAK"
                                    else -> "🎙  TALK TO SAGAR-AI"
                                },
                                fontSize = 16.sp
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { speak("Hello. I am Sagar AI. How can I help you?") },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Test voice response") }

                        Spacer(Modifier.height(22.dp))
                        Text("LATEST AI JSON / ACTION LOG", color = Color(0xFF54D6FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF020A12)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(jsonLog, color = Color(0xFF9FE7C2), fontSize = 12.sp)
                                if (showQuotaActions) {
                                    Spacer(Modifier.height(10.dp))
                                    Button(onClick = { showSettings = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text("OPEN SETTINGS / SWITCH PROVIDER")
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                    }
                }
            }
        }
        if (alwaysListen &&
            intent?.getBooleanExtra(JarvisWakeService.EXTRA_WAKE_WORD, false) != true &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermissionAndStartWake()
        }
        handleWakeIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    private fun handleWakeIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(JarvisWakeService.EXTRA_WAKE_WORD, false) == true) {
            intent.removeExtra(JarvisWakeService.EXTRA_WAKE_WORD)
            beginActiveSession()
            statusText = "Active — 2m timeout"
            val captured = intent.getStringExtra(JarvisWakeService.EXTRA_WAKE_TRANSCRIPT).orEmpty()
            intent.removeExtra(JarvisWakeService.EXTRA_WAKE_TRANSCRIPT)
            if (captured.isNotBlank()) {
                heardText = captured
                Handler(Looper.getMainLooper()).postDelayed({ processTranscript(captured) }, 350L)
            } else Handler(Looper.getMainLooper()).postDelayed({ speak("Haan Sagar, main kya madad karun?"); scheduleFollowUpListen(700L) }, 350L)
        }
    }

    private fun openBatteryOptimizationSetup() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            statusText = "Battery optimization exemption is not needed on this Android version."
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun requestNotificationPermissionAndStartWake() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else startJarvisWakeService()
    }

    private fun startJarvisWakeService() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, JarvisWakeService::class.java).setAction(JarvisWakeService.ACTION_RESUME))
            statusText = "Wake-word listener is active ($wakeWord)."
        } catch (error: Exception) {
            alwaysListen = false
            localState.edit().putBoolean("always_listen", false).apply()
            statusText = "Could not start wake-word listener: " + (error.localizedMessage ?: "Permission or system restriction")
        }
    }

    private fun beginActiveSession() {
        activeSession = true
        markSessionActivity()
        try { startService(Intent(this, JarvisWakeService::class.java).setAction(JarvisWakeService.ACTION_ACTIVE_SESSION)) } catch (_: Exception) { }
    }
    private fun markSessionActivity() {
        if (!activeSession) return
        lastSessionActivity = System.currentTimeMillis()
        sessionHandler.removeCallbacks(sessionTimeout)
        sessionHandler.postDelayed(sessionTimeout, 120000L)
        statusText = "Conversation active · ready when you are"
    }
    private fun scheduleFollowUpListen(delay: Long) {
        if (!activeSession || isFinishing) return
        sessionHandler.removeCallbacks(followUpRunnable)
        sessionHandler.postDelayed(followUpRunnable, delay)
    }
    private fun sleepActiveSession() {
        activeSession = false
        isListening = false
        recognitionStarting = false
        isTtsSpeaking = false
        abandonRecognitionAudioFocus()
        sessionHandler.removeCallbacks(sessionTimeout)
        sessionHandler.removeCallbacks(followUpRunnable)
        sessionHandler.removeCallbacks(storyStopListenRunnable)
        try { speechRecognizer?.cancel() } catch (_: Exception) { }
        try { startService(Intent(this, JarvisWakeService::class.java).setAction(JarvisWakeService.ACTION_SLEEP_SESSION)) } catch (_: Exception) { }
        statusText = "Sleeping — say $wakeWord"
    }
    private fun isStoryRequest(text: String): Boolean = Regex("(?i)\\b(story|kahani)\\b|कहानी|किस्सा").containsMatchIn(text)

    private fun generateAndTellStory(request: String) {
        if (storyBusy) return
        val friendName = Regex("(?i)([\\p{L}][\\p{L}\\s\\-]{0,30})\\s+ke\\s+naam\\s+se\\s+kahani|([\\p{L}][\\p{L}\\s\\-]{0,30})\\s+के\\s+नाम\\s+से\\s+कहानी").find(request)?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).trim() }.orEmpty()
        val recentThemes = localState.getStringSet("recent_story_themes", mutableSetOf<String>()).orEmpty().toList().takeLast(8)

        storyBusy = true
        storyText = ""
        storyStatus = "Kahani likh raha hoon…"
        lifecycleScope.launch {
            try {
                val key = secureKeyStore.readApiKey(selectedProvider)
                val provider = if (selectedProvider == "Gemini") AiProvider.GEMINI else AiProvider.OPENAI
                val avoid = recentThemes.joinToString(", ").ifBlank { "none yet" }
                val storyPrompt = "Write a fresh, original Hindi/Hinglish short story (120-180 words), with a clear ending. Avoid repeating these recent themes: $avoid. " + (if (friendName.isNotBlank()) "Make $friendName an important named character and dedicate the story to them. " else "") + "Request: $request. Return only story text."
                val generated = if (!key.isNullOrBlank()) aiBrain.askConversation(provider, key, emptyList(), storyPrompt) else localShortStory(friendName, recentThemes)
                storyText = generated.trim().ifBlank { localShortStory(friendName, recentThemes) }
                localState.edit().putStringSet("recent_story_themes", (recentThemes + storyText.take(90)).takeLast(8).toSet()).apply()
                storyStatus = "Story ready · sentence-by-sentence voice playback"
                speakStory(storyText)
            } catch (_: Exception) {
                storyText = localShortStory(friendName, recentThemes)
                localState.edit().putStringSet("recent_story_themes", (recentThemes + storyText.take(90)).takeLast(8).toSet()).apply()
                storyStatus = "AI unavailable · local story fallback · retry voice below"
                speakStory(storyText)
            } finally { storyBusy = false }
        }
    }
    private fun localShortStory(friendName: String = "", avoid: List<String> = emptyList()): String {
        val hero = friendName.ifBlank { "Meera" }
        val options = listOf(
            "Ek din $hero ko jungle ke kinare ek purana naksha mila. Naksha ek sookhe talab tak le gaya. $hero ne gaon walon ke saath milkar mitti saaf ki aur paani ka purana raasta khol diya. Kuch hi din mein talab bhar gaya aur gaon ke kheton mein hariyali laut aayi. Sabne $hero ko dhanyavaad diya. $hero ne kaha ki milkar kaam karne se mushkil raaste bhi aasaan ho jaate hain.",
            "Ek baar $hero ko bazaar mein ek chhota sa purse mila. Usmein paise ke saath ek purani tasveer thi. $hero ne tasveer par likhe pate ki madad se purse uske malik tak pahunchaya. Malik ek buzurg aadmi the jo dawa lene aaye the. Unki aankhon mein khushi dekhkar $hero ka din ban gaya. Us din $hero ne seekha ki imaandari ka inaam dil ka sukoon hota hai.",
            "Gaon ke school mein science mela hone wala tha. $hero ke paas mehange samaan nahi the, phir bhi usne purani bottle aur cardboard se baarish ka paani jama karne ka model banaya. Mela mein sabko uska idea pasand aaya. Teacher ne use samjhaya ki achhe ideas ke liye mehange samaan nahi, soch aur mehnat chahiye. $hero ne apna model gaon ke bagiche mein lagwa diya."
        )
        return options.firstOrNull { candidate -> avoid.none { it.take(32).equals(candidate.take(32), ignoreCase = true) } }
            ?: options[avoid.size % options.size]
    }
    private fun speakStory(story: String) {
        if (textToSpeech == null) {
            storyStatus = "TTS not ready · story text remains visible."
            return
        }
        storyStatus = "Playing story · voice playback queued. You can stop it with the on-screen STOP STORY button."
        markSessionActivity()
        speak(story)
    }

    private fun scheduleStoryStopListening() {
        if (!activeSession || storyText.isBlank()) return
        sessionHandler.removeCallbacks(storyStopListenRunnable)
        sessionHandler.postDelayed(storyStopListenRunnable, 1400L)
    }

    private fun stopStoryPlayback() {
        sessionHandler.removeCallbacks(storyStopListenRunnable)
        speechSequence += 1L
        stopHandsFreeBargeInMonitor()
        stopCloudTtsPlayer()
        finalSpeechUtteranceId = ""
        textToSpeech?.stop()
        isTtsSpeaking = false
        abandonRecognitionAudioFocus()
        storyBusy = false
        storyText = ""
        storyStatus = "Story stopped."
        statusText = "Story playback stopped."
        if (activeSession) scheduleFollowUpListen(500L)
    }

    private fun isStoryStopRequest(text: String) = Regex("(?i)\\b(ruko|ruk jao|mat sunao|stop story|band karo|bas)\\b|रुको|रुक जाओ|मत सुनाओ|बंद करो").containsMatchIn(text)

    private fun isWakeWordSuggestionRequest(text: String) = Regex("(?i)(kis naam se bulaun|kya bulaun|what should i call you|suggest.*wake word)").containsMatchIn(text)

    private fun suggestAndSaveWakeWord() {
        saveWakeWord("mitra")
        speak("Tum mujhe Mitra bula sakte ho. Maine wake word Mitra save kar diya hai.")
    }

    private fun handleWakeWordRename(text: String): Boolean {
        val match = Regex("(?i)(?:ab main tumhe|main tumhe|tumhara naam|tumhe)\\s+([\\p{L}][\\p{L}0-9_-]{1,23})(?:\\s+(?:bulaunga|bulaungi|bulaunga|hai|kahunga|kahungi))?").find(text) ?: return false
        val candidate = match.groupValues[1].trim().lowercase(Locale.ROOT)
        if (candidate in setOf("kis", "kya", "kaise", "please", "hello", "hey")) return false
        saveWakeWord(candidate)
        speak("Theek hai Sagar, ab mera naam $candidate hai. Purana wake word band ho gaya.")
        return true
    }

    private fun saveWakeWord(value: String) {
        val clean = value.trim().lowercase(Locale.ROOT).replace(Regex("[^\\p{L}0-9_-]"), "").take(24)
        if (clean.length < 2) { statusText = "Wake word kam se kam 2 characters ka hona chahiye."; return }
        wakeWord = clean
        localState.edit().putString(JarvisWakeService.KEY_WAKE_WORD, clean).apply()
        if (alwaysListen && !activeSession && localState.getBoolean("always_listen", false)) {
            try { startService(Intent(this, JarvisWakeService::class.java).setAction(JarvisWakeService.ACTION_REFRESH_WAKE_WORD)) } catch (_: Exception) { }
        }
        statusText = "Wake word saved: $clean"
    }

    private fun resumeJarvisWakeServiceAfterCommand() {
        if (alwaysListen && localState.getBoolean("always_listen", false) &&
            !localState.getBoolean("jarvis_listener_paused", false)) {
            Handler(Looper.getMainLooper()).postDelayed({
                try { startService(Intent(this, JarvisWakeService::class.java).setAction(JarvisWakeService.ACTION_RESUME)) }
                catch (_: Exception) { }
            }, 3200L)
        }
    }

    private fun isNegatedCallMention(text: String): Boolean =
        Regex("(?i)\\b(?:mat|nahi|nahin|don't|dont|do not|never)\\b.{0,55}\\b(?:call|phone|dial|lagao|lagana)\\b|\\b(?:call|phone|dial|lagao|lagana)\\b.{0,45}\\b(?:mat|nahi|nahin|don't|dont|do not|never)\\b")
            .containsMatchIn(text)

    private fun isExplicitPositiveCallRequest(text: String): Boolean =
        !isNegatedCallMention(text) && Regex(
            "(?i)^\\s*(?:please\\s+)?(?:call|phone|dial)\\s+(?:\\+?\\d|(?!(?:is|was|means|about|when|what|why|how|not|nahi|nahin|mat|me|you|it|this|that|someone|anyone|later|back|to)\\b)[\\p{L}][\\p{L}\\x27-]+)|" +
                "\\b[\\p{L}][\\p{L}\\s'-]{0,35}\\s+ko\\s+(?:call|phone)\\s+(?:karo|kar do|lagao)\\b|" +
                "\\b(?:call|phone|dial)\\s+(?:karo|kar do|lagao)\\s+[\\p{L}\\d]"
        ).containsMatchIn(text)

    private fun processTranscript(transcript: String) {
        markSessionActivity()
        if (handlePendingCallConfirmation(transcript)) return
        val wasCallClarification = pendingCallClarification
        // A fresh utterance must never inherit a previous contact/number or stale pending-call state.
        pendingCallCommand = null
        pendingCallNumber = ""
        pendingCallName = ""
        pendingCallClarification = false
        if (handleWakeWordRename(transcript)) return
        if (isWakeWordSuggestionRequest(transcript)) { suggestAndSaveWakeWord(); return }
        if (isStoryStopRequest(transcript)) { stopStoryPlayback(); return }
        if (isBuilderRequest(transcript)) { openBuilderForPrompt(transcript); return }
        if (storyText.isNotBlank()) { statusText = "Story is playing. Say Ruko to stop."; scheduleStoryStopListening(); return }
        if (Regex("(?i)\\b(stop|sleep|band karo|so jao)\\b|बंद करो|सो जाओ").containsMatchIn(transcript)) { sleepActiveSession(); speak("Theek hai, main sleeping mode mein ja raha hoon."); return }
        if (isStoryRequest(transcript)) { generateAndTellStory(transcript); return }
        val startsAnotherIntent = Regex("(?i)^\\s*(?:open|launch|start|play|search|close|exit|scroll|turn|set|what|who|when|how|weather|news|time|volume|brightness|wifi|hotspot|settings|tell|story)\\b|\\b(?:play|video|youtube|song|music)\\b|\\byoutube\\b.*\\b(?:play|search|par)\\b|\\b(?:chalao|bajao|kholo|khol do)\\b|(?:खोलो|खोल दो|चलाओ|बजाओ|मौसम|समय|वीडियो|गाना)").containsMatchIn(transcript)
        if (wasCallClarification && (isNegatedCallMention(transcript) ||
                Regex("(?i)^\\s*(?:no|nope|cancel|stop|nahi|nahin|mat karo|rehne do|छोड़ो|नहीं)\\s*$").containsMatchIn(transcript))) {
            pendingCallClarification = false
            statusText = "Theek hai, call request cancel kar di. No contact lookup or call was started."
            speak(statusText)
            return
        }
        if (wasCallClarification && !startsAnotherIntent) {
            val cleanName = cleanContactName(transcript)
            val looksLikeNameOrNumber = cleanName.matches(Regex("^[\\p{L}\\p{N}][\\p{L}\\p{N} .'+()_-]{0,49}$")) &&
                cleanName.split(Regex("\\s+")).size <= 5 &&
                !Regex("(?i)\\b(?:i|you|want|don't|dont|do|not|never|please|call|phone|dial|later|back|anyone|someone|nahi|nahin|mat)\\b")
                    .containsMatchIn(cleanName)
            if (!looksLikeNameOrNumber || cleanName.isBlank()) {
                pendingCallClarification = false
                statusText = "Contact name clear nahi hua. Call cancel kar di; zarurat ho to dobara poora naam ya number boliye."
                speak(statusText)
            } else executeAndroidAction(AssistantCommand("Checking the clarified contact.", "call_number", query = cleanName))
            return
        }
        val apiKey = secureKeyStore.readApiKey(selectedProvider)?.trim()
        val provider = if (selectedProvider == "Gemini") AiProvider.GEMINI else AiProvider.OPENAI
        val requestModel = if (provider == AiProvider.GEMINI) geminiModel else openAiModel
        showQuotaActions = false
        jsonLog = JSONObject().put("status", "loading").put("message", "Soch raha hoon...")
            .put("provider", selectedProvider).put("model", requestModel)
            .put("key_present", !apiKey.isNullOrBlank()).toString(2)
        lifecycleScope.launch {
            statusText = "Soch raha hoon..."
            try {
                val alternateKey = if (provider == AiProvider.GEMINI) secureKeyStore.readApiKey("OpenAI")?.trim().orEmpty() else ""
                val proposed = try {
                    aiBrain.ask(provider, apiKey.orEmpty(), transcript, voiceConversationHistory.takeLast(20), voiceMemorySummary,
                        if (provider == AiProvider.GEMINI) geminiModel else openAiModel, fallbackOpenAiKey = alternateKey)
                } catch (providerError: Exception) {
                    val localLaunch = aiBrain.fallbackSimpleDeviceCommand(transcript)
                    if (localLaunch != null && (providerError is AiRequestException && providerError.statusCode == 429 ||
                            providerError is java.io.IOException && providerError !is AiRequestException)) {
                        jsonLog = JSONObject().put("status", "local_fallback").put("reason", "AI provider unavailable")
                            .put("action", localLaunch.action).put("query", localLaunch.query).toString(2)
                        localLaunch
                    } else throw providerError
                }
                val command = if (proposed.action == "call_number" && !isExplicitPositiveCallRequest(transcript)) {
                    AssistantCommand("Samajh gaya — aap call nahi karna chahte. Main video play karne wali baat par dhyan deta hoon.", "none")
                } else proposed
                jsonLog = command.toJson().toString(2)
                voiceConversationHistory = (voiceConversationHistory + (transcript to command.reply)).takeLast(20)
                saveConversationHistory("voice_conversation_history", voiceConversationHistory)
                voiceExchangeCount++
                localState.edit().putInt("voice_exchange_count", voiceExchangeCount).apply()
                maybeRefreshMemorySummary(true, provider, apiKey.orEmpty(), voiceConversationHistory)
                speak(command.reply)
                executeAndroidAction(command)
            } catch (error: Exception) {
                reportAiError(error, selectedProvider, requestModel, speakNotice = true)
                val detail = error.localizedMessage ?: "Request failed"
                if (isMissingApiKeyError(detail)) promptForApiKey(selectedProvider)
            } finally {
                resumeJarvisWakeServiceAfterCommand()
                if (activeSession && !isListening && textToSpeech?.isSpeaking != true) scheduleFollowUpListen(500L)
            }
        }
    }

    private fun cleanContactName(raw: String): String {
        var value = raw.trim().replace(Regex("[,;:.!?]+$"), "").trim()
        repeat(5) {
            val before = value
            value = value.replace(Regex("(?i)^\\s*(?:please\\s+)?(?:call|phone|dial)\\s+(?:karo|kar do|lagao|lagana)\\s*"), "")
                .replace(Regex("(?i)^\\s*please\\s+"), "")
                .replace(Regex("(?i)^\\s*(?:call|phone|dial)\\s+"), "")
                .replace(Regex("(?i)\\s+(?:(?:please\\s*)?(?:call\\s+karo|phone\\s+lagao|phone\\s+karo|dial\\s+karo|call|phone|dial)|ko|ka|ki|please|karo|kar\\s+do|lagao|lagana)\\s*$"), "")
                .replace(Regex("^(?:कॉल|फोन)\\s*"), "")
                .replace(Regex("\\s+(?:को|का|की|कॉल\\s+करो|फोन\\s+लगाओ|प्लीज|कृपया)$"), "").trim()
            if (before == value) return@repeat
        }
        val filler = setOf("call", "phone", "dial", "please", "ko", "ka", "ki", "karo", "kar do", "lagao", "lagana", "call karo", "phone lagao", "phone karo", "कॉल", "फोन", "को", "का", "की", "करो", "लगाओ", "कृपया", "प्लीज")
        return value.takeIf { it.isNotBlank() && it.lowercase(Locale.ROOT) !in filler }.orEmpty()
    }

    private fun executeAndroidAction(command: AssistantCommand) {
        val needsAccessibility = command.action in setOf(
            "play_youtube_video", "focus_search", "scroll_screen", "click_middle_result",
            "play_pause", "expand_quick_settings", "expand_notifications"
        )
        if (needsAccessibility && !isAccessibilityServiceEnabled()) {
            accessibilityEnabled = false
            pendingAccessibilityCommand = command
            accessibilityPromptReason = "To automate YouTube/browser/system controls, first enable Sagar-AI Accessibility Service."
            showAccessibilityDialog = true
            statusText = "One setup step needed: enable Sagar-AI Accessibility, then this action will resume."
            return
        }

        if (command.action == "call_number") {
            pendingCallCommand = command
            val possibleNumber = Regex("(?<!\\d)(?:\\+?\\d[\\d\\s().-]{5,}\\d)(?!\\d)")
                .find(command.number.ifBlank { command.query })?.value
            if (possibleNumber == null && cleanContactName(command.query).isBlank()) {
                pendingCallCommand = null
                pendingCallClarification = true
                statusText = "Kise call karna hai? Contact ka poora naam ya phone number boliye. No contact search was started."
                speak(statusText)
                return
            }
            if (possibleNumber == null &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
            ) {
                statusText = "Contacts permission needed to look up this contact."
                contactsPermission.launch(Manifest.permission.READ_CONTACTS)
            } else {
                requestCallPhonePermission(command)
            }
            return
        }
        if (command.action == "toggle_torch" &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingTorchCommand = command
            statusText = "Camera permission needed for torch."
            cameraPermission.launch(Manifest.permission.CAMERA)
            return
        }

        try {
            val result = actionDispatcher.execute(command)
            statusText = result
            jsonLog = command.toJson()
                .put("execution", result)
                .toString(2)
        } catch (error: Exception) {
            statusText = "Action failed: ${error.localizedMessage ?: "Unknown error"}"
            jsonLog = command.toJson()
                .put("execution_error", error.localizedMessage ?: "Unknown error")
                .toString(2)
        }
    }


    private fun requestCallPhonePermission(command: AssistantCommand) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            pendingCallCommand = command
            statusText = "Phone permission needed before placing this call."
            callPermission.launch(Manifest.permission.CALL_PHONE)
        } else {
            resolveCallAndConfirm(command)
        }
    }

    private fun resolveCallAndConfirm(command: AssistantCommand) {
        val spokenNumber = Regex("(?<!\\d)(?:\\+?\\d[\\d\\s().-]{5,}\\d)(?!\\d)")
            .find(command.number.ifBlank { command.query })?.value
        val contactName = cleanContactName(command.query)
        val number = spokenNumber?.filter { it.isDigit() || it == '+' }.orEmpty()
        if (number.any { it.isDigit() }) {
            askCallConfirmation(number, number)
            pendingCallCommand = null
            return
        }
        if (contactName.isBlank()) {
            pendingCallCommand = null
            statusText = "Kise call karna hai? Contact ka naam ya poora phone number boliye."
            speak(statusText)
            return
        }
        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val matches = mutableListOf<Pair<String, String>>()
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$contactName%"),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0 && numberIndex >= 0) {
                        val name = cursor.getString(nameIndex).orEmpty()
                        val phone = cursor.getString(numberIndex).orEmpty()
                        if (phone.any(Char::isDigit)) matches.add(name to phone)
                    }
                }
            }
            val unique = matches.distinctBy { it.second.filter(Char::isDigit) }
            when {
                unique.isEmpty() -> {
                    pendingCallCommand = null
                    pendingCallClarification = true
                    statusText = "Contact $contactName nahi mila. Please exact full name ya poora phone number dobara boliye. No call was placed."
                    speak(statusText)
                }
                unique.size > 1 -> {
                    pendingCallCommand = null
                    pendingCallClarification = true
                    val choices = unique.take(3).joinToString(", ") { it.first }
                    statusText = "Multiple contacts match $contactName: $choices. Please say the exact full name or number. No call was placed."
                    speak(statusText)
                }
                else -> {
                    pendingCallCommand = null
                    askCallConfirmation(unique.first().second, unique.first().first)
                }
            }
        } catch (_: SecurityException) {
            pendingCallCommand = null
            statusText = "Contacts permission is missing or was revoked. No call was placed."
            speak(statusText)
        } catch (error: Exception) {
            pendingCallCommand = null
            statusText = "Contact lookup failed: ${error.localizedMessage ?: "unknown error"}. Say the phone number instead."
            speak(statusText)
        }
    }

    private fun askCallConfirmation(number: String, displayName: String) {
        pendingCallNumber = number
        pendingCallName = displayName
        statusText = "Call ${displayName.ifBlank { number }}? Say yes to confirm or no to cancel."
        speak(statusText)
    }

    private fun handlePendingCallConfirmation(transcript: String): Boolean {
        if (pendingCallNumber.isBlank()) return false
        val answer = transcript.trim().lowercase(Locale.ROOT)
        val yes = listOf("yes", "yeah", "confirm", "haan", "हां", "हाँ", "कर दो", "call karo").any { answer == it || answer.startsWith("$it ") }
        val no = listOf("no", "cancel", "nahi", "नहीं", "ना", "मत करो").any { answer == it || answer.startsWith("$it ") }
        if (!yes && !no) {
            // Any non-confirmation utterance is a fresh command, not a reason to stay stuck in call mode.
            pendingCallNumber = ""
            pendingCallName = ""
            pendingCallCommand = null
            pendingCallClarification = false
            return false
        }
        val number = pendingCallNumber
        val name = pendingCallName
        pendingCallNumber = ""
        pendingCallName = ""
        if (no) {
            statusText = "Call cancelled. No call was placed."
            speak(statusText)
            return true
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            pendingCallCommand = AssistantCommand("Confirm call", "call_number", number = number)
            callPermission.launch(Manifest.permission.CALL_PHONE)
            return true
        }
        try {
            val result = actionDispatcher.execute(AssistantCommand("Confirmed call", "call_number", number = number))
            statusText = result
            jsonLog = JSONObject().put("action", "call_number").put("name", name)
                .put("number", number).put("execution", result).toString(2)
            speak(result)
        } catch (error: Exception) {
            statusText = "Call failed: " + (error.localizedMessage ?: "Unknown error") + ". No silent retry was attempted."
            speak(statusText)
        }
        return true
    }

    private fun loadChatHistory(): List<Pair<String, String>> {
        return try {
            val rows = JSONArray(localState.getString("chat_history", "[]"))
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val user = row.optString("user").trim()
                val assistant = row.optString("assistant").trim()
                if (user.isBlank() || assistant.isBlank()) null else user to assistant
            }.takeLast(20)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadConversationHistory(key: String): List<Pair<String, String>> {
        return try {
            val rows = JSONArray(localState.getString(key, "[]"))
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val user = row.optString("user").trim()
                val assistant = row.optString("assistant").trim()
                if (user.isBlank() || assistant.isBlank()) null else user to assistant
            }.takeLast(20)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveConversationHistory(key: String, history: List<Pair<String, String>>) {
        val rows = JSONArray()
        history.takeLast(20).forEach { (user, assistant) ->
            rows.put(JSONObject().put("user", user).put("assistant", assistant))
        }
        localState.edit().putString(key, rows.toString()).apply()
    }

    private fun saveChatHistory() {
        val rows = JSONArray()
        chatHistory.takeLast(20).forEach { (user, assistant) ->
            rows.put(JSONObject().put("user", user).put("assistant", assistant))
        }
        localState.edit().putString("chat_history", rows.toString()).apply()
    }

    private fun isMissingApiKeyError(message: String): Boolean {
        val value = message.lowercase(Locale.ROOT)
        return value.contains("api key is missing") || value.contains("api key missing") ||
            value.contains("add your") && value.contains("api key") ||
            value.contains("save a") && value.contains("api key")
    }

    private fun promptForApiKey(provider: String) {
        apiKeyPromptProvider = provider
        showApiKeyPrompt = true
        statusText = "$provider API key is missing. Open Settings to add it."
        jsonLog = JSONObject().put("error", "API key is missing. Open Settings to add it.")
            .put("provider", provider).put("recovery", "Open Settings and save the encrypted key.").toString(2)
        // Speak this locally; missing credentials must not depend on cloud TTS.
        speakAndroidFallback("Aapki $provider API key missing hai. Settings kholkar key save kar dijiye.")
    }

    private fun maybeRefreshMemorySummary(
        voice: Boolean, provider: AiProvider, apiKey: String, history: List<Pair<String, String>>
    ) {
        val count = if (voice) voiceExchangeCount else chatExchangeCount
        val last = if (voice) lastVoiceSummaryCount else lastChatSummaryCount
        if (count - last < 5 || apiKey.isBlank()) return
        val previous = if (voice) voiceMemorySummary else chatMemorySummary
        // Throttle failed summary attempts too; retry after five more exchanges.
        if (voice) {
            lastVoiceSummaryCount = count
            localState.edit().putInt("voice_summary_count", count).apply()
        } else {
            lastChatSummaryCount = count
            localState.edit().putInt("chat_summary_count", count).apply()
        }
        lifecycleScope.launch {
            try {
                val summary = aiBrain.summarizeMemory(provider, apiKey, previous, history).trim().take(900)
                if (summary.isNotBlank()) {
                    if (voice) {
                        voiceMemorySummary = summary
                        lastVoiceSummaryCount = count
                        localState.edit().putString("voice_memory_summary", summary)
                            .putInt("voice_summary_count", count).apply()
                    } else {
                        chatMemorySummary = summary
                        lastChatSummaryCount = count
                        localState.edit().putString("chat_memory_summary", summary)
                            .putInt("chat_summary_count", count).apply()
                    }
                }
            } catch (_: Exception) {
                // Keep the previous compact summary; the rolling 20-turn transcript remains available.
            }
        }
    }

    private fun reportAiError(error: Exception, provider: String, model: String, speakNotice: Boolean) {
        val apiError = error as? AiRequestException
        val statusCode = apiError?.statusCode ?: 0
        val rawDetail = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        val is429 = statusCode == 429
        val lower = rawDetail.lowercase(Locale.ROOT)
        val daily = listOf("per_day", "per day", "perday", "requestsperday", "requests_per_day", "daily quota",
            "daily limit", "billing quota", "billing limit", "quota exhausted", "limit: 0").any { lower.contains(it) }
        val detail = when {
            is429 && daily -> "Gemini ki daily quota/billing limit khatam ho gayi hai. Billing ya quota reset hone tak OpenAI provider switch karein."
            is429 -> "Gemini par temporary RPM/rate-limit burst hai. Thodi der baad retry karein; available models aur saved OpenAI key par failover bhi try kiya gaya."
            statusCode in listOf(400, 404, 422) -> rawDetail + ". Settings mein model check karke retry karein."
            else -> rawDetail.replace(Regex("https?://\\S+"), "[provider URL hidden]")
        }
        showQuotaActions = is429
        jsonLog = JSONObject().put("status_code", statusCode)
            .put("provider", apiError?.providerName ?: provider).put("model", apiError?.modelName ?: model)
            .put("message", rawDetail).put("user_message", detail).toString(2)
        statusText = detail
        if (speakNotice) speak(if (is429) detail else "AI request mein problem hui. Details action log mein hain.")
    }

    private fun isBuilderRequest(text: String): Boolean =
        Regex("(?i)\\b(?:builder\\s*mode|app\\s*prototype|html\\s*app)\\b|" +
            "\\b(?:create|build|make|design|banao|banana|banani)\\b.{0,40}\\b(?:website|web\\s*site|webpage|web\\s*page|portfolio|landing\\s*page|todo\\s*app|calculator\\s*app|app|site|page)\\b|" +
            "\\b(?:website|web\\s*site|webpage|web\\s*page|portfolio|landing\\s*page|todo\\s*app|calculator\\s*app|app|site|page)\\b.{0,40}\\b(?:banao|banana|banani|create|build|make|design)\\b")
            .containsMatchIn(text)

    private fun isNewBuilderProjectRequest(text: String): Boolean =
        Regex("(?i)\\b(?:banao|banana|create|build|make|new|start)\\b").containsMatchIn(text)

    private fun openBuilderForPrompt(text: String) {
        val intent = Intent(this, BuilderActivity::class.java)
            .putExtra(BuilderActivity.EXTRA_PROMPT, text)
            .putExtra(BuilderActivity.EXTRA_NEW_PROJECT, isNewBuilderProjectRequest(text))
        startActivity(intent)
        statusText = "Builder Mode opened. Generating your project."
        speak("Builder mode khol raha hoon. Aapka project banana shuru karta hoon.")
    }

    private fun sendChatMessage() {
        val question = chatQuestion.trim()
        if (question.isBlank() || isChatBusy) return
        if (isBuilderRequest(question)) {
            chatQuestion = ""
            chatHistory = (chatHistory + (question to "Opening AI Builder and generating your project…")).takeLast(20)
            saveChatHistory()
            openBuilderForPrompt(question)
            return
        }
        if (handleWakeWordRename(question)) { chatHistory = (chatHistory + (question to "Wake word updated to $wakeWord.")).takeLast(20); saveChatHistory(); return }
        if (isWakeWordSuggestionRequest(question)) { suggestAndSaveWakeWord(); chatHistory = (chatHistory + (question to "You can call me $wakeWord.")).takeLast(20); saveChatHistory(); return }
        if (isStoryStopRequest(question)) { stopStoryPlayback(); chatHistory = (chatHistory + (question to "Story playback stopped.")).takeLast(20); saveChatHistory(); return }
        if (isStoryRequest(question)) {
            chatHistory = (chatHistory + (question to "Story generated below. Audio playback starts automatically.")).takeLast(20)
            saveChatHistory()
            chatQuestion = ""
            generateAndTellStory(question)
            return
        }
        val apiKey = secureKeyStore.readApiKey(selectedProvider)?.trim()
        if (apiKey.isNullOrBlank()) {
            promptForApiKey(selectedProvider)
            chatStatus = "API key required. Open Settings to add it."
            reportAiError(IllegalStateException("API key is missing. Open Settings to add it."),
                selectedProvider, if (selectedProvider == "Gemini") geminiModel else openAiModel, speakNotice = true)
            return
        }
        val provider = if (selectedProvider == "Gemini") AiProvider.GEMINI else AiProvider.OPENAI
        val requestModel = if (provider == AiProvider.GEMINI) geminiModel else openAiModel
        val previous = chatHistory
        chatQuestion = ""
        isChatBusy = true
        jsonLog = JSONObject().put("status", "loading").put("message", "Soch raha hoon...")
            .put("provider", selectedProvider).put("model", requestModel)
            .put("key_present", true).toString(2)
        chatStatus = "Soch raha hoon..."
        lifecycleScope.launch {
            try {
                val answer = aiBrain.askConversation(provider, apiKey, previous, question, chatMemorySummary, if (provider == AiProvider.GEMINI) geminiModel else openAiModel)
                chatHistory = (previous + (question to answer)).takeLast(20)
                saveChatHistory()
                chatExchangeCount++
                localState.edit().putInt("chat_exchange_count", chatExchangeCount).apply()
                maybeRefreshMemorySummary(false, provider, apiKey, chatHistory)
                chatStatus = "Reply ready."
                speak(answer)
            } catch (error: Exception) {
                chatQuestion = question
                val detail = error.localizedMessage ?: "Request failed"
                if (isMissingApiKeyError(detail)) promptForApiKey(selectedProvider)
                chatStatus = "Chat failed: $detail"
                reportAiError(error, selectedProvider, requestModel, speakNotice = true)
            } finally { isChatBusy = false }
        }
    }

    private fun decodePhotoPreview(uri: Uri): ImageBitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                null
            } else {
                var sample = 1
                while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1200) sample *= 2
                val options = BitmapFactory.Options().apply { inSampleSize = sample }
                val bitmap = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                }
                bitmap?.asImageBitmap()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun preparePhotoForUpload(uri: Uri): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not read the selected image." }
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1600) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("Could not decode the selected image.")
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }

    private fun editSelectedPhoto() {
        val uri = selectedPhotoUri ?: run { photoEditMessage = "Choose a photo first."; return }
        if (!selectedProvider.equals("Gemini", ignoreCase = true)) {
            photoEditMessage = "Photo editing currently uses Gemini image-capable models. Select Gemini in Settings and save a Gemini API key."
            return
        }
        val apiKey = secureKeyStore.readApiKey("Gemini")
        if (apiKey.isNullOrBlank()) {
            photoEditMessage = "Save your Gemini API key in Settings first. Your existing encrypted key storage is used."
            return
        }
        val prompt = photoEditPrompt.trim()
        if (prompt.isBlank()) { photoEditMessage = "Describe the change you want to make."; return }
        isEditingPhoto = true
        editedPhotoBitmap = null
        photoEditMessage = "Uploading photo and generating the edit…"
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { preparePhotoForUpload(uri) }
                val result = aiBrain.editPhoto(apiKey, bytes, "image/jpeg", prompt)
                val bitmap = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(result.imageBytes, 0, result.imageBytes.size)?.asImageBitmap()
                } ?: throw IllegalStateException("Gemini returned an image that Android could not preview.")
                editedPhotoBitmap = bitmap
                photoEditMessage = result.message
            } catch (error: Exception) {
                val detail = error.localizedMessage ?: "Unknown error"
                photoEditMessage = if (detail.contains("HTTP 400") || detail.contains("HTTP 404") ||
                    detail.contains("not support", ignoreCase = true) || detail.contains("image output", ignoreCase = true))
                    "This Gemini key/model may not have image-edit access. Try an image-generation-enabled Gemini model/key. Details: $detail"
                else "Photo edit failed: $detail"
            } finally { isEditingPhoto = false }
        }
    }

    private fun requestMissedCallAccess() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            loadLastMissedCall()
        } else {
            callLogPermission.launch(Manifest.permission.READ_CALL_LOG)
        }
    }

    private fun loadLastMissedCall() {
        try {
            val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE)
            val cursor = contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                "${CallLog.Calls.TYPE}=?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString()),
                "${CallLog.Calls.DATE} DESC"
            )
            cursor?.use { rows ->
                if (!rows.moveToFirst()) {
                    missedCallDetails = ""
                    missedSummary = "No missed calls found in the call log."
                    localState.edit().putString("last_missed_summary", missedSummary).apply()
                    workflowMessage = missedSummary
                    return
                }
                val numberIndex = rows.getColumnIndex(CallLog.Calls.NUMBER)
                val dateIndex = rows.getColumnIndex(CallLog.Calls.DATE)
                val number = if (numberIndex >= 0) rows.getString(numberIndex).orEmpty() else "Unknown number"
                val dateMillis = if (dateIndex >= 0) rows.getLong(dateIndex) else 0L
                val time = if (dateMillis > 0L) DateFormat.getDateTimeInstance().format(Date(dateMillis)) else "Time unavailable"
                missedCallDetails = "Missed call from $number at $time"
                missedSummary = missedCallDetails
                localState.edit().putString("last_missed_summary", missedSummary).apply()
                workflowMessage = "Latest missed call loaded locally."
            } ?: run {
                workflowMessage = "Could not read the call log on this device."
            }
        } catch (_: SecurityException) {
            workflowMessage = "Call-log permission was denied or revoked."
        } catch (error: Exception) {
            workflowMessage = "Missed-call lookup failed: ${error.localizedMessage ?: "Unknown error"}"
        }
    }

    private fun summarizeMissedCall() {
        val details = missedCallDetails
        if (details.isBlank()) {
            workflowMessage = "Read the latest missed call first."
            return
        }
        val apiKey = secureKeyStore.readApiKey(selectedProvider)
        if (apiKey.isNullOrBlank()) {
            workflowMessage = "Add your $selectedProvider API key in Settings to create an AI brief."
            return
        }
        isSummarizingCall = true
        lifecycleScope.launch {
            try {
                val provider = if (selectedProvider == "Gemini") AiProvider.GEMINI else AiProvider.OPENAI
                val command = aiBrain.ask(
                    provider,
                    apiKey,
                    "Convert this missed-call detail into one short, neutral Hinglish reminder. Do not guess caller identity or intent. Detail: $details"
                )
                missedSummary = command.reply
                localState.edit().putString("last_missed_summary", missedSummary).apply()
                workflowMessage = "Hinglish missed-call brief saved on this device."
                speak(command.reply)
            } catch (error: Exception) {
                workflowMessage = "AI brief failed: ${error.localizedMessage ?: "Request failed"}"
            } finally {
                isSummarizingCall = false
            }
        }
    }

    private fun generateSocialCaption() {
        val apiKey = secureKeyStore.readApiKey(selectedProvider)
        if (apiKey.isNullOrBlank()) {
            workflowMessage = "Add your $selectedProvider API key in Settings first."
            return
        }
        isGeneratingCaption = true
        lifecycleScope.launch {
            try {
                val provider = if (selectedProvider == "Gemini") AiProvider.GEMINI else AiProvider.OPENAI
                val command = aiBrain.ask(
                    provider,
                    apiKey,
                    "Write one natural, engaging social media caption in Hinglish. Keep it concise, do not add fake facts, and return the caption as reply. Topic/context: ${socialCaption.ifBlank { heardText }}"
                )
                socialCaption = command.reply
                workflowMessage = "AI caption draft ready. Review or edit before filling."
            } catch (error: Exception) {
                workflowMessage = "Caption generation failed: ${error.localizedMessage ?: "Request failed"}"
            } finally {
                isGeneratingCaption = false
            }
        }
    }

    private fun openWorkflowApp(packageName: String, label: String) {
        try {
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent == null) {
                workflowMessage = "$label is not installed or cannot be opened."
                return
            }
            startActivity(launchIntent)
            workflowMessage = "$label opened. Navigate to the search/composer screen, then use Fill."
        } catch (error: Exception) {
            workflowMessage = "Could not open $label: ${error.localizedMessage ?: "Unknown error"}"
        }
    }

    private fun fillSocialCaption(packageName: String, label: String) {
        if (!isAccessibilityServiceEnabled()) {
            accessibilityEnabled = false
            accessibilityPromptReason = "Filling a caption in another app needs Sagar-AI Accessibility Service."
            showAccessibilityDialog = true
            workflowMessage = "Enable Sagar-AI Accessibility to fill this caption."
            return
        }
        workflowMessage = when {
            !accessibilityEnabled -> "Enable Sagar-AI Accessibility first."
            SagarAccessibilityService.fillCaptionInActiveApp(packageName, socialCaption.trim()) ->
                "Caption filled in $label. Review it and tap Post/Share yourself."
            else -> "Caption field not found. Open $label, navigate to its composer, then try again."
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, SagarAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    override fun onResume() {
        super.onResume()
        if (::secureKeyStore.isInitialized) {
            accessibilityEnabled = isAccessibilityServiceEnabled()
            if (accessibilityEnabled) {
                val pending = pendingAccessibilityCommand
                if (pending != null) {
                    pendingAccessibilityCommand = null
                    showAccessibilityDialog = false
                    window.decorView.post { executeAndroidAction(pending) }
                }
            }
        }
        permissionRefresh++
    }

    private fun requestOrStartListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            if (!activeSession) beginActiveSession()
            if (isTtsSpeaking || textToSpeech?.isSpeaking == true) {
                // Explicit tap-to-barge-in: stop speech first, then hand the audio route to STT.
                interruptSpeechAndListen()
            } else startListening()
        } else {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun requestRecognitionAudioFocus() {
        try {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                recognitionAudioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            )
        } catch (_: Exception) { }
    }

    private fun abandonRecognitionAudioFocus() {
        try {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(recognitionAudioFocusListener)
        } catch (_: Exception) { }
    }

    private fun startListening() {
        if (recognitionStarting || isListening || isTtsSpeaking || textToSpeech?.isSpeaking == true) return
        val recognizer = speechRecognizer ?: run {
            statusText = "Speech recognition is unavailable."
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (ttsHindi) "hi-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        try {
            recognitionStarting = true
            isListening = true
            sessionHandler.removeCallbacks(followUpRunnable)
            requestRecognitionAudioFocus()
            statusText = "Listening…"
            recognizer.startListening(intent)
        } catch (exception: Exception) {
            isListening = false
            recognitionStarting = false
            abandonRecognitionAudioFocus()
            statusText = "Couldn't start listening. Tap to retry."
            if (activeSession) scheduleFollowUpListen(900L)
        }
    }

    private fun speak(message: String) {
        if (message.isBlank()) {
            jsonLog = JSONObject().put("status", "tts_skipped").put("message", "Reply text was blank; TTS was not called.").toString(2)
            return
        }
        val chunks = splitForSpeech(message)
        if (chunks.isEmpty()) {
            jsonLog = JSONObject().put("status", "tts_skipped").put("message", "Reply became empty after speech cleanup.").toString(2)
            return
        }
        val cleaned = chunks.joinToString(". ")
        val openAiKey = if (cloudNeuralTts && ::secureKeyStore.isInitialized)
            secureKeyStore.readApiKey("OpenAI") else null
        if (openAiKey.isNullOrBlank() || cleaned.length > 4000) {
            speakAndroidChunks(chunks)
            return
        }
        prepareSpeechSession()
        speechSequence += 1L
        val sequence = speechSequence
        lifecycleScope.launch {
            try {
                val audio = aiBrain.synthesizeOpenAiSpeech(openAiKey, cleaned, voiceGender, ttsHindi)
                if (sequence != speechSequence) return@launch
                val file = withContext(Dispatchers.IO) {
                    File(cacheDir, "sagar-ai-tts-$sequence.mp3").apply { writeBytes(audio) }
                }
                withContext(Dispatchers.Main) { startCloudTtsPlayback(file, sequence, chunks) }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    if (sequence == speechSequence) {
                        statusText = "Cloud voice unavailable; using Android voice."
                        jsonLog = JSONObject().put("status", "cloud_tts_fallback")
                            .put("provider", "OpenAI TTS").put("model", "gpt-4o-mini-tts")
                            .put("message", error.localizedMessage ?: "Cloud voice failed; Android TTS fallback selected.")
                            .toString(2)
                        startAndroidSpeech(chunks, sequence)
                    }
                }
            }
        }
    }

    private fun speakAndroidFallback(message: String) {
        val chunks = splitForSpeech(message)
        if (chunks.isNotEmpty()) speakAndroidChunks(chunks)
    }

    private fun prepareSpeechSession() {
        sessionHandler.removeCallbacks(followUpRunnable)
        sessionHandler.removeCallbacks(storyStopListenRunnable)
        if (isListening || recognitionStarting) {
            try { speechRecognizer?.cancel() } catch (_: Exception) { }
        }
        isListening = false
        recognitionStarting = false
        abandonRecognitionAudioFocus()
        stopHandsFreeBargeInMonitor()
        stopCloudTtsPlayer()
        textToSpeech?.stop()
        isTtsSpeaking = true
        finalSpeechUtteranceId = ""
        try {
            textToSpeech?.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        } catch (_: Exception) { }
        requestRecognitionAudioFocus()
    }

    private fun speakAndroidChunks(chunks: List<String>) {
        prepareSpeechSession()
        speechSequence += 1L
        startAndroidSpeech(chunks, speechSequence)
    }

    private fun startAndroidSpeech(chunks: List<String>, sequence: Long) {
        val engine = textToSpeech
        if (engine == null) {
            isTtsSpeaking = false
            jsonLog = JSONObject().put("status", "tts_unavailable").put("provider", "Android TTS")
                .put("model", "system engine").put("message", "TTS engine is not initialized. Reply remains visible.")
                .toString(2)
            statusText = "Voice output is not ready. The reply remains visible on screen."
            abandonRecognitionAudioFocus()
            if (activeSession) scheduleFollowUpListen(600L)
            return
        }
        isTtsSpeaking = true
        finalSpeechUtteranceId = ""
        engine.stop()
        chunks.forEachIndexed { index, chunk ->
            val utteranceId = "sagar-ai-$sequence-$index"
            if (index == chunks.lastIndex) finalSpeechUtteranceId = utteranceId
            engine.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null, utteranceId)
        }
    }

    private fun startCloudTtsPlayback(file: File, sequence: Long, fallbackChunks: List<String>) {
        if (sequence != speechSequence) { file.delete(); return }
        try {
            stopCloudTtsPlayer()
            cloudTtsFile = file
            val player = MediaPlayer()
            cloudTtsPlayer = player
            player.setOnPreparedListener {
                if (sequence != speechSequence) {
                    stopCloudTtsPlayer()
                    return@setOnPreparedListener
                }
                isTtsSpeaking = true
                it.start()
                if (handsFreeBargeIn) startHandsFreeBargeInMonitor()
            }
            player.setOnCompletionListener {
                stopCloudTtsPlayer()
                isTtsSpeaking = false
                abandonRecognitionAudioFocus()
                if (storyText.isNotBlank()) storyStatus = "Story playback finished. You can continue speaking."
                if (activeSession) { markSessionActivity(); scheduleFollowUpListen(400L) }
            }
            player.setOnErrorListener { _, _, _ ->
                stopCloudTtsPlayer()
                if (sequence == speechSequence) startAndroidSpeech(fallbackChunks, sequence)
                true
            }
            player.setDataSource(file.absolutePath)
            player.prepareAsync()
        } catch (_: Exception) {
            stopCloudTtsPlayer()
            startAndroidSpeech(fallbackChunks, sequence)
        }
    }

    private fun stopCloudTtsPlayer() {
        try { cloudTtsPlayer?.setOnCompletionListener(null); cloudTtsPlayer?.setOnErrorListener(null); cloudTtsPlayer?.stop() } catch (_: Exception) { }
        try { cloudTtsPlayer?.release() } catch (_: Exception) { }
        cloudTtsPlayer = null
        try { cloudTtsFile?.delete() } catch (_: Exception) { }
        cloudTtsFile = null
    }

    private fun interruptSpeechAndListen() {
        speechSequence += 1L
        stopHandsFreeBargeInMonitor()
        stopCloudTtsPlayer()
        try { textToSpeech?.stop() } catch (_: Exception) { }
        isTtsSpeaking = false
        finalSpeechUtteranceId = ""
        abandonRecognitionAudioFocus()
        if (!activeSession) beginActiveSession()
        sessionHandler.postDelayed({
            if (activeSession && !isListening && !recognitionStarting) startListening()
        }, 180L)
    }

    private fun startHandsFreeBargeInMonitor() {
        if (!handsFreeBargeIn || !isTtsSpeaking || bargeInMonitoring ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val sampleRate = 16000
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, 4096))
        } catch (_: Exception) { return }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) { recorder.release(); return }
        bargeInRecorder = recorder
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                bargeInEchoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                bargeInNoiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }
            recorder.startRecording()
            bargeInMonitoring = true
            bargeInThread = Thread {
                val buffer = ShortArray(1024)
                var voicedWindows = 0
                while (bargeInMonitoring) {
                    val count = try { recorder.read(buffer, 0, buffer.size) } catch (_: Exception) { -1 }
                    if (count <= 0) break
                    var energy = 0.0
                    for (i in 0 until count) {
                        val value = buffer[i].toDouble()
                        energy += value * value
                    }
                    val rms = kotlin.math.sqrt(energy / count)
                    if (rms > 2100.0) voicedWindows++ else voicedWindows = maxOf(0, voicedWindows - 1)
                    if (voicedWindows >= 5) {
                        sessionHandler.post {
                            if (handsFreeBargeIn && isTtsSpeaking) interruptSpeechAndListen()
                        }
                        break
                    }
                }
            }.apply { name = "SagarAiVoiceActivity"; isDaemon = true; start() }
        } catch (_: Exception) {
            stopHandsFreeBargeInMonitor()
        }
    }

    private fun stopHandsFreeBargeInMonitor() {
        bargeInMonitoring = false
        try { bargeInRecorder?.stop() } catch (_: Exception) { }
        try { bargeInRecorder?.release() } catch (_: Exception) { }
        bargeInRecorder = null
        try { bargeInEchoCanceler?.release() } catch (_: Exception) { }
        bargeInEchoCanceler = null
        try { bargeInNoiseSuppressor?.release() } catch (_: Exception) { }
        bargeInNoiseSuppressor = null
        bargeInThread = null
    }

    private fun splitForSpeech(message: String): List<String> {
        val spokenText = message
            .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
            .replace(Regex("[*_~`]"), "")
            .replace(Regex("\\[([^]]+)]\\((https?://[^)]+)\\)"), "$1")
            .replace(Regex("(?m)^\\s*[-•]+\\s*"), "")
            .replace(Regex("[\\p{So}\\p{Sk}]+"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val sentences = spokenText.split(Regex("(?<=[.!?।])\\s+")).filter { it.isNotBlank() }
        val chunks = mutableListOf<String>()
        sentences.forEach { sentence ->
            if (sentence.length <= 190) chunks.add(sentence)
            else {
                var current = StringBuilder()
                sentence.split(Regex("\\s+")).forEach { word ->
                    if (current.isNotEmpty() && current.length + word.length + 1 > 190) {
                        chunks.add(current.toString())
                        current = StringBuilder()
                    }
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                }
                if (current.isNotEmpty()) chunks.add(current.toString())
            }
        }
        return chunks
    }

    private fun voiceMatchesGender(voice: Voice, gender: String): Boolean {
        val metadata = (voice.name + " " + voice.features.orEmpty().joinToString(" ")).lowercase(Locale.ROOT)
        return if (gender == "male") {
            Regex("(?:^|[^a-z])male(?:$|[^a-z])|man_voice|masculine").containsMatchIn(metadata)
        } else {
            Regex("(?:^|[^a-z])female(?:$|[^a-z])|woman_voice|feminine").containsMatchIn(metadata)
        }
    }

    private fun applyTtsPreferences() {
        val engine = textToSpeech ?: return
        engine.setSpeechRate(voiceSpeed.coerceIn(0.85f, 1.05f))
        val genderPitch = if (voiceGender == "male") 0.95f else 1.03f
        engine.setPitch((voicePitch * genderPitch).coerceIn(0.85f, 1.15f))
        val language = if (ttsHindi) "hi" else "en"
        val candidates = engine.voices.orEmpty().filter { it.locale.language == language }
        val genderCandidates = candidates.filter { voiceMatchesGender(it, voiceGender) }
        val pool = genderCandidates.ifEmpty { candidates }
        val preferred = pool.sortedWith(
            compareByDescending<Voice> { it.quality }
                .thenByDescending { it.locale.country == "IN" }
                .thenByDescending { it.isNetworkConnectionRequired }
        ).firstOrNull()
        if (preferred != null) {
            engine.voice = preferred
            voiceQualityNote = when {
                genderCandidates.isEmpty() -> "This Android TTS engine doesn't expose a matching " + voiceGender + " " + (if (ttsHindi) "Hindi" else "English") + " voice. Using its best available voice; install another neural voice engine for a closer match."
                preferred.quality >= Voice.QUALITY_HIGH -> "Using high-quality " + preferred.name + ". Naturalness still depends on the installed TTS engine and network voice availability."
                else -> "Using " + preferred.name + ". For a more natural voice, install a high-quality neural hi-IN/en-IN voice in Android Text-to-Speech settings."
            }
        } else {
            val result = engine.setLanguage(Locale.forLanguageTag(if (ttsHindi) "hi-IN" else "en-IN"))
            voiceQualityNote = if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED)
                "No suitable " + (if (ttsHindi) "Hindi" else "English") + " voice is installed. Install voice data in Android Text-to-Speech settings."
            else "No gender-labelled voice is exposed by this TTS engine; selected its language fallback."
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                jsonLog = JSONObject().put("status", "tts_voice_data_missing")
                    .put("provider", "Android TTS").put("model", if (ttsHindi) "hi-IN" else "en-IN")
                    .put("message", voiceQualityNote).toString(2)
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            applyTtsPreferences()
            textToSpeech?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    runOnUiThread {
                        isTtsSpeaking = true
                        if (handsFreeBargeIn) startHandsFreeBargeInMonitor()
                    }
                }
                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        if (utteranceId == finalSpeechUtteranceId) {
                            isTtsSpeaking = false
                            stopHandsFreeBargeInMonitor()
                            abandonRecognitionAudioFocus()
                            if (storyText.isNotBlank()) storyStatus = "Story playback finished. You can continue speaking."
                            if (activeSession) { markSessionActivity(); scheduleFollowUpListen(400L) }
                        }
                    }
                }
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        if (utteranceId == finalSpeechUtteranceId) {
                            isTtsSpeaking = false
                            stopHandsFreeBargeInMonitor()
                            abandonRecognitionAudioFocus()
                            if (storyText.isNotBlank()) storyStatus = "TTS playback failed · story text is visible; retry voice."
                            if (activeSession) scheduleFollowUpListen(500L)
                        }
                    }
                }
            })
        } else {
            voiceQualityNote = "Android TTS initialization failed. Check the installed text-to-speech engine and voice data."
            jsonLog = JSONObject().put("status", "tts_unavailable").put("provider", "Android TTS")
                .put("model", "system engine").put("message", voiceQualityNote).toString(2)
            if (storyText.isNotBlank()) storyStatus = "TTS unavailable · story text remains visible."
        }
    }

    override fun onDestroy() {
        sessionHandler.removeCallbacksAndMessages(null)
        speechSequence += 1L
        recognitionStarting = false
        isListening = false
        isTtsSpeaking = false
        stopHandsFreeBargeInMonitor()
        stopCloudTtsPlayer()
        abandonRecognitionAudioFocus()
        speechRecognizer?.destroy()
        speechRecognizer = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        super.onDestroy()
    }
}
