package com.sagarai.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class BuilderVersion(val prompt: String, val html: String, val timestamp: Long)

class BuilderActivity : ComponentActivity() {
    private val brain = AiBrain()
    private lateinit var keyStore: SecureKeyStore
    private val versions = mutableStateListOf<BuilderVersion>()
    private val savedProjects = mutableStateListOf<Pair<String, String>>()
    private var projectId by mutableStateOf("")
    private var projectName by mutableStateOf("My Project")
    private var prompt by mutableStateOf("")
    private var html by mutableStateOf("")
    private var status by mutableStateOf("Describe your website or app to start building.")
    private var busy by mutableStateOf(false)
    private var preview by mutableStateOf(false)
    private var desktopViewport by mutableStateOf(false)
    private var showCode by mutableStateOf(false)
    private var runtimeError by mutableStateOf("")
    private var reloadToken by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keyStore = SecureKeyStore(this)
        loadLatestProject()
        val incomingPrompt = intent.getStringExtra(EXTRA_PROMPT).orEmpty()
        val startNew = intent.getBooleanExtra(EXTRA_NEW_PROJECT, false)
        if (incomingPrompt.isNotBlank()) {
            if (startNew) startNewProject()
            prompt = incomingPrompt
        }
        setContent {
            MaterialTheme {
                val context = LocalContext.current
                val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
                    if (uri != null) {
                        try {
                            contentResolver.openOutputStream(uri)?.use { it.write(html.toByteArray(Charsets.UTF_8)) }
                                ?: throw IllegalStateException("Could not open the selected export destination.")
                            status = "HTML exported successfully."
                        } catch (error: Exception) {
                            status = "Export failed: ${error.localizedMessage ?: "Unknown error"}"
                        }
                    }
                }
                if (showCode) {
                    AlertDialog(
                        onDismissRequest = { showCode = false },
                        title = { Text("Generated HTML source") },
                        text = { Text(html.take(12000), color = Color(0xFFB9E8FF), fontSize = 11.sp,
                            modifier = Modifier.height(420.dp).verticalScroll(rememberScrollState())) },
                        confirmButton = { TextButton(onClick = { copyCode(context); showCode = false }) { Text("COPY CODE") } },
                        dismissButton = { TextButton(onClick = { showCode = false }) { Text("CLOSE") } }
                    )
                }
                Surface(Modifier.fillMaxSize(), color = Color(0xFF07111F)) {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("SAGAR-AI BUILDER", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold)
                                Text(if (preview) "LIVE MOBILE PREVIEW" else "AI WEBSITE & APP BUILDER",
                                    color = Color(0xFF9DB7CC), fontSize = 11.sp)
                            }
                            TextButton(onClick = { if (preview) { preview = false; status = "Back to Builder. Describe an edit below." } else finish() }) {
                                Text(if (preview) "← BACK TO CHAT" else "CLOSE")
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        if (!preview) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { startNewProject() }) { Text("＋ NEW PROJECT") }
                                Text("Saved: " + savedProjects.size, color = Color(0xFF9DB7CC), fontSize = 11.sp)
                            }
                            savedProjects.take(5).forEach { (id, name) ->
                                TextButton(onClick = { openProject(id) }) {
                                    Text("OPEN · " + name, color = Color(0xFFB9E8FF), fontSize = 10.sp)
                                }
                            }
                            OutlinedTextField(value = projectName, onValueChange = { projectName = it },
                                modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Project name") })
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(value = prompt, onValueChange = { prompt = it },
                                modifier = Modifier.fillMaxWidth(), minLines = 3,
                                label = { Text(if (html.isBlank()) "What should I build?" else "Describe an edit or a new feature") },
                                placeholder = { Text("Ek modern portfolio website banao…") })
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { generateOrEdit() }, modifier = Modifier.fillMaxWidth(),
                                enabled = !busy && prompt.isNotBlank()) {
                                Text(if (busy) "BUILDING…" else if (html.isBlank()) "BUILD PROJECT" else "GENERATE / APPLY EDIT")
                            }
                            if (html.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = { runtimeError = ""; preview = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text("▶  LIVE PREVIEW")
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { showCode = true }) { Text("VIEW CODE") }
                                    OutlinedButton(onClick = { copyCode(context) }) { Text("COPY CODE") }
                                    OutlinedButton(onClick = { exportLauncher.launch(exportFileName()) }) { Text("EXPORT .HTML") }
                                }
                                Text("VERSION HISTORY", color = Color(0xFF54D6FF), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                versions.takeLast(8).reversed().forEachIndexed { index, version ->
                                    TextButton(onClick = {
                                        html = version.html
                                        prompt = version.prompt
                                        saveProject()
                                        status = "Restored version from ${formatTime(version.timestamp)}"
                                    }) {
                                        Text("v${versions.size - index} · ${formatTime(version.timestamp)} · ${version.prompt.take(52)}",
                                            color = Color(0xFFB9E8FF), fontSize = 10.sp)
                                    }
                                }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { reloadToken++ }) { Text("↻ RELOAD") }
                                OutlinedButton(onClick = { desktopViewport = !desktopViewport }) {
                                    Text(if (desktopViewport) "MOBILE VIEW" else "DESKTOP VIEW")
                                }
                                OutlinedButton(onClick = { showCode = true }) { Text("VIEW CODE") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { copyCode(context) }) { Text("COPY CODE") }
                                OutlinedButton(onClick = { exportLauncher.launch(exportFileName()) }) { Text("EXPORT .HTML") }
                                OutlinedButton(onClick = { preview = false; prompt = "Fix this preview issue: ${runtimeError.take(500)}" }) { Text("BACK TO CHAT") }
                            }
                            if (runtimeError.isNotBlank()) {
                                Surface(color = Color(0xFF3A2025), shape = RoundedCornerShape(10.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                        Text("Preview runtime error: ${runtimeError.take(500)}", color = Color(0xFFFFB4AB), fontSize = 11.sp)
                                        Button(onClick = { fixRuntimeError() }, enabled = !busy) { Text("FIX THIS ERROR") }
                                    }
                                }
                            }
                            val previewScroll = rememberScrollState()
                            Box(Modifier.fillMaxWidth().weight(1f).horizontalScroll(previewScroll)) {
                                key(reloadToken, desktopViewport, html.hashCode()) {
                                    AndroidView(
                                        modifier = if (desktopViewport) Modifier.width(980.dp).fillMaxSize()
                                            else Modifier.fillMaxWidth().fillMaxSize(),
                                        factory = { ctx ->
                                            WebView(ctx).apply {
                                                settings.javaScriptEnabled = true
                                                settings.domStorageEnabled = true
                                                settings.allowFileAccess = false
                                                settings.allowContentAccess = false
                                                settings.allowFileAccessFromFileURLs = false
                                                settings.allowUniversalAccessFromFileURLs = false
                                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                                settings.blockNetworkLoads = true
                                                settings.javaScriptCanOpenWindowsAutomatically = false
                                                settings.setSupportMultipleWindows(false)
                                                if (android.os.Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                                                webViewClient = object : WebViewClient() {
                                                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                                                        if (request.isForMainFrame) runtimeError = "WebView error ${error.errorCode}: ${error.description}"
                                                    }
                                                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                                                        runtimeError = "Preview renderer crashed. Reload or ask Sagar-AI to repair the HTML."
                                                        return true
                                                    }
                                                }
                                                webChromeClient = object : WebChromeClient() {
                                                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                                        if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                                            runtimeError = "${message.message()} (line ${message.lineNumber()})"
                                                        }
                                                        return true
                                                    }
                                                }
                                                val errorMonitor = "<script>window.addEventListener('error',function(e){console.error('Runtime error: '+(e.message||'unknown')+' at '+(e.filename||'')+':'+(e.lineno||0));});window.addEventListener('unhandledrejection',function(e){console.error('Unhandled promise rejection: '+String(e.reason));});</script>"
                                                val monitoredHtml = if (html.contains("</head>", true))
                                                    html.replace(Regex("(?i)</head>"), errorMonitor + "</head>")
                                                else errorMonitor + html
                                                loadDataWithBaseURL("https://appassets.androidplatform.net/", monitoredHtml, "text/html", "UTF-8", null)
                                            }
                                        },
                                        onRelease = { webView ->
                                            webView.stopLoading()
                                            webView.destroy()
                                        }
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(status, color = if (status.contains("failed", true) || status.contains("error", true)) Color(0xFFFFB4AB) else Color(0xFF9DB7CC), fontSize = 11.sp)
                    }
                }
            }
        }
        if (incomingPrompt.isNotBlank()) window.decorView.post { generateOrEdit() }
    }

    private fun generateOrEdit() {
        val instruction = prompt.trim()
        if (instruction.isBlank() || busy) return
        val providerName = keyStore.getProvider()
        val apiKey = keyStore.readApiKey(providerName)?.trim()
        if (apiKey.isNullOrBlank()) {
            status = "$providerName API key missing. Open Sagar-AI Settings and save it first."
            return
        }
        val provider = if (providerName.equals("Gemini", true)) AiProvider.GEMINI else AiProvider.OPENAI
        val model = getSharedPreferences("sagar_ai_local_state", MODE_PRIVATE)
            .getString(if (provider == AiProvider.GEMINI) "gemini_model" else "openai_model",
                if (provider == AiProvider.GEMINI) "gemini-3.8-flash" else "gpt-4.1-mini")
            .orEmpty()
        busy = true
        status = "Soch raha hoon… generating a complete HTML/CSS/JS bundle."
        lifecycleScope.launch {
            try {
                val generated = brain.generateBuilderHtml(provider, apiKey, instruction, html, model)
                html = generated
                if (projectId.isBlank()) projectId = UUID.randomUUID().toString()
                versions.add(BuilderVersion(instruction, generated, System.currentTimeMillis()))
                saveProject()
                status = "Project saved locally · version ${versions.size} ready."
                prompt = ""
            } catch (error: Exception) {
                status = "Builder failed: ${error.localizedMessage ?: error.javaClass.simpleName}"
            } finally { busy = false }
        }
    }

    private fun fixRuntimeError() {
        val error = runtimeError
        if (error.isBlank() || busy) return
        prompt = "Fix this JavaScript/WebView runtime error without removing existing features: $error"
        preview = false
        generateOrEdit()
    }

    private fun saveProject() {
        try {
            val root = JSONObject().put("id", projectId).put("name", projectName.ifBlank { "My Project" })
                .put("html", html).put("updated_at", System.currentTimeMillis())
            val rows = JSONArray()
            versions.forEach { rows.put(JSONObject().put("prompt", it.prompt).put("html", it.html).put("timestamp", it.timestamp)) }
            root.put("versions", rows)
            val dir = File(filesDir, "builder_projects").apply { mkdirs() }
            File(dir, "$projectId.json").writeText(root.toString(), Charsets.UTF_8)
            refreshProjectList()
            getSharedPreferences("sagar_ai_builder", MODE_PRIVATE).edit().putString("latest_project_id", projectId).apply()
        } catch (error: Exception) {
            status = "Project save failed: ${error.localizedMessage ?: "storage error"}"
        }
    }

    private fun loadLatestProject() {
        try {
            refreshProjectList()
            projectId = getSharedPreferences("sagar_ai_builder", MODE_PRIVATE).getString("latest_project_id", "").orEmpty()
            if (projectId.isBlank()) return
            val file = File(File(filesDir, "builder_projects"), "$projectId.json")
            if (!file.exists()) return
            val root = JSONObject(file.readText(Charsets.UTF_8))
            projectName = root.optString("name", "My Project")
            html = root.optString("html", "")
            val rows = root.optJSONArray("versions") ?: JSONArray()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                versions.add(BuilderVersion(row.optString("prompt"), row.optString("html"), row.optLong("timestamp")))
            }
            status = "Loaded local project · ${versions.size} saved versions."
        } catch (error: Exception) {
            status = "Could not load the previous project: ${error.localizedMessage ?: "invalid project file"}"
        }
    }


    private fun refreshProjectList() {
        val dir = File(filesDir, "builder_projects")
        if (!dir.exists()) return
        val found = dir.listFiles { file -> file.isFile && file.extension == "json" }
            .orEmpty().mapNotNull { file ->
                try {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    val id = root.optString("id")
                    if (id.isBlank()) null else id to root.optString("name", "Untitled project")
                } catch (_: Exception) { null }
            }
        savedProjects.clear()
        savedProjects.addAll(found)
    }

    private fun startNewProject() {
        projectId = ""
        projectName = "My Project"
        prompt = ""
        html = ""
        versions.clear()
        preview = false
        status = "New project ready. Describe what you want to build."
    }

    private fun openProject(id: String) {
        try {
            val file = File(File(filesDir, "builder_projects"), "$id.json")
            val root = JSONObject(file.readText(Charsets.UTF_8))
            projectId = id
            projectName = root.optString("name", "My Project")
            html = root.optString("html", "")
            versions.clear()
            val rows = root.optJSONArray("versions") ?: JSONArray()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                versions.add(BuilderVersion(row.optString("prompt"), row.optString("html"), row.optLong("timestamp")))
            }
            prompt = ""
            preview = false
            status = "Opened " + projectName + " · " + versions.size + " versions."
            getSharedPreferences("sagar_ai_builder", MODE_PRIVATE).edit().putString("latest_project_id", id).apply()
        } catch (error: Exception) {
            status = "Could not open project: " + (error.localizedMessage ?: "invalid project")
        }
    }

    private fun copyCode(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Sagar-AI generated HTML", html))
        status = "HTML source copied to clipboard."
    }

    private fun exportFileName(): String {
        val safe = projectName.trim().replace(Regex("[^A-Za-z0-9_-]+"), "-").trim('-').ifBlank { "sagar-ai-project" }
        return "$safe.html"
    }

    companion object {
        const val EXTRA_PROMPT = "com.sagarai.assistant.builder.PROMPT"
        const val EXTRA_NEW_PROJECT = "com.sagarai.assistant.builder.NEW_PROJECT"
    }

    private fun formatTime(timestamp: Long): String =
        SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(timestamp))
}
