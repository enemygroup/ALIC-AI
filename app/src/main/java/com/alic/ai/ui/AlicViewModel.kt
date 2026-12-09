package com.alic.ai.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.ConnectivityManager
import android.net.Network
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alic.ai.data.*
import com.alic.ai.device.AppInfo
import com.alic.ai.device.AlicTools
import com.alic.ai.projectbuild.ProjectBuilder
import com.alic.ai.projectbuild.WebProjectPrompt
import com.alic.ai.projectbuild.ProjectParser
import com.alic.ai.projectbuild.ProjectPrompt
import com.alic.ai.projectbuild.ProjectSaver
import com.alic.ai.device.AppLauncher
import com.alic.ai.device.ToolExecutor
import com.alic.ai.device.Command
import com.alic.ai.device.CommandRouter
import com.alic.ai.live.LiveSessionController
import com.alic.ai.wake.WakeWordService
import com.alic.ai.service.VoiceSessionService
import com.alic.ai.voice.VoiceEngine
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

class AlicViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val settingsStore = SettingsStore(ctx)
    private val secure = SecureStore(ctx)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val gemini = GeminiClient(http)
    /** Coding uses its own client: a stalled stream fails after 60 s, with no slow retries. */
    private val geminiCode = GeminiClient(http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build())
    private val openai = OpenAIClient(http)
    val voice = VoiceEngine(ctx)
    val launcher = AppLauncher(ctx)
    private val tools = ToolExecutor(ctx, launcher)
    private val history = HistoryRepository(ctx)
    private val owner = "local"

    // ---------- global state ----------
    var settings by mutableStateOf(AppSettings()); private set
    var settingsLoaded by mutableStateOf(false); private set
    var hasKey by mutableStateOf(secure.apiKey.isNotBlank()); private set
    var hasOpenAIKey by mutableStateOf(secure.openaiKey.isNotBlank()); private set
    val secureStorageAvailable get() = secure.secureStorageAvailable
    private var chatOrb by mutableStateOf(OrbState.IDLE)
    private var chatLevel by mutableStateOf(0f)
    /** While a Live session runs (started by the app, the wake word or the assistant) the orb follows it. */
    val orb: OrbState get() = if (LiveSessionController.active) LiveSessionController.orb else chatOrb
    val level: Float get() = if (LiveSessionController.active) LiveSessionController.level else chatLevel
    var online by mutableStateOf(true); private set
    var toast by mutableStateOf<String?>(null)
    var pendingCommand by mutableStateOf<Command?>(null); private set

    // ---------- chat ----------
    var messages by mutableStateOf<List<ChatMessage>>(emptyList()); private set
    var conversations by mutableStateOf<List<Conversation>>(emptyList()); private set
    var busy by mutableStateOf(false); private set
    private var convId = UUID.randomUUID().toString()
    private var convCreated = System.currentTimeMillis()
    private var job: Job? = null

    // ---------- live ----------
    val liveActive: Boolean get() = LiveSessionController.active
    val liveStatus: String get() = LiveSessionController.status
    val liveConnected: Boolean get() = LiveSessionController.connected
    val liveMuted: Boolean get() = LiveSessionController.muted
    val liveLog: List<ChatMessage> get() = LiveSessionController.log
    var liveRequested by mutableStateOf(false)
    fun requestLive() { liveRequested = true }

    // ---------- coding & vision ----------
    var coding by mutableStateOf<List<ChatMessage>>(emptyList()); private set
    var codingBusy by mutableStateOf(false); private set
    private var codingId = UUID.randomUUID().toString()
    private var codingJob: Job? = null
    var visionBitmap by mutableStateOf<Bitmap?>(null); private set
    private var visionImage: ImageData? = null
    var visionAnswer by mutableStateOf(""); private set
    var visionBusy by mutableStateOf(false); private set

    // ---------- AI config ----------
    var testResult by mutableStateOf<String?>(null); private set
    var testBusy by mutableStateOf(false); private set
    var textModels by mutableStateOf<List<String>>(emptyList()); private set
    var liveModels by mutableStateOf<List<String>>(emptyList()); private set

    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { online = true }
        override fun onLost(network: Network) { online = false }
    }

    val licence = com.alic.ai.licence.LicenceManager(ctx)
    var licenceReady by mutableStateOf(false); private set
    var licenceChecking by mutableStateOf(true); private set
    var licenceSignedIn by mutableStateOf(false); private set
    var licenceMsg by mutableStateOf(""); private set
    /** True right after the licence is accepted: the intro video plays before the app. */
    var showIntro by mutableStateOf(false); private set
    /** False while the face lock is on (only when an owner face is saved). */
    var faceUnlocked by mutableStateOf(false)
    /** PIN / fingerprint lock. Starts locked every time the app opens. */
    var appUnlocked by mutableStateOf(false)
    /** Set when the permissions step is complete for this launch. */
    var permissionsOk by mutableStateOf(false)

    /** Called when the PIN or fingerprint succeeds. */
    fun markUnlocked() {
        com.alic.ai.security.AppPin.recordSuccess(ctx)
        appUnlocked = true
    }
    fun finishIntro() { showIntro = false }

    /** Re-checks the saved licence. Called on start and after sign-in or activation. */
    fun refreshLicence() {
        viewModelScope.launch {
            licenceChecking = true
            licenceSignedIn = licence.signedIn()
            val r = if (licenceSignedIn) licence.verifyStored() else com.alic.ai.licence.LicenceResult.Denied("Sign in first.")
            when (r) {
                is com.alic.ai.licence.LicenceResult.Ok -> { ThemeState.planTier = com.alic.ai.licence.PlanTier.of(licence.savedPlan()); if (!licenceReady) showIntro = true; licenceReady = true; licenceMsg = "" }
                is com.alic.ai.licence.LicenceResult.Offline -> { ThemeState.planTier = com.alic.ai.licence.PlanTier.of(licence.savedPlan()); if (!licenceReady) showIntro = true; licenceReady = true; licenceMsg = r.msg }
                is com.alic.ai.licence.LicenceResult.Denied -> { licenceReady = false; licenceMsg = r.msg }
            }
            licenceChecking = false
        }
    }

    init {
        viewModelScope.launch {
            com.alic.ai.security.AppLockBus.relock.drop(1).collect {
                appUnlocked = false
                faceUnlocked = !com.alic.ai.face.FaceLock.hasOwner(ctx)
            }
        }
        faceUnlocked = !com.alic.ai.face.FaceLock.hasOwner(ctx)
        voice.init()
        // Spoken coding requests (Live voice) go to the same coding agent as typed ones
        com.alic.ai.live.LiveSessionController.codingHandler = { req ->
            viewModelScope.launch {
                if (!busy) {
                    messages = messages + ChatMessage(role = "user", text = req)
                    startCoding(req)
                }
            }
        }
        refreshLicence()
        LiveSessionController.projectHook = { a -> startProject(a) }
        online = cm.activeNetwork != null
        try { cm.registerDefaultNetworkCallback(netCb, Handler(Looper.getMainLooper())) } catch (e: Exception) {}
        viewModelScope.launch { settingsStore.flow.collect { settings = it; ThemeState.apply(it.themeMode, it.accent); ThemeState.orbStyle = it.orbStyle; ThemeState.palette = ThemePalettes.byId(it.appTheme); ThemeState.applyOrb(it); settingsLoaded = true } }
        viewModelScope.launch { snapshotFlow { LiveSessionController.lastError }.collect { e -> if (e != null) { toast = e; voiceNote = e; LiveSessionController.lastError = null } } }
        viewModelScope.launch {
            // a Live session saved its transcript to disk (possibly started by the wake word): refresh the history list
            snapshotFlow { LiveSessionController.endedTick }.drop(1).collect {
                val list = withContext(Dispatchers.IO) { history.loadLocal(owner) }
                conversations = list.sortedByDescending { it.createdAt }
            }
        }
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { history.loadLocal(owner) }
            conversations = list.sortedByDescending { it.createdAt }
        }
    }

    override fun onCleared() {
        LiveSessionController.projectHook = null
        try { cm.unregisterNetworkCallback(netCb) } catch (e: Exception) {}
        LiveSessionController.stop(ifOwner = LiveSessionController.OWNER_APP)
        voice.shutdown()
    }

    // ---------- prompts ----------
    private fun systemPrompt(extra: String = ""): String = Prompts.system(settings, extra)

    private val voiceHint = "\nYour reply will be spoken aloud: use plain conversational sentences, no Markdown, no lists, and keep it brief."

    private fun cfg() = ApiConfig(secure.apiKey, settings.model, settings.baseUrl)

    private fun friendly(e: Throwable): String = when {
        e is UnknownHostException -> "No internet connection. Check your network and try again."
        e is SocketTimeoutException -> "The request timed out. Please try again."
        e is GeminiException && e.code == 400 && e.message.orEmpty().contains("API key", true) -> "Gemini rejected the API key. Check it in Settings > Gemini API configuration."
        e is GeminiException && (e.code == 401 || e.code == 403) -> "Access denied (${e.code}): ${e.message}"
        e is GeminiException && e.code == 404 -> "Model not found. Pick another model in Gemini API configuration. (${e.message})"
        e is GeminiException && e.code == 429 -> "Rate limit or quota reached. Wait a moment and retry."
        else -> e.message ?: "Something went wrong."
    }

    // ---------- chat ----------
    private fun replaceLast(text: String) {
        val l = messages
        if (l.isEmpty()) return
        messages = l.dropLast(1) + l.last().copy(text = text)
    }

    fun send(text: String) {
        val t = text.trim()
        if (codingRunning && isCancelWord(t)) { cancelCoding(); return }
        if (t.isEmpty() || busy) return
        messages = messages + ChatMessage(role = "user", text = t)
        val cmd = CommandRouter.parse(t)
        if (cmd != null) {
            if (settings.confirmActions) pendingCommand = cmd else runCommand(cmd)
            return
        }
        if (handleMemoryCommand(t)) return
        if (com.alic.ai.projectbuild.CodingAgent.isCodingRequest(t)) { startCoding(t); return }
        ask()
    }

    fun confirmCommand(ok: Boolean) {
        val c = pendingCommand ?: return
        pendingCommand = null
        if (ok) runCommand(c) else { messages = messages + ChatMessage(role = "model", text = "Cancelled."); persist() }
    }

    /** "memory me study folder me save karo: text". Saves only when the user asks. Returns true if handled. */
    private fun handleMemoryCommand(t: String): Boolean {
        val lower = t.lowercase()
        if (!lower.contains("folder") || !listOf("save", "rakh", "add", "likh").any { lower.contains(it) }) return false
        val fm = Regex("(?i)([\\p{L}\\d ]{1,24}?)\\s+folder").find(t) ?: return false
        val wanted = fm.groupValues[1].replace(Regex("(?i)^(memory\\s+)?(me\\s+)?"), "").trim()
        if (wanted.isBlank()) return false
        val colon = t.indexOf(':')
        val content = if (colon >= 0) t.substring(colon + 1).trim()
        else Regex("(?i)(save|rakh|add|likh)\\w*(\\s+kar(o|\\s+do|do))?").find(t)
            ?.let { t.substring(it.range.last + 1).trim() } ?: ""
        val known = com.alic.ai.data.MemoryItems.folders(settings.memoryFolders)
        val folder = known.firstOrNull { it.equals(wanted, ignoreCase = true) } ?: wanted.take(20)
        val reply = when {
            content.isBlank() -> "Sir, kya save karna hai? Example: memory me study folder me save karo: kal exam hai."
            else -> {
                val items = com.alic.ai.data.MemoryItems.list(settings.memoryItemsJson) +
                    com.alic.ai.data.MemItem(folder, content, System.currentTimeMillis())
                val newFolders = if (known.any { it.equals(folder, ignoreCase = true) }) known else known + folder
                updateSettings { it.copy(
                    memoryItemsJson = com.alic.ai.data.MemoryItems.toJson(items),
                    memoryFolders = com.alic.ai.data.MemoryItems.joinFolders(newFolders)
                ) }
                "Sir, \"$folder\" folder mein save kar diya. Ye memory tab tak rahegi jab tak aap delete na karein."
            }
        }
        messages = messages + ChatMessage(role = "user", text = t)
        messages = messages + ChatMessage(role = "model", text = reply)
        persist()
        return true
    }

    private var codingRunning = false
    private var cancelRequested = false

    private fun isCancelWord(t: String): Boolean {
        val x = t.lowercase()
        return listOf("cancel", "ruko", "band karo", "rok do").any { x.contains(it) }
    }

    /** Stops a running coding job. Files already written stay on the device. */
    private fun cancelCoding() {
        cancelRequested = true
        job?.cancel()
        messages = messages + ChatMessage(role = "model", text = "Sir, coding cancel kar di. Jo files ban chuki thi woh Download/Alic Mobile mein hain.")
        persist()
    }

    /** Coding mode: real progress lines in chat, then a report that only claims success when files are saved. */
    private fun startCoding(request: String) {
        job?.cancel()
        busy = true; chatOrb = OrbState.THINKING
        codingRunning = true; cancelRequested = false
        messages = messages + ChatMessage(role = "model", text = "Sir, main aapka project bana raha hoon. Rokne ke liye \"cancel karo\" bolein.")
        persist()
        job = viewModelScope.launch {
            val report = try {
                withContext(Dispatchers.IO) {
                    com.alic.ai.projectbuild.CodingAgent.build(ctx, geminiCode, cfg(), request) { line ->
                        viewModelScope.launch {
                            messages = messages + ChatMessage(role = "model", text = line)
                            persist()
                        }
                    }
                }
            } catch (e: Exception) {
                null
            }
            if (!cancelRequested) {
                val text = if (report == null) "Sir, coding ruk gaya. Dobara try karein."
                else com.alic.ai.projectbuild.CodingAgent.summary(report)
                messages = messages + ChatMessage(role = "model", text = text)
                persist()
            }
            codingRunning = false
            busy = false
            chatOrb = OrbState.IDLE
        }
    }

    private fun runCommand(c: Command) {
        if (c is Command.YouTube) {
            viewModelScope.launch {
                val r = withContext(Dispatchers.IO) { tools.run("youtube_search", JSONObject().put("query", c.query).put("music", c.music)) }
                messages = messages + ChatMessage(role = "model", text = r)
                persist()
            }
            return
        }
        val r = launcher.execute(c)
        messages = messages + ChatMessage(role = "model", text = r)
        persist()
        chatOrb = OrbState.IDLE
    }

    private fun ask() {
        job?.cancel()
        busy = true; chatOrb = OrbState.THINKING
        val hist = messages
        messages = messages + ChatMessage(role = "model", text = "")
        job = viewModelScope.launch {
            val sb = StringBuilder()
            try {
                val contents = gemini.contentsOf(hist)
                var rounds = 0
                while (true) {
                    val modelParts = JSONArray()
                    val calls = mutableListOf<Pair<String, JSONObject>>()
                    gemini.streamParts(cfg(), systemPrompt(), contents, AlicTools.declarations()).collect { part ->
                        modelParts.put(part)
                        val fc = part.optJSONObject("functionCall")
                        if (fc != null) {
                            calls.add(fc.optString("name") to (fc.optJSONObject("args") ?: JSONObject()))
                        } else {
                            val t = part.optString("text", "")
                            if (t.isNotEmpty()) { sb.append(t); replaceLast(sb.toString()) }
                        }
                    }
                    rounds++
                    if (calls.isEmpty() || rounds > 5) break
                    contents.put(JSONObject().put("role", "model").put("parts", modelParts))
                    val responses = JSONArray()
                    for ((name, args) in calls) {
                        val result = tools.run(name, args)
                        sb.append("⚙️ ").append(result).append("\n\n")
                        replaceLast(sb.toString())
                        responses.put(
                            JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", JSONObject().put("output", result)))
                        )
                    }
                    contents.put(JSONObject().put("role", "user").put("parts", responses))
                }
                if (sb.isEmpty()) replaceLast("I couldn't generate a response. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = friendly(e)
                replaceLast((if (sb.isEmpty()) "" else sb.toString() + "\n\n") + "⚠️ $msg")
                toast = msg
            }
            busy = false
            persist()
            chatOrb = OrbState.IDLE
        }
    }

    fun regenerate() {
        if (busy) return
        val l = messages
        val lastUser = l.indexOfLast { it.isUser }
        if (lastUser < 0) return
        messages = l.take(lastUser + 1)
        ask()
    }

    fun speakMessage(text: String) {
        stopAll()
        chatOrb = OrbState.SPEAKING
        voice.speak(text, settings) { chatOrb = OrbState.IDLE }
    }

    /** Stops speaking and any in-flight generation. */
    fun stopAll() {
        job?.cancel(); busy = false
        voice.stopSpeaking()
        messages = messages.filterNot { !it.isUser && it.text.isBlank() }
        chatOrb = OrbState.IDLE
        chatLevel = 0f
    }

    fun newConversation() {
        stopAll()
        convId = UUID.randomUUID().toString(); convCreated = System.currentTimeMillis()
        messages = emptyList()
    }

    fun openConversation(id: String) {
        val c = conversations.firstOrNull { it.id == id } ?: return
        stopAll()
        convId = c.id; convCreated = c.createdAt; messages = c.messages
    }

    fun clearChat() { deleteConversation(convId); newConversation() }

    private fun persist() {
        val clean = messages.filter { it.text.isNotBlank() }
        if (clean.isEmpty()) return
        val title = clean.firstOrNull { it.isUser }?.text?.take(40)?.replace('\n', ' ') ?: "Chat"
        saveConversation(Conversation(convId, title, convCreated, clean))
    }

    private fun saveConversation(c: Conversation) {
        conversations = (listOf(c) + conversations.filter { it.id != c.id }).sortedByDescending { it.createdAt }
        val snap = conversations
        viewModelScope.launch { withContext(Dispatchers.IO) { history.saveLocal(owner, snap) } }
    }

    fun deleteConversation(id: String) {
        conversations = conversations.filter { it.id != id }
        val snap = conversations
        viewModelScope.launch { withContext(Dispatchers.IO) { history.saveLocal(owner, snap) } }
        if (id == convId) messages = emptyList()
    }

    fun clearAllHistory() {
        conversations = emptyList(); messages = emptyList()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { history.saveLocal(owner, emptyList()) }
            toast = "History cleared."
        }
    }

    fun deleteAllMyData() {
        clearAllHistory()
        updateSettings { it.copy(memoryNotes = emptyList(), memoryItemsJson = "[]") }
        toast = "Your data was deleted."
    }

    fun exportText(c: Conversation): String {
        val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        return buildString {
            append("ALIC AI — ").append(c.title).append("\n\n")
            c.messages.forEach {
                append(if (it.isUser) "You" else "ALIC AI").append(" [").append(df.format(Date(it.ts))).append("]\n")
                append(it.text).append("\n\n")
            }
        }
    }

    fun exportCurrent(): String? =
        if (messages.none { it.text.isNotBlank() }) null
        else exportText(Conversation(convId, messages.firstOrNull { it.isUser }?.text?.take(40) ?: "Chat", convCreated, messages))

    fun exportAll(): String? = if (conversations.isEmpty()) null else conversations.joinToString("\n----------\n\n") { exportText(it) }

    // ---------- live: state and logic live in LiveSessionController so the wake word / assistant can start it too ----------
    fun startLive() {
        voiceNote = null
        when (LiveSessionController.start(LiveSessionController.OWNER_APP)) {
            LiveSessionController.StartResult.NO_API_KEY -> toast = "Add your Gemini API key first (Settings > Gemini API configuration)."
            LiveSessionController.StartResult.MIC_DENIED -> { toast = "Microphone permission is required for Live conversation."; voiceNote = "Microphone unavailable." }
            else -> {}
        }
    }

    fun toggleMute() = LiveSessionController.toggleMute()
    fun endLive() = LiveSessionController.stop()

    // ---------- wake word lifecycle (called from MainActivity onStart/onStop; the app is visible, so Android allows the mic service) ----------
    fun onAppStart(c: Context) {
        viewModelScope.launch {
            val st = settingsStore.flow.first()
            val mic = ContextCompat.checkSelfPermission(c, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (st.wakeEnabled && mic) WakeWordService.start(c)
        }
    }

    fun onAppStop(c: Context) {
        viewModelScope.launch {
            val st = settingsStore.flow.first()
            if (st.wakeEnabled && !st.wakeAlwaysOn) WakeWordService.stop(c)
        }
    }

    // ---------- apps ----------
    fun installedApps(): List<AppInfo> = launcher.installedApps()

    fun launchApp(a: AppInfo) {
        if (!launcher.launchPackage(a.pkg)) toast = "Couldn't open ${a.label}."
    }

    fun youtube(query: String, music: Boolean) { toast = launcher.youtube(query, music) }
    fun runDirect(c: Command) { toast = launcher.execute(c) }

    // ---------- coding studio ----------
    fun codingSend(mode: String, lang: String, instruction: String, code: String) {
        if (codingBusy) return
        if (instruction.isBlank() && code.isBlank()) { toast = "Enter an instruction or some code first."; return }
        val text = buildString {
            append("[Mode: ").append(mode).append("] [Language: ").append(lang).append("]\n")
            if (instruction.isNotBlank()) append(instruction.trim()).append("\n")
            if (code.isNotBlank()) append("\n```\n").append(code.trim()).append("\n```\n")
        }
        coding = coding + ChatMessage(role = "user", text = text)
        runCoding()
    }

    fun codingRegenerate() {
        if (codingBusy) return
        val i = coding.indexOfLast { it.isUser }
        if (i < 0) return
        coding = coding.take(i + 1)
        runCoding()
    }

    var codeStage by mutableStateOf(CodeStage.IDLE); private set
    var codeStream by mutableStateOf(""); private set
    var codeChecks by mutableStateOf<List<String>>(emptyList()); private set
    var codeStartMs by mutableStateOf(0L); private set
    var codeEndMs by mutableStateOf(0L); private set
    /** Folder with the last built website (for the in-app preview). */
    var webDir by mutableStateOf<String?>(null); private set
    var webPages by mutableStateOf<List<String>>(emptyList()); private set

    fun dismissCoding() { if (!codingBusy) codeStage = CodeStage.IDLE }

    /** Called by the Live tool and the chat tool loop. Returns at once; the work runs in the background. */
    fun startProject(args: JSONObject): String {
        val d = args.optString("description").trim()
        if (d.isBlank()) return "Tell me what the app should do."
        if (codingBusy) return "A coding task is already running. Wait for it to finish."
        buildProject(d, web = Regex("website|web ?site|वेबसाइट|साइट", RegexOption.IGNORE_CASE).containsMatchIn(d))
        return "Started building the project. Watch the coding screen. The files will be saved to the Download folder."
    }

    private fun buildProject(desc: String, web: Boolean = false) {
        val project = ProjectBuilder.projectName(desc)
        codingBusy = true
        codingJob?.cancel()
        codeStage = CodeStage.UNDERSTAND
        codeStream = ""; codeChecks = emptyList()
        codeStartMs = System.currentTimeMillis(); codeEndMs = 0L
        codingJob = viewModelScope.launch {
            val sb = StringBuilder()
            try {
                codeFlow(if (web) WebProjectPrompt.SYSTEM else ProjectPrompt.SYSTEM, listOf(ChatMessage(role = "user", text = desc))).collect { chunk ->
                    if (sb.isEmpty()) codeStage = CodeStage.WRITE
                    sb.append(chunk)
                    codeStream = sb.toString()
                }
                codeStage = CodeStage.VALIDATE
                val files = ProjectParser.parse(sb.toString())
                val lines = mutableListOf<String>()
                var ok = files.isNotEmpty()
                if (files.isEmpty()) lines += "No project files were found in the reply (it may be cut off)."
                files.forEach { (path, body) ->
                    if (CodeCheck.balanced(body)) lines += "$path: brackets OK, ${body.lines().size} lines"
                    else { ok = false; lines += "$path: unbalanced brackets" }
                }
                if (web && files.isNotEmpty()) {
                    val pages = files.filter { it.first.endsWith(".html") }
                    val complete = pages.count { it.second.contains("<html") && it.second.contains("</html>") }
                    if (pages.size >= 10 && complete == pages.size) lines += "Pages OK: ${pages.size} complete HTML pages"
                    else { ok = false; lines += "Pages: ${pages.size} found, ${complete} complete. Need at least 10." }
                    if (files.none { it.first == "style.css" }) { ok = false; lines += "style.css is missing" }
                    val dir = File(ctx.filesDir, "webprojects/$project")
                    files.forEach { (path, body) -> File(dir, path).apply { parentFile?.mkdirs(); writeText(body) } }
                    webDir = dir.absolutePath
                    webPages = pages.map { it.first }.sortedBy { if (it == "index.html") "" else it }
                }
                if (files.isNotEmpty()) {
                    val r = withContext(Dispatchers.IO) { ProjectSaver.saveProject(ctx, project, files) }
                    lines += "Saved ${r.saved} files to Download/ALIC_AI/$project/"
                    if (r.zipPath != null) lines += "ZIP: ${r.zipPath} (${r.zipBytes} bytes)"
                    else { ok = false; lines += "ZIP could not be saved." }
                    if (r.failed > 0) { ok = false; lines += "${r.failed} files could not be saved." }
                }
                codeChecks = lines
                codeStage = if (ok) CodeStage.DONE else CodeStage.ERROR
            } catch (e: CancellationException) {
                codeStage = CodeStage.IDLE
                throw e
            } catch (e: Exception) {
                val m = friendly(e); toast = m
                codeChecks = listOf("Request failed: $m")
                codeStage = CodeStage.ERROR
            }
            codeEndMs = System.currentTimeMillis()
            codingBusy = false
        }
    }

    private fun runCoding() {
        val hist = coding
        coding = coding + ChatMessage(role = "model", text = "")
        codingBusy = true
        codingJob?.cancel()
        codeStage = CodeStage.UNDERSTAND
        codeStream = ""; codeChecks = emptyList()
        codeStartMs = System.currentTimeMillis(); codeEndMs = 0L
        codingJob = viewModelScope.launch {
            val sb = StringBuilder()
            try {
                codeFlow(
                    systemPrompt("\nYou are in ALIC Coding Studio. Give complete, correct, runnable code in fenced blocks with the language tag, then a brief explanation. When debugging, find the root cause first. You never execute code; say so if asked to run it."),
                    hist
                ).collect { chunk ->
                    if (sb.isEmpty()) codeStage = CodeStage.WRITE
                    sb.append(chunk)
                    codeStream = sb.toString()
                    coding = coding.dropLast(1) + coding.last().copy(text = sb.toString())
                }
                codeStage = CodeStage.VALIDATE
                val (ok, lines) = CodeCheck.run(sb.toString())
                codeChecks = lines
                codeStage = if (ok) CodeStage.DONE else CodeStage.ERROR
            } catch (e: CancellationException) {
                codeStage = CodeStage.IDLE
                throw e
            } catch (e: Exception) {
                val m = friendly(e); toast = m
                coding = coding.dropLast(1) + coding.last().copy(text = (if (sb.isEmpty()) "" else sb.toString() + "\n\n") + "⚠️ $m")
                codeChecks = listOf("Request failed: $m")
                codeStage = CodeStage.ERROR
            }
            codeEndMs = System.currentTimeMillis()
            codingBusy = false
            val clean = coding.filter { it.text.isNotBlank() }
            if (clean.isNotEmpty()) saveConversation(Conversation(codingId, "Code: " + clean.first().text.lines().getOrElse(1) { "session" }.take(32), System.currentTimeMillis(), clean))
        }
    }

    fun codingClear() { codingJob?.cancel(); codingBusy = false; codeStage = CodeStage.IDLE; coding = emptyList(); codingId = UUID.randomUUID().toString() }

    // ---------- vision ----------
    fun loadImage(uri: Uri) {
        viewModelScope.launch {
            try {
                val (bmp, data) = withContext(Dispatchers.IO) { decode(uri) }
                visionBitmap = bmp; visionImage = data; visionAnswer = ""
            } catch (e: Exception) {
                toast = "Couldn't load the image: ${e.localizedMessage}"
            }
        }
    }

    private fun decode(uri: Uri): Pair<Bitmap, ImageData> {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: throw IllegalStateException("unsupported image")
        val orient = try {
            cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        } catch (e: Exception) { null } ?: ExifInterface.ORIENTATION_NORMAL
        val deg = when (orient) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f }
        if (deg != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return bmp to ImageData("image/jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    fun askVision(question: String) {
        val img = visionImage ?: run { toast = "Choose or capture an image first."; return }
        if (visionBusy) return
        val q = question.ifBlank { "Describe this image in detail." }
        visionBusy = true; visionAnswer = ""
        viewModelScope.launch {
            val sb = StringBuilder()
            try {
                gemini.stream(
                    cfg(), systemPrompt("\nYou are analysing an image supplied by the user. Be accurate; say when something is unclear."),
                    listOf(ChatMessage(role = "user", text = q)), img
                ).collect { sb.append(it); visionAnswer = sb.toString() }
                if (sb.isNotEmpty()) saveConversation(
                    Conversation(title = "Vision: " + q.take(32), messages = listOf(ChatMessage(role = "user", text = "[Image] $q"), ChatMessage(role = "model", text = sb.toString())))
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val m = friendly(e); toast = m; visionAnswer = "⚠️ $m"
            }
            visionBusy = false
        }
    }

    fun clearVision() { visionBitmap = null; visionImage = null; visionAnswer = "" }

    // ---------- voice screen message, direct tool runs, profile picture ----------
    var voiceNote by mutableStateOf<String?>(null)

    /** Runs a phone tool directly from a UI screen (alarm, timer ...) and shows its result. */
    fun runTool(name: String, args: JSONObject) {
        viewModelScope.launch { toast = tools.run(name, args) }
    }

    var avatar by mutableStateOf<Bitmap?>(null); private set

    private fun avatarFile() = java.io.File(ctx.filesDir, "avatar.jpg")

    fun loadAvatar() {
        viewModelScope.launch {
            val f = avatarFile()
            avatar = withContext(Dispatchers.IO) { if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null }
        }
    }

    fun setAvatar(uri: Uri) {
        viewModelScope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) {
                    val (b, _) = decode(uri)
                    val side = minOf(b.width, b.height)
                    val sq = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
                    val small = Bitmap.createScaledBitmap(sq, 512, 512, true)
                    java.io.FileOutputStream(avatarFile()).use { small.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    small
                }
                avatar = bmp
            } catch (e: Exception) {
                toast = "Couldn't set the picture: ${e.localizedMessage}"
            }
        }
    }

    // ---------- persona (name + Gemini voice + personality) ----------
    fun selectPersona(id: String) {
        val p = Personas.byId(id)
        updateSettings { it.copy(persona = p.id, liveVoice = if (p.voice.isNotEmpty()) p.voice else it.liveVoice) }
        toast = "${p.name} selected (voice: ${if (p.voice.isNotEmpty()) p.voice else settings.liveVoice})"
    }

    fun selectCustomVoice(voice: String) {
        updateSettings { it.copy(persona = Personas.custom.id, liveVoice = voice) }
        toast = "Custom voice: $voice"
    }

    // ---------- web search (Gemini with Google Search grounding) ----------
    var webAnswer by mutableStateOf(""); private set
    var webBusy by mutableStateOf(false); private set

    fun searchWeb(q: String) {
        if (webBusy || q.isBlank()) return
        webBusy = true; webAnswer = ""
        viewModelScope.launch {
            val sb = StringBuilder()
            try {
                gemini.streamParts(
                    cfg(), systemPrompt("\nAnswer using current information from the web. Be concise and state the key facts."),
                    gemini.contentsOf(listOf(ChatMessage(role = "user", text = q))), null, true
                ).collect { part ->
                    val t = part.optString("text", "")
                    if (t.isNotEmpty() && !part.has("functionCall")) { sb.append(t); webAnswer = sb.toString() }
                }
                if (sb.isEmpty()) webAnswer = "No answer was returned."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val m = friendly(e); webAnswer = "⚠️ $m"; toast = m
            }
            webBusy = false
        }
    }

    // ---------- file assistant (PDF, text, images, ... sent to Gemini) ----------
    var fileName by mutableStateOf(""); private set
    private var fileData: ImageData? = null
    var fileAnswer by mutableStateOf(""); private set
    var fileBusy by mutableStateOf(false); private set

    fun loadFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val (name, data) = withContext(Dispatchers.IO) {
                    val cr = ctx.contentResolver
                    val mime = cr.getType(uri) ?: "application/octet-stream"
                    val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("cannot read the file")
                    if (bytes.size > 12 * 1024 * 1024) throw IllegalStateException("the file is larger than 12 MB")
                    val nm = cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: "file"
                    nm to ImageData(mime, Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
                fileName = name; fileData = data; fileAnswer = ""
            } catch (e: Exception) {
                toast = "Couldn't load the file: ${e.localizedMessage}"
            }
        }
    }

    fun askFile(question: String) {
        val data = fileData ?: run { toast = "Choose a file first."; return }
        if (fileBusy) return
        val q = question.ifBlank { "Summarize this file." }
        fileBusy = true; fileAnswer = ""
        viewModelScope.launch {
            val sb = StringBuilder()
            try {
                gemini.stream(cfg(), systemPrompt("\nYou are helping with a file the user attached. Answer from the file."), listOf(ChatMessage(role = "user", text = q)), data)
                    .collect { sb.append(it); fileAnswer = sb.toString() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val m = friendly(e); toast = m; fileAnswer = "⚠️ $m"
            }
            fileBusy = false
        }
    }

    fun clearFile() { fileName = ""; fileData = null; fileAnswer = "" }

    // ---------- image generation ----------
    var imageBitmap by mutableStateOf<Bitmap?>(null); private set
    var imageNote by mutableStateOf(""); private set
    var imageBusy by mutableStateOf(false); private set

    fun generateImage(prompt: String) {
        if (imageBusy || prompt.isBlank()) return
        imageBusy = true; imageNote = ""
        viewModelScope.launch {
            try {
                val (bytes, note) = gemini.generateImage(cfg(), settings.imageModel, prompt)
                if (bytes == null) {
                    imageNote = note.ifBlank { "The model returned no image. Check the image model in Gemini API configuration." }
                } else {
                    imageBitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    imageNote = note
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val m = friendly(e); toast = m; imageNote = "⚠️ $m"
            }
            imageBusy = false
        }
    }

    // ---------- settings / API ----------
    fun updateSettings(block: (AppSettings) -> AppSettings) {
        val n = block(settings)
        settings = n
        ThemeState.apply(n.themeMode, n.accent)
        ThemeState.orbStyle = n.orbStyle
        ThemeState.palette = ThemePalettes.byId(n.appTheme)
        ThemeState.applyOrb(n)
        viewModelScope.launch { settingsStore.update { n } }
    }

    fun currentKeyHint(): String { val k = secure.apiKey; return if (k.length > 8) k.take(4) + "••••" + k.takeLast(4) else if (k.isNotEmpty()) "••••" else "" }

    fun saveOpenAIKey(k: String) {
        secure.openaiKey = k
        hasOpenAIKey = secure.openaiKey.isNotBlank()
        toast = if (hasOpenAIKey) "OpenAI key saved securely." else "OpenAI key removed."
    }

    /**
     * Coding engine. Gemini is the default (free tier). ChatGPT is used only when selected and has a key;
     * on a credit, quota, billing or auth error before any output, it continues with Gemini automatically.
     */
    private fun codeFlow(system: String, hist: List<ChatMessage>): Flow<String> = flow {
        val st = settings
        val key = secure.openaiKey
        if (st.codingProvider == "openai" && key.isNotBlank()) {
            var emitted = false
            try {
                openai.stream(key, st.openaiModel, system, hist).collect {
                    emitted = true
                    emit(it)
                }
                return@flow
            } catch (e: ApiException) {
                val msg = e.message.orEmpty().lowercase()
                val switchable = e.code in listOf(401, 402, 403, 429) || msg.contains("credit") || msg.contains("quota") || msg.contains("billing")
                if (emitted || !switchable) throw e
                toast = "ChatGPT has no credits or quota left. Continuing with Gemini."
            }
        }
        emitAll(geminiCode.stream(cfg(), system, hist, null, 1))
    }

    fun saveYouTubeKey(k: String) {
        secure.youtubeKey = k
        toast = if (secure.youtubeKey.isNotBlank()) "YouTube key saved." else "YouTube key removed."
    }

    fun saveApiKey(k: String) { secure.apiKey = k; hasKey = secure.apiKey.isNotBlank(); toast = if (hasKey) "API key saved securely." else "API key removed." }

    fun testApi() {
        if (testBusy) return
        testBusy = true; testResult = null
        viewModelScope.launch {
            testResult = try { "✅ Connected. Model replied: " + gemini.test(cfg()) } catch (e: Exception) { "❌ " + friendly(e) }
            testBusy = false
        }
    }

    fun fetchModels() {
        viewModelScope.launch {
            try {
                val (t, l) = gemini.listModels(cfg())
                textModels = t.sorted(); liveModels = l.sorted()
                if (t.isEmpty() && l.isEmpty()) toast = "No models returned for this key."
            } catch (e: Exception) { toast = friendly(e) }
        }
    }
}
