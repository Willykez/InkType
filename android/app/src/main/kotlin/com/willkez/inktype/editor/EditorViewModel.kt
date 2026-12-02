package com.willkez.inktype.editor

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.willkez.inktype.InktypeApp
import com.willkez.inktype.ai.*
import com.willkez.inktype.data.DeviceDoc
import com.willkez.inktype.data.DeviceDocs
import com.willkez.inktype.data.DocumentStore
import com.willkez.inktype.data.RecentDoc
import com.willkez.inktype.data.Recovery
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.willkez.inktype.ui.Cmd
import com.willkez.inktype.bridge.HeadingItem
import com.willkez.inktype.bridge.ObjRect
import com.willkez.inktype.bridge.SearchHit
import com.willkez.inktype.bridge.RulerInfo
import com.willkez.inktype.bridge.TableGeo
import com.willkez.inktype.ui.RibbonModel
import com.willkez.inktype.bridge.CaretRect
import com.willkez.inktype.bridge.EditorState
import com.willkez.inktype.bridge.MobileSession
import com.willkez.inktype.bridge.PageInfo
import com.willkez.inktype.bridge.SelRect
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Everything the editor UI draws. The Rust engine owns the document; this is only a view of it. */
data class EditorUiState(
    val open: Boolean = false,
    val pages: List<PageInfo> = emptyList(),
    val state: EditorState? = null,
    val caret: CaretRect? = null,
    val selection: List<SelRect> = emptyList(),
    val tab: String = "Home",
    val ribbonExpanded: Boolean = true,
    val zoom: Float = 1f,
    val message: String? = null,
    val needsPassword: Boolean = false,
    /** Every engine command, grouped like the Word ribbon. */
    val ribbon: RibbonModel? = null,
    /** Commands (among those the ribbon is showing) that can run at the caret right now. */
    val enabled: Set<String> = emptySet(),
    /** The commands `enabled` was computed for; anything else is assumed available. */
    val watched: Set<String> = emptySet(),
    /** Names of the quick styles in the gallery. */
    val styles: List<String> = emptyList(),
    /** Table styles available for Format as Table. */
    val tableStyles: List<String> = emptyList(),
    /** Open floating panels, back to front. */
    val panels: List<String> = emptyList(),
    val backstage: Boolean = false,
    /** A command waiting for its inputs. */
    val dialogCmd: Cmd? = null,
    /** Title and text of a command result worth showing. */
    val result: Pair<String, String>? = null,
    /** Closing a document with unsaved changes asks Save / Don't save / Cancel. */
    val closePrompt: Boolean = false,
    /** The selected picture or shape, for resize handles and the picture toolbar. */
    val obj: ObjRect? = null,
    /** A misspelling or grammar issue under the caret, with suggested fixes. */
    val issue: JSONObject? = null,
    /** The grid of the table under the caret on every page it is drawn on (a long table runs over several). */
    val tableGeos: List<TableGeo> = emptyList(),
    /** Bumped when a font is added, so drawn pages are refreshed. */
    val fontGen: Int = 0,
    /** Indents and tab stops of the caret's paragraph. */
    val ruler: RulerInfo? = null,
    val showRuler: Boolean = true,
    /** Active Draw tool: `pen`, `pencil`, `highlighter`, `eraser` or `lasso`; null = typing. */
    val drawTool: String? = null,
    val drawColor: String = "000000",
    val drawWidth: Float = 2.5f,
    /** Only a stylus draws; fingers keep scrolling. */
    val stylusOnly: Boolean = false,
    /** Ink strokes inside the current lasso. */
    val lassoCount: Int = 0,
    /** Ask the canvas to scroll to this page (Navigation › Pages); `scrollTick` makes repeats count. */
    val scrollToPage: Int? = null,
    val scrollTick: Int = 0,
) {
    fun isEnabled(id: String) = id !in watched || id in enabled
}

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val store = DocumentStore(app)
    val ai = com.willkez.inktype.ai.AiAssistant(app, viewModelScope)
    private val _recents = MutableStateFlow(store.recents())
    val recents: StateFlow<List<RecentDoc>> = _recents
    private fun reloadRecents() { _recents.value = store.recents() }
    fun pinRecent(uri: String) { store.togglePin(uri); reloadRecents() }
    fun forgetRecent(uri: String) { store.forget(uri); reloadRecents() }
    fun clearRecents() { store.clear(); reloadRecents() }

    // ---- save folder ----------------------------------------------------------------------------
    private val _saveFolder = MutableStateFlow(store.saveTreeName())
    /** Readable name of the permanent save folder, or null when none is chosen. */
    val saveFolder: StateFlow<String?> = _saveFolder
    private val _askEveryTime = MutableStateFlow(store.askEveryTime)
    val askEveryTime: StateFlow<Boolean> = _askEveryTime
    private val _autoCap = MutableStateFlow(store.autoCapitalize)
    val autoCapitalize: StateFlow<Boolean> = _autoCap
    fun setAutoCapitalize(on: Boolean) { store.autoCapitalize = on; _autoCap.value = on }
    fun saveTree(): Uri? = store.saveTree()
    fun setSaveTree(uri: Uri?) { store.setSaveTree(uri); _saveFolder.value = store.saveTreeName() }
    fun setAskEveryTime(on: Boolean) { store.askEveryTime = on; _askEveryTime.value = on }

    // ---- AI assistant: it reads the selection and text, and writes only through one grouped (single-Undo) command ----

    private fun withAiContext(block: (com.willkez.inktype.ai.AiContext) -> Unit) = launchEngine(bumpEpoch = false) {
        val s = session ?: return@launchEngine
        // "Share the document text" off: only the selection leaves the device.
        val ctx = com.willkez.inktype.ai.AiContext(s.selectedText(), if (ai.config.value.shareDocument) s.documentText() else "")
        withContext(Dispatchers.Main) { block(ctx) }
    }

    /** Live writing: the assistant's commands run on the engine thread, and the whole generation is one Undo step. */
    private fun liveSink(ctx: com.willkez.inktype.ai.AiContext) = object : com.willkez.inktype.ai.LiveSink {
        private var mark = 0UL
        private var deleteFirst = false
        private var breakFirst = false

        override suspend fun begin(replaceSelection: Boolean, newParagraph: Boolean) = withContext(engineThread) {
            commandEpoch.incrementAndGet()
            val s = session
            mark = s?.undoMark() ?: 0UL
            deleteFirst = replaceSelection
            // Writing where there is already text: start a paragraph of its own rather than glueing onto it.
            breakFirst = newParagraph && !replaceSelection && s != null && !s.caretParagraphEmpty()
        }

        override suspend fun apply(commands: List<org.json.JSONObject>): String? = withContext(engineThread) {
            val s = session ?: return@withContext "No document is open."
            var list = commands
            if (breakFirst) {
                breakFirst = false
                list = listOf(org.json.JSONObject().put("cmd", "text.newParagraph").put("params", org.json.JSONObject())) + list
            }
            if (deleteFirst) {
                deleteFirst = false
                list = listOf(org.json.JSONObject().put("cmd", "text.delete").put("params", org.json.JSONObject())) + list
            }
            var note: String? = null
            try {
                s.runGroup(org.json.JSONArray(list).toString())
            } catch (e: Exception) {
                // One command the engine refused (an unknown style, say) must not lose the text: run the rest one by one.
                list.forEach { c ->
                    try { s.execute(c.getString("cmd"), c.optJSONObject("params")?.toString().orEmpty()) }
                    catch (x: Exception) { if (note == null) note = "${c.getString("cmd")}: ${x.message}" }
                }
            }
            refresh()
            note
        }

        override suspend fun end() = withContext(engineThread) {
            session?.mergeUndoSince(mark)
            refresh()
        }
    }

    fun aiText(task: com.willkez.inktype.ai.TextTask) = withAiContext { ctx ->
        if (task.needsSelection && ctx.selection.isEmpty()) say("Select some text first.") else ai.runTask(task, ctx, liveSink(ctx))
    }

    /** A free request, written straight onto the page. */
    fun aiAsk(instruction: String) = withAiContext { ctx -> ai.runAsk(instruction, ctx, liveSink(ctx)) }

    // ---- the AI dock: answers as cards, then placed where the user says ------------------------------------

    /** The conversation in the dock. */
    val thread = com.willkez.inktype.ai.AiThread(ai, viewModelScope, { agentPlan(it) }, { agentApply(it) })

    /** What is going on in the document right now, so the dock can suggest what fits. */
    fun aiSituation(): com.willkez.inktype.ai.AiSituation {
        val u = _ui.value
        val st = u.state
        return com.willkez.inktype.ai.AiSituation(st?.hasSelection == true, st?.inTable == true, (st?.wordCount ?: 0uL) == 0uL, u.obj != null)
    }

    /** A request answered as a card (nothing on the page changes until you place it). */
    fun aiAskCard(question: String) = withAiContext { ctx -> ai.openDock(); thread.ask(question, ctx) }

    /** A quick action on the selection: the result is a card with Replace / Insert, so it can be checked first. */
    fun aiTaskCard(task: com.willkez.inktype.ai.TextTask) = withAiContext { ctx ->
        if (task.needsSelection && ctx.selection.isEmpty()) say("Select some text first.")
        else { ai.openDock(); thread.ask(task.instruction, ctx, shown = task.label) }
    }

    /** Refine an answer card ("Shorter", "Now formal"): the model sees the answer and the instruction. */
    fun aiRefine(previous: String, instruction: String) = withAiContext { ctx -> thread.ask(instruction, ctx, previous = previous, shown = instruction) }

    /** Ribbon commands chosen by the model, shown as a plan to review. */
    fun aiFormat(request: String) { ai.openDock(); thread.format(request) }

    /**
     * Put a card's text on the page. [replace] swaps the selected text for it; otherwise it goes after the selection
     * (or at the cursor) in a paragraph of its own. Markdown in the text (headings, lists, tables, bold) becomes real
     * formatting, and the whole placement is one Undo step.
     */
    fun aiPlace(text: String, replace: Boolean) {
        viewModelScope.launch {
            val sink = liveSink(com.willkez.inktype.ai.AiContext("", ""))
            if (!replace && _ui.value.state?.hasSelection == true) {
                withContext(engineThread) { session?.execute("select.collapse", "{\"end\":true}") }
            }
            sink.begin(replaceSelection = replace, newParagraph = !replace)
            val md = com.willkez.inktype.ai.MdStream(fresh = true)
            val note = sink.apply(md.feed(text) + md.finish())
            sink.end()
            if (note != null) say("Placed, but the engine skipped: $note")
        }
    }

    fun aiContinue() = withAiContext { ctx -> ai.continueLive(ctx, liveSink(ctx)) }

    /** Undo everything the assistant just wrote, in one step. */
    fun aiUndoWrite() { ai.reset(); undo() }

    /** The review flow: a list of proposed changes. */
    fun aiReview(instruction: String) = withAiContext { ctx -> ai.runStructured(instruction, ctx) }

    /** Fix grammar with nothing selected: the whole document, as small find-and-replace changes that keep tables and formatting. */
    fun aiFixDocument() = withAiContext { ctx ->
        ai.runStructured("Fix spelling, grammar and punctuation across the whole document using replace operations only. Do not change wording or style.", ctx)
    }

    /** Apply operations as one Undo step. [onDone] gets an error message, or null on success. */
    fun aiApply(commandsJson: String, onDone: (String?) -> Unit) = launchEngine {
        val s = session ?: return@launchEngine
        try {
            s.runGroup(commandsJson)
            refresh()
            withContext(Dispatchers.Main) { onDone(null) }
        } catch (e: Exception) {
            refresh()
            withContext(Dispatchers.Main) { onDone(e.message ?: "The change could not be applied.") }
        }
    }


    // ---- AI command agent ------------------------------------------------------------------------
    // Where live writing (above) types text and Markdown onto the page, the agent drives the editor itself: the model
    // picks engine commands (page borders, themes, fonts, strikethrough, links, table styling...), the engine checks every
    // parameter, and the whole run is one Undo step. It reads the selection too, so "make this bold" means what it says.

    private val agentTabs = listOf("Home", "Insert", "Design", "Layout", "References", "Review", "Table Design", "Table Layout", "Picture Format", "Shape Format", "Chart Design", "SmartArt Design")
    private fun agentCommands(): List<Cmd> {
        val r = ribbon ?: return emptyList()
        return agentTabs.flatMap { r.tabCmds(it) }
            .filter { c -> c.mutates && AgentPrompts.BLOCKED_PREFIXES.none { c.id.startsWith(it) } }
            .distinctBy { it.id }
    }
    fun agentLabel(id: String): String = ribbon?.byId?.get(id)?.label ?: id

    /** Ask the model what to do. Nothing in the document changes yet. */
    suspend fun agentPlan(instruction: String): AgentPlan {
        val provider = ai.providerOrNull() ?: throw IllegalStateException("Set up an AI provider first (the gear icon).")
        val commands = agentCommands()
        val share = ai.config.value.shareDocument
        val ctx = withContext(engineThread) { session?.let { AiContext(it.selectedText(), if (share) it.documentText() else "") } } ?: AiContext("", "")
        val st = _ui.value.state
        val user = AgentPrompts.planUser(instruction, ctx.document.take(14_000), ctx.selection.take(4_000), st?.pageCount?.toInt() ?: 1, st?.wordCount?.toLong() ?: 0L)
        val answer = StringBuilder()
        provider.stream(AgentPrompts.planSystem(commands), user, json = true, maxOutputTokens = 8192, temperature = 0.2)
            .collect { answer.append(it.text) }
        return AgentPrompts.parsePlan(answer.toString(), commands.map { it.id }.toSet())
    }

    /** Run a plan's steps in order as ONE undo step; a step the engine refuses is reported and the rest still run. */
    suspend fun agentApply(plan: AgentPlan): AgentRunResult = withContext(engineThread) {
        val s = session ?: return@withContext AgentRunResult(0, listOf("No document is open"))
        commandEpoch.incrementAndGet()
        val mark = s.undoMark()
        var applied = 0
        val errors = ArrayList<String>()
        for (step in plan.steps) {
            try { s.execute(step.command, step.params.toString()); applied++ }
            catch (e: Exception) { errors += "${agentLabel(step.command)}: ${e.message ?: "failed"}" }
        }
        runCatching { s.takeUiRequests() } // a bare command may ask for a dialog; an agent run never opens one
        s.mergeUndoSince(mark)
        refresh()
        AgentRunResult(applied, errors)
    }

    // ---- documents found on the device ----------------------------------------------------------
    private val _device = MutableStateFlow<List<DeviceDoc>>(emptyList())
    val device: StateFlow<List<DeviceDoc>> = _device
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning
    fun scanDevice() {
        if (_scanning.value) return
        _scanning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try { _device.value = DeviceDocs.scan(getApplication(), store.saveTree()) }
            catch (e: Exception) { say("Could not list documents: ${e.message}") }
            finally { _scanning.value = false }
        }
    }

    /** All engine calls that change state run on one thread, so typed characters keep their order. */
    private val engineThread: CoroutineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "engine") }.asCoroutineDispatcher()

    private var session: MobileSession? = null
    private var sourceUri: Uri? = null
    private var sourceName: String = "Untitled.docx"
    private var ribbon: RibbonModel? = null
    private var watched: List<String> = emptyList()
    private var autosaveJob: Job? = null
    private var closeAfterSave = false
    /** A recovered document stays "unsaved" until the user saves it, even though the engine sees it as clean. */
    private var unsavedRecovered = false

    private val _recovery = MutableStateFlow(store.recovery())
    val recovery: StateFlow<Recovery?> = _recovery

    private val _ui = MutableStateFlow(EditorUiState())
    val ui: StateFlow<EditorUiState> = _ui

    private val pageCache = object : LruCache<String, Bitmap>(6) {}

    // ---- documents ---------------------------------------------------------------------------

    fun newDocument(template: String = "blank") = launchEngine {
        InktypeApp.fontsReady?.join()
        install(if (template == "blank") MobileSession.newBlank() else MobileSession.fromTemplate(template), null, "Untitled.docx")
    }

    private var pendingOpen: Pair<Uri, ByteArray>? = null
    val pendingPasswordUri: Uri? get() = pendingOpen?.first

    fun openDocument(uri: Uri, password: String? = null) = launchEngine {
        try {
            InktypeApp.fontsReady?.join()
            val name = store.displayName(uri)
            val bytes = pendingOpen?.takeIf { it.first == uri }?.second ?: store.read(uri)
            val s = MobileSession.open(name, bytes, password)
            pendingOpen = null
            store.remember(uri, name, "Opened"); reloadRecents()
            install(s, uri, name)
        } catch (e: com.willkez.inktype.bridge.BridgeException.PasswordRequired) {
            pendingOpen = uri to store.read(uri)
            _ui.update { it.copy(needsPassword = true) }
        } catch (e: Exception) {
            say("Could not open: ${e.message}")
        }
    }

    /** Close button / back: ask first when there is anything unsaved. */
    fun requestClose() {
        val dirty = _ui.value.state?.dirty == true || unsavedRecovered
        if (dirty) _ui.update { it.copy(closePrompt = true) } else closeDocument(save = false)
    }

    fun cancelClose() { closeAfterSave = false; _ui.update { it.copy(closePrompt = false) } }

    fun discardAndClose() = closeDocument(save = false)

    /** Save, then close. A document without a file asks for a location first (`pickLocation`). */
    fun saveThenClose(pickLocation: () -> Unit) {
        _ui.update { it.copy(closePrompt = false) }
        if (sourceUri != null) {
            launchEngine {
                val s = session ?: return@launchEngine
                val uri = sourceUri ?: return@launchEngine
                store.write(uri, s.save(sourceName))
                withContext(Dispatchers.Main) { closeDocument(save = false) }
            }
        } else { closeAfterSave = true; pickLocation() }
    }

    fun closeDocument(save: Boolean = true) {
        if (save) saveIfDirty()
        autosaveJob?.cancel(); store.clearRecovery(); _recovery.value = null
        unsavedRecovered = false; closeAfterSave = false
        session = null; sourceUri = null; pageCache.evictAll()
        _ui.value = EditorUiState()
    }

    // ---- autosave / recovery ------------------------------------------------------------------

    /** Debounced: a few seconds after the last edit the document is copied to private storage. */
    private fun scheduleAutosave() {
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch(engineThread) { delay(2500); autosaveNow() }
    }

    /** `export` leaves the document's saved/clean state alone, so this never hides a pending change. */
    fun autosaveNow() {
        val s = session ?: return
        if (_ui.value.state?.dirty != true && !unsavedRecovered) return
        runCatching {
            store.writeRecovery(s.export(sourceName.substringBeforeLast('.', sourceName) + ".docx"), sourceName, sourceUri?.toString())
            _recovery.value = store.recovery()
        }
    }

    fun recoverDocument() = launchEngine {
        val r = store.recovery() ?: return@launchEngine
        val bytes = store.recoveryBytes() ?: return@launchEngine
        InktypeApp.fontsReady?.join()
        val s = MobileSession.open(r.name.substringBeforeLast('.', r.name) + ".docx", bytes, null)
        withContext(Dispatchers.Main) {
            install(s, r.sourceUri?.let(Uri::parse), r.name)
            unsavedRecovered = true
            say("Recovered your unsaved work")
        }
    }

    fun discardRecovery() { store.clearRecovery(); _recovery.value = null }

    private fun install(s: MobileSession, uri: Uri?, name: String) {
        session = s; sourceUri = uri; sourceName = name; pageCache.evictAll(); unsavedRecovered = false; closeAfterSave = false
        _ui.update { EditorUiState(open = true, tab = it.tab, ribbonExpanded = it.ribbonExpanded, showRuler = it.showRuler, zoom = 1f) }
        if (ribbon == null) ribbon = runCatching { RibbonModel.parse(s.commandsJson(), runCatching { s.ribbonCatalog() }.getOrDefault(emptyList())) }.getOrNull()
        watched = ribbon?.watchedIds(_ui.value.tab).orEmpty()
        refresh()
        loadStyles()
        launchEngine { saveThumbnail() }
    }

    /** Save in place when the file came from a writable URI; otherwise the UI asks for a location. */
    fun save(onNeedsLocation: () -> Unit) {
        val uri = sourceUri ?: return onNeedsLocation()
        launchEngine {
            try {
                store.write(uri, session!!.save(sourceName)); refresh()
                markSaved()
                store.remember(uri, sourceName, "Saved"); reloadRecents()
                say("Saved")
            } catch (e: Exception) {
                // The original could not be rewritten in place (a read-only or provider-owned file): keep the work in the save folder.
                val tree = store.saveTree()
                if (tree != null) {
                    val ext = sourceName.substringAfterLast('.', "docx").lowercase().let { if (it in setOf("docx", "odt")) it else "docx" }
                    saveToFolder(tree, ext, copyOnly = false)
                    say("Could not write the original file; saved a copy in your save folder")
                } else say("Save failed: ${e.message}")
            }
        }
    }

    /** New file in the permanent folder: `name.ext`, or `name(1).ext` when that exists. */
    fun saveToFolder(tree: Uri, format: String, copyOnly: Boolean) = launchEngine {
        val wanted = suggestedName(format)
        val uri = try { store.createUnique(tree, wanted, DocumentStore.mimeFor(format)) }
        catch (e: Exception) { say("Cannot write to the save folder: ${e.message}"); return@launchEngine }
        saveAs(uri, format, copyOnly)
    }

    /** Called when the activity stops, so leaving the app never loses typing. */
    fun saveIfDirty() {
        val s = session ?: return
        val uri = sourceUri ?: return
        runCatching { if (s.state().dirty) { store.write(uri, s.save(sourceName)); saveThumbnail() } }
    }

    fun saveAs(uri: Uri, asFormat: String? = null, copyOnly: Boolean = false) = launchEngine {
        try {
            val name = store.displayName(uri).let { n -> if (asFormat != null && !n.endsWith(".$asFormat", true)) "$n.$asFormat" else n }
            val s = session ?: return@launchEngine
            val bytes = if (copyOnly) s.export(name) else s.save(name)
            store.write(uri, bytes)
            if (!copyOnly) { sourceUri = uri.also { sourceName = name }; markSaved() }
            store.remember(uri, name, if (copyOnly) "Exported" else "Saved"); reloadRecents()
            refresh(); say(if (copyOnly) "Exported $name" else "Saved $name")
        } catch (e: Exception) { say("Save failed: ${e.message}") }
    }

    /** Export to a temporary file and hand it to [onFile] (main thread) for sharing. */
    fun shareFile(format: String, onFile: (java.io.File) -> Unit) = launchEngine {
        try {
            val s = session ?: return@launchEngine
            val name = suggestedName(format)
            val dir = java.io.File(getApplication<Application>().cacheDir, "share").apply { mkdirs() }
            val file = java.io.File(dir, name)
            file.writeBytes(s.export(name))
            withContext(Dispatchers.Main) { onFile(file) }
        } catch (e: Exception) { say("Could not prepare the file: ${e.message}") }
    }

    // ---- fonts -----------------------------------------------------------------------------------------
    fun recentFonts(): List<String> = store.recentFonts()
    fun useFont(name: String) = store.rememberFont(name)
    @Volatile private var fontGen = 0
    /** Fonts were added: drop the drawn pages so text in a newly available font is drawn with it. */
    fun fontsChanged() { fontGen++; pageCache.evictAll(); _ui.update { it.copy(fontGen = fontGen) } }

    /** A small picture of page 1 for the home screen's recent list. */
    private fun saveThumbnail() {
        val s = session ?: return
        val key = sourceUri?.toString() ?: return
        runCatching {
            val img = s.renderPage(0u, 0.3f)
            val bmp = Bitmap.createBitmap(img.width.toInt(), img.height.toInt(), Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(img.rgba))
            store.writeThumbnail(key, bmp)
        }
    }

    fun thumbnail(uri: String): Bitmap? = store.thumbnail(uri)

    private fun markSaved() {
        saveThumbnail()
        unsavedRecovered = false; store.clearRecovery(); _recovery.value = null
        if (closeAfterSave) { closeAfterSave = false; viewModelScope.launch(Dispatchers.Main) { closeDocument(save = false) } }
    }

    fun suggestedName(ext: String) = sourceName.substringBeforeLast('.') + "." + ext

    // ---- commands ----------------------------------------------------------------------------

    /** Run an engine command; a disabled command or bad parameter becomes a short message, never a crash. */
    fun run(command: String, params: Map<String, Any?> = emptyMap(), then: ((String) -> Unit)? = null) =
        runJson(command, if (params.isEmpty()) "" else JSONObject(params).toString(), then = then)

    fun runJson(command: String, json: String, refreshAfter: Boolean = true, then: ((String) -> Unit)? = null) = launchEngine {
        val s = session ?: return@launchEngine
        try {
            val out = s.execute(command, json)
            // Commands run with nothing to go on only *ask* for a dialog; take those requests so the buttons do something.
            val requests = runCatching { s.takeUiRequests() }.getOrDefault(emptyList())
            if (refreshAfter) { refresh(); handleUiRequests(requests) }
            if (command.startsWith("styles.")) loadStyles()
            then?.let { withContext(Dispatchers.Main) { it(out) } }
        } catch (e: Exception) { refresh(); say(e.message ?: "Command failed") }
    }

    /** Actions only the activity can do (file pickers, save, close), set by MainActivity. */
    var hostRequest: (String) -> Unit = {}

    /** The engine's `{"open": …}` requests: each opens the sheet or panel that asks for the missing input. */
    private fun handleUiRequests(raw: List<String>) {
        for (r in raw) {
            val o = runCatching { JSONObject(r) }.getOrNull() ?: continue
            val panel = when (o.optString("open")) {
                "goto" -> "goto"
                "pageSetup" -> "pageSetup"
                "paragraph" -> "paragraph"
                "insertChart" -> "chart"
                "icons" -> "icons"
                "options" -> "options"
                "font" -> "format"
                "find" -> "find"
                "zoom" -> "zoom"
                "manageStyles" -> "styles"
                "link" -> "link"
                else -> null
            }
            if (panel != null) openPanel(panel)
            if (o.optString("focus") == "navSearch") openPanel("nav")
            val host = when {
                o.optBoolean("close") -> "close"
                o.optString("open") in setOf("insertPicture", "openFile", "saveAs", "exportPdf", "print", "exportPng") -> o.optString("open")
                else -> null
            }
            if (host != null) viewModelScope.launch(Dispatchers.Main) { hostRequest(host) }
        }
    }

    /** Read-only call for a panel: no refresh, result delivered on the main thread. */
    fun query(command: String, json: String = "", onResult: (String) -> Unit) = runJson(command, json, refreshAfter = false, then = onResult)

    fun clipboardText(onResult: (String) -> Unit) = launchEngine {
        val t = session?.clipboardText().orEmpty()
        withContext(Dispatchers.Main) { onResult(t) }
    }

    /** A ribbon command: ask for its inputs first when it has required ones. */
    fun exec(cmd: Cmd) {
        if (cmd.needsInput) { _ui.update { it.copy(dialogCmd = cmd, panels = it.panels.filter { p -> p != "form" } + "form") }; return }
        runJson(cmd.id, "") { out -> showResult(cmd, out) }
    }

    fun submit(cmd: Cmd, json: String) {
        dismissDialog()
        runJson(cmd.id, json) { out -> showResult(cmd, out) }
    }

    private fun showResult(cmd: Cmd, out: String) {
        val quiet = cmd.mutates || out.length < 3 || cmd.id.startsWith("view.") || cmd.id.startsWith("caret.") ||
            cmd.id.startsWith("select.") || cmd.id.endsWith("Pane")
        if (!quiet) _ui.update { it.copy(result = cmd.label to prettyJson(out)) }
    }

    private fun prettyJson(t: String): String = runCatching { JSONObject(t).toString(2) }.recoverCatching { JSONArray(t).toString(2) }.getOrDefault(t)

    private fun loadStyles() = launchEngine {
        val out = runCatching { session?.execute("styles.list", "") }.getOrNull() ?: return@launchEngine
        runCatching {
            val a = JSONArray(out)
            val all = (0 until a.length()).map { a.getJSONObject(it) }
            val quick = all.filter { it.optBoolean("quick") }.map { it.getString("name") }
            val tables = all.filter { it.optString("kind").equals("table", ignoreCase = true) && !it.optBoolean("hidden") }.map { it.getString("name") }
            _ui.update { it.copy(styles = quick, tableStyles = tables) }
        }
    }

    // ---- typing and deleting ---------------------------------------------------------------------
    // Keystrokes (and a held Backspace) can arrive faster than the engine lays pages out. They are queued,
    // and everything waiting is applied in one go with a single refresh, so the caret keeps up with the keyboard.
    // Any other command bumps `commandEpoch`; edits made before it still run before it, and edits made after it run after.

    private sealed interface Edit {
        class Insert(val text: String) : Edit
        data object Back : Edit
        data object Forward : Edit
    }
    private class Queued(val edit: Edit, val epoch: Int)
    private val pendingEdits = java.util.concurrent.ConcurrentLinkedQueue<Queued>()
    private val draining = java.util.concurrent.atomic.AtomicBoolean(false)
    private val commandEpoch = java.util.concurrent.atomic.AtomicInteger(0)

    private fun enqueue(e: Edit) {
        lastEditMs = System.currentTimeMillis()
        pendingEdits.add(Queued(e, commandEpoch.get()))
        drainEdits()
    }

    private fun drainEdits() {
        if (!draining.compareAndSet(false, true)) return // a drain is already scheduled; it will see this edit
        launchEngine(bumpEpoch = false) {
            try {
                val s = session
                val epoch = pendingEdits.peek()?.epoch
                if (s == null || epoch == null) { pendingEdits.clear(); return@launchEngine }
                val batch = ArrayList<Edit>()
                while (pendingEdits.peek()?.epoch == epoch) batch.add(pendingEdits.poll()!!.edit)
                var i = 0
                try {
                    while (i < batch.size) {
                        when (val e = batch[i]) {
                            is Edit.Insert -> {
                                val sb = StringBuilder()
                                while (i < batch.size && batch[i] is Edit.Insert) { sb.append((batch[i] as Edit.Insert).text); i++ }
                                insertRaw(s, sb.toString())
                            }
                            Edit.Back -> { var n = 0; while (i < batch.size && batch[i] === Edit.Back) { n++; i++ }; repeat(n) { s.execute("text.backspace", "") } }
                            Edit.Forward -> { var n = 0; while (i < batch.size && batch[i] === Edit.Forward) { n++; i++ }; repeat(n) { s.execute("text.delete", "") } }
                        }
                    }
                } catch (e: Exception) { say(e.message ?: "Edit failed") }
                refreshTyping()
            } finally {
                draining.set(false)
            }
            // Edits that arrived after the last look at the queue (or after another command) get their own pass.
            if (pendingEdits.isNotEmpty()) drainEdits()
        }
    }

    /** Line breaks are real paragraph breaks (Enter); the rest is plain typing. */
    private fun insertRaw(s: MobileSession, text: String) {
        text.split('\n').forEachIndexed { i, part ->
            if (i > 0) s.execute("text.newParagraph", "")
            if (part.isNotEmpty()) s.execute("text.insert", JSONObject(mapOf("text" to part)).toString())
        }
    }

    fun typeText(text: String) {
        if (_ui.value.issue != null) dismissIssue()
        enqueue(Edit.Insert(text))
    }

    fun backspace(count: Int = 1) = repeat(count) { enqueue(Edit.Back) }
    fun deleteForward(count: Int = 1) = repeat(count) { enqueue(Edit.Forward) }
    fun undo() = launchEngine { session?.undo(); refresh() }
    fun redo() = launchEngine { session?.redo(); refresh() }

    fun copy(cut: Boolean, toClipboard: (String) -> Unit) = launchEngine {
        val s = session ?: return@launchEngine
        try {
            s.execute(if (cut) "edit.cut" else "edit.copy", "")
            val text = s.clipboardText()
            withContext(Dispatchers.Main) { toClipboard(text) }
            if (cut) refresh() else refreshSelection() // a copy changes nothing in the document
        } catch (e: Exception) { say(e.message ?: "Copy failed") }
    }

    fun paste(systemText: String) = launchEngine {
        try { session?.paste(systemText); refresh() } catch (e: Exception) { say(e.message ?: "Paste failed") }
    }

    /** Rich paste: the engine reads the HTML; if it cannot, the plain text still goes in. */
    fun pasteHtml(html: String, text: String) = launchEngine {
        val s = session ?: return@launchEngine
        try {
            // Our own copies come back as plain text identical to the engine clipboard: those keep their exact formatting instead.
            if (text.isNotEmpty() && s.clipboardText() == text) s.paste(text)
            else s.execute("edit.paste", JSONObject().put("html", html).toString())
            refresh()
        } catch (e: Exception) {
            try { s.paste(text); refresh() } catch (e2: Exception) { refresh(); say(e2.message ?: "Paste failed") }
        }
    }

    /** Paste Keep Text Only (`text`) or Merge Formatting (`merge`) from the system clipboard. */
    fun pasteVia(mode: String, text: String, html: String?) = launchEngine {
        val s = session ?: return@launchEngine
        if (text.isEmpty() && html.isNullOrBlank()) { say("The clipboard is empty"); return@launchEngine }
        try {
            val own = text.isNotEmpty() && s.clipboardText() == text // copied inside InkType: the engine already holds it
            val params = JSONObject()
            if (!own) {
                if (mode == "merge" && !html.isNullOrBlank()) params.put("html", html) else params.put("text", text)
            }
            s.execute(if (mode == "text") "edit.pasteText" else "edit.pasteMerge", params.toString())
            refresh()
        } catch (e: Exception) { refresh(); say(e.message ?: "Paste failed") }
    }

    fun insertPicture(bytes: ByteArray) = launchEngine {
        try {
            // 4.5 inches wide is a comfortable default on A4/Letter with normal margins.
            session?.insertPicture(bytes, 324f, null); refresh()
        } catch (e: Exception) { say("Could not insert picture: ${e.message}") }
    }

    // ---- pointer input (page points) ---------------------------------------------------------

    /** Commit a drag on the selection handles: size always, position too for floating objects. */
    /**
     * A finished drag of an object's frame. Pictures and shapes take `arrange.bounds`; charts and SmartArt
     * refuse it (they can't be moved yet) but are laid out again at a new size by `picture.size`, so that
     * is the fallback. Either way the frame is refreshed from the engine afterwards.
     */
    fun resizeObject(page: Int, x: Float, y: Float, w: Float, h: Float, move: Boolean) = launchEngine {
        val s = session ?: return@launchEngine
        val bounds = JSONObject().put("width", w.toDouble()).put("height", h.toDouble())
        if (move) bounds.put("x", x.toDouble()).put("y", y.toDouble()).put("page", page)
        val first = runCatching { s.execute("arrange.bounds", bounds.toString()) }.exceptionOrNull()
        if (first != null) {
            val size = JSONObject().put("width", w.toDouble()).put("height", h.toDouble()).put("lockAspect", false)
            val second = runCatching { s.execute("picture.size", size.toString()) }.exceptionOrNull()
            if (second != null) say(first.message ?: "Could not resize that object")
        }
        refresh()
    }

    /** Ruler drags: any of the three indents (points), or a tab stop moved / added / cleared. */
    fun setIndents(left: Float?, right: Float?, first: Float?) =
        run("para.indents", buildMap<String, Any> { left?.let { put("left", it) }; right?.let { put("right", it) }; first?.let { put("firstLine", it) } })

    fun setTabStop(clear: Float?, pos: Float?, kind: String) = run("para.tabs", buildMap<String, Any> {
        clear?.let { put("clear", listOf(it)) }
        pos?.let { put("set", listOf(mapOf("pos" to it, "align" to kind))) }
    })

    /** One finished drag of a table border (page points): a column or row border, or the corner handle. */
    fun dragTableBorder(page: Int, x: Float, y: Float, toX: Float, toY: Float) =
        run("table.resizeDrag", mapOf("page" to page, "x" to x, "y" to y, "toX" to toX, "toY" to toY))

    fun moveObject(page: Int, x: Float, y: Float) = run("arrange.bounds", mapOf("x" to x, "y" to y, "page" to page))

    fun tap(page: Int, x: Float, y: Float) = launchEngine {
        val s = session ?: return@launchEngine
        s.tap(page.toUInt(), x, y, false)
        refresh()
        // Tapping a squiggled word offers its fixes; pictures and plain text don't.
        val issue = if (s.selectedObject() == null) runCatching { JSONObject(s.execute("review.suggestions", "")) }.getOrNull() else null
        if (issue != null) { runCatching { s.execute("select.word", "") }; refresh() }
        _ui.update { it.copy(issue = issue) }
    }

    /** Select a whole row, column or table from its on-page bar: put the caret in one of its cells, then select. */
    fun selectTablePart(page: Int, kind: String, x: Float, y: Float) = launchEngine {
        val s = session ?: return@launchEngine
        try {
            s.tap(page.toUInt(), x, y, false)
            s.execute(
                when (kind) { "row" -> "table.selectRow"; "column" -> "table.selectColumn"; else -> "table.selectTable" },
                "",
            )
        } catch (e: Exception) { say(e.message ?: "Could not select that part of the table") }
        refresh()
    }

    fun dismissIssue() = _ui.update { it.copy(issue = null) }

    /** Replace the selected issue with a suggestion, or ignore / learn the word. */
    fun fixIssue(command: String, params: Map<String, Any?> = emptyMap()) {
        dismissIssue()
        run(command, params)
    }

    fun selectWord(page: Int, x: Float, y: Float) = launchEngine { session?.selectWordAt(page.toUInt(), x, y); refreshSelection() }
    fun selectParagraph(page: Int, x: Float, y: Float) = launchEngine { session?.selectParagraphAt(page.toUInt(), x, y); refreshSelection() }

    private class DragSelection(val ap: Int, val ax: Float, val ay: Float, val bp: Int, val bx: Float, val by: Float)
    private val pendingSelection = java.util.concurrent.atomic.AtomicReference<DragSelection?>(null)
    private val selectionDraining = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Dragging a selection handle sends a position on every touch move, far faster than the engine can answer. Only the
     * newest position matters, so older ones that have not run yet are dropped: the highlight follows the finger
     * instead of trailing behind it.
     */
    fun selectBetween(ap: Int, ax: Float, ay: Float, bp: Int, bx: Float, by: Float) {
        pendingSelection.set(DragSelection(ap, ax, ay, bp, bx, by))
        if (!selectionDraining.compareAndSet(false, true)) return
        launchEngine(bumpEpoch = false) {
            try {
                while (true) {
                    val d = pendingSelection.getAndSet(null) ?: break
                    runCatching { session?.selectBetween(d.ap.toUInt(), d.ax, d.ay, d.bp.toUInt(), d.bx, d.by) }
                    refreshSelection()
                }
            } finally { selectionDraining.set(false) }
        }
    }

    // ---- UI state ----------------------------------------------------------------------------

    /** Tapping the open tab again collapses the ribbon, as in Word. */
    fun setTab(t: String) {
        _ui.update { it.copy(tab = t, ribbonExpanded = if (it.tab == t) !it.ribbonExpanded else true) }
        watched = ribbon?.watchedIds(t).orEmpty()
        launchEngine { refresh() }
    }
    fun toggleRuler() { _ui.update { it.copy(showRuler = !it.showRuler) }; launchEngine { refresh() } }
    fun setDrawTool(t: String?) {
        _ui.update { it.copy(drawTool = t, lassoCount = 0) }
        if (t != "lasso") tryRun("draw.lasso", mapOf("clear" to true))
    }
    fun setDrawColor(hex: String) = _ui.update { it.copy(drawColor = hex) }
    fun setDrawWidth(w: Float) = _ui.update { it.copy(drawWidth = w) }
    fun toggleStylusOnly() = _ui.update { it.copy(stylusOnly = !it.stylusOnly) }

    /** A command whose failure doesn't matter to the user (erasing where there is no ink). */
    fun tryRun(command: String, params: Map<String, Any?>) = launchEngine {
        runCatching { session?.execute(command, JSONObject(params).toString()); refresh() }
    }

    /** One finished ink stroke, in page points. */
    fun drawStroke(page: Int, points: List<Pair<Float, Float>>, tool: String, colorHex: String, widthPt: Float) =
        run("draw.stroke", mapOf("page" to page, "points" to points.map { listOf(it.first, it.second) }, "tool" to tool, "color" to colorHex, "width" to widthPt))

    fun eraseInk(page: Int, x: Float, y: Float) = tryRun("draw.erase", mapOf("page" to page, "x" to x, "y" to y))

    fun lassoInk(page: Int, points: List<Pair<Float, Float>>) =
        runJson("draw.lasso", JSONObject(mapOf("page" to page, "points" to points.map { listOf(it.first, it.second) })).toString()) { out ->
            val n = runCatching { JSONObject(out).optJSONArray("selected")?.length() ?: JSONObject(out).optInt("count") }.getOrDefault(0)
            _ui.update { it.copy(lassoCount = n) }
        }

    fun lassoDelete() { run("draw.lassoDelete"); _ui.update { it.copy(lassoCount = 0) } }
    fun lassoClear() { tryRun("draw.lasso", mapOf("clear" to true)); _ui.update { it.copy(lassoCount = 0) } }

    // ---- Navigation pane data -------------------------------------------------------------------

    fun loadHeadings(onResult: (List<HeadingItem>) -> Unit) = launchEngine {
        val h = runCatching { session?.headings() }.getOrNull().orEmpty()
        withContext(Dispatchers.Main) { onResult(h) }
    }

    fun searchText(query: String, matchCase: Boolean, wholeWord: Boolean, onResult: (List<SearchHit>) -> Unit) = launchEngine {
        val hits = runCatching { session?.searchText(query, matchCase, wholeWord, 300u) }.getOrNull().orEmpty()
        withContext(Dispatchers.Main) { onResult(hits) }
    }

    /** Select from `start` to `end` (both `Pos` JSON); the page scrolls to the caret by itself. */
    fun jumpTo(start: String, end: String = start) =
        runJson("select.range", JSONObject().put("anchor", JSONObject(start)).put("focus", JSONObject(end)).toString())

    fun goToPage(i: Int) = _ui.update { it.copy(scrollToPage = i, scrollTick = it.scrollTick + 1) }

    fun toggleRibbon() = _ui.update { it.copy(ribbonExpanded = !it.ribbonExpanded) }
    fun setZoom(z: Float) = _ui.update { it.copy(zoom = z.coerceIn(0.5f, 4f)) }
    fun openPanel(id: String) = _ui.update { it.copy(panels = it.panels.filter { p -> p != id } + id) }
    fun closePanel(id: String) = _ui.update { it.copy(panels = it.panels.filter { p -> p != id }, dialogCmd = if (id == "form") null else it.dialogCmd) }
    fun togglePanel(id: String) = if (id in _ui.value.panels) closePanel(id) else openPanel(id)
    fun showBackstage(show: Boolean) = _ui.update { it.copy(backstage = show) }
    fun dismissDialog() = _ui.update { it.copy(dialogCmd = null, panels = it.panels.filter { p -> p != "form" }) }
    fun dismissResult() = _ui.update { it.copy(result = null) }
    fun dismissMessage() = _ui.update { it.copy(message = null) }
    fun dismissPassword() = _ui.update { it.copy(needsPassword = false) }
    fun say(msg: String) = _ui.update { it.copy(message = msg) }

    // ---- rendering ---------------------------------------------------------------------------

    /** Rasterise a page off the UI thread; results are cached per (revision, page, scale). */
    suspend fun render(page: Int, scale: Float): Bitmap? = withContext(Dispatchers.Default) {
        val s = session ?: return@withContext null
        val rev = _ui.value.state?.revision ?: 0uL
        val key = "$rev:$fontGen:${_ui.value.state?.showMarks}:$page:${(scale * 100).toInt()}"
        pageCache.get(key)?.let { return@withContext it }
        // The engine is locked while it draws, so renders run one at a time; a render that waited its turn behind
        // newer keystrokes is skipped instead of holding the engine for a picture nobody will see.
        renderLock.withLock {
            pageCache.get(key)?.let { return@withLock it }
            if (isTyping() && (_ui.value.state?.revision ?: 0uL) != rev) return@withLock null
            runCatching {
                val img = s.renderPage(page.toUInt(), scale)
                val bmp = Bitmap.createBitmap(img.width.toInt(), img.height.toInt(), Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(img.rgba))
                pageCache.put(key, bmp); bmp
            }.getOrNull()
        }
    }
    private val renderLock = kotlinx.coroutines.sync.Mutex()

    // ---- internals ---------------------------------------------------------------------------

    /** Every engine call goes through here: a failure becomes a message, never a crash. */
    private fun launchEngine(bumpEpoch: Boolean = true, block: suspend () -> Unit) {
        if (bumpEpoch) commandEpoch.incrementAndGet()
        viewModelScope.launch(engineThread) {
            try {
                block()
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching { refresh() }
                say(e.message ?: "Something went wrong")
            }
        }
    }

    // ---- cheap updates while typing and selecting --------------------------------------------------------
    // A keystroke only changes the page list, the caret and the selection. Everything else the full refresh computes
    // (which commands are enabled, the ruler, object and table geometry) is rebuilt once typing pauses, so the work
    // between a key press and the caret moving stays small.

    @Volatile private var lastEditMs = 0L
    /** True while keystrokes are arriving: the canvas then draws cheaply and leaves the other pages for later. */
    fun isTyping(): Boolean = System.currentTimeMillis() - lastEditMs < 350

    private var fullRefreshJob: Job? = null
    private fun scheduleFullRefresh() {
        fullRefreshJob?.cancel()
        fullRefreshJob = viewModelScope.launch(engineThread) { delay(350); refresh() }
    }

    private fun refreshTyping() {
        val s = session ?: return
        val st = s.state()
        if (st.dirty) scheduleAutosave()
        _ui.update { it.copy(pages = s.pages(), state = st, caret = s.caret(), selection = s.selectionRects()) }
        scheduleFullRefresh()
    }

    /** After a selection change that touches no text: the state, the caret and the highlight. */
    private fun refreshSelection() {
        val s = session ?: return
        _ui.update { it.copy(state = s.state(), caret = s.caret(), selection = s.selectionRects()) }
    }

    private fun refresh() {
        val s = session ?: return
        val st = s.state()
        if (st.dirty) scheduleAutosave()
        val en = if (watched.isEmpty()) emptySet() else s.enabledAmong(watched).toSet()
        _ui.update { it.copy(pages = s.pages(), state = st, caret = s.caret(), selection = s.selectionRects(), obj = s.selectedObject(), tableGeos = if (st.inTable) s.tableGeometry() else emptyList(), ruler = if (it.showRuler) s.rulerInfo() else null, ribbon = ribbon, enabled = en, watched = watched.toSet()) }
    }
}
