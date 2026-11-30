package com.willkez.inktype.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a request in the dock goes. Auto reads the request and picks. */
enum class AiMode(val label: String, val hint: String) {
    Auto("Auto", "decides for you"),
    Ask("Ask", "answer in a card you can use"),
    Write("Write", "writes straight on the page"),
    Format("Format", "changes the document with ribbon commands"),
}

/** Reads a request and says where it belongs. Questions and "show me" requests become cards; formatting words become commands. */
object AiRouter {
    private val question = Regex("^(what|why|how|who|when|where|which|is|are|can|could|does|do|should|explain|tell me|summari[sz]e|list|find|count|compare|suggest|give me|show me|check|review)\\b")
    private val formatting = Regex(
        "\\b(border|bold|italic|underline|strikethrough|font|font size|colou?r|heading|style|theme|margin|margins|column|columns|align|centre|center|spacing|indent|highlight|numbering|bullets?|header|footer|watermark|orientation|landscape|portrait|page number|page break|table of contents|caption|line spacing|hyphenat|track changes|shade|shading|resize|rotate|wrap)\\b",
    )

    fun route(text: String): AiMode {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return AiMode.Ask
        if (t.endsWith("?") || question.containsMatchIn(t)) return AiMode.Ask
        if (formatting.containsMatchIn(t)) return AiMode.Format
        return AiMode.Write
    }
}

/** What the dock knows about the moment, so its suggestions fit it. */
data class AiSituation(val hasSelection: Boolean, val inTable: Boolean, val emptyDoc: Boolean, val hasObject: Boolean)

sealed interface Suggestion {
    val label: String
    data class Task(val task: TextTask) : Suggestion { override val label get() = task.label }
    data class Ask(override val label: String, val prompt: String) : Suggestion
    data class Write(override val label: String, val prompt: String) : Suggestion
    data class Format(override val label: String, val prompt: String) : Suggestion
    data class FixDocument(override val label: String = "Fix spelling & grammar") : Suggestion
}

/** Suggestions that follow what you are doing: a selection, a table, a picture, or a blank page. */
object AiSuggestions {
    fun forSituation(s: AiSituation): List<Suggestion> = buildList {
        if (s.hasSelection) {
            listOf(TextTask.Rewrite, TextTask.Fix, TextTask.Shorten, TextTask.Expand, TextTask.Formal, TextTask.Friendly, TextTask.Simplify, TextTask.Summarize, TextTask.TranslateEn, TextTask.TranslateAr)
                .forEach { add(Suggestion.Task(it)) }
        }
        if (s.inTable) {
            add(Suggestion.Ask("Summarize this table", "Summarize the table at the cursor in two or three sentences."))
            add(Suggestion.Format("Chart from this table", "Create a chart from the table at the cursor, using its header row as series names and its first column as categories."))
            add(Suggestion.Format("Style this table", "Give the table at the cursor a clean style with a shaded header row and light borders."))
            add(Suggestion.Format("Make columns equal", "Distribute the columns of the table at the cursor evenly."))
        }
        if (s.hasObject) {
            add(Suggestion.Format("Add a caption", "Add a caption below the selected object."))
            add(Suggestion.Format("Center it", "Center the selected object horizontally."))
            add(Suggestion.Format("Full width", "Make the selected object as wide as the text area, keeping its proportions."))
        }
        if (s.emptyDoc) {
            add(Suggestion.Write("Draft a cover letter", "Write a one-page cover letter for a junior developer job."))
            add(Suggestion.Write("Outline a report", "Write an outline for a report, with numbered headings."))
            add(Suggestion.Write("Meeting minutes", "Write a meeting-minutes template with a table for action items."))
        } else {
            add(Suggestion.Ask("Summarize the document", "Summarize the document in five bullet points."))
            add(Suggestion.FixDocument())
            add(Suggestion.Ask("Suggest improvements", "Suggest the three most valuable improvements to this document."))
            add(Suggestion.Format("Make headings consistent", "Apply Heading 1 and Heading 2 styles consistently to the section titles."))
            add(Suggestion.Format("Add a table of contents", "Insert a table of contents at the start of the document."))
            add(Suggestion.Ask("Check the tone", "Describe the tone of this document and say where it is inconsistent."))
        }
    }
}

sealed interface ThreadItem { val id: Long }
data class UserItem(override val id: Long, val text: String, val mode: AiMode) : ThreadItem

/** An answer you can use: insert it, replace the selection, copy it, or refine it. */
data class AnswerItem(
    override val id: Long, val question: String, val text: String, val streaming: Boolean, val error: String?,
) : ThreadItem

enum class PlanPhase { Planning, Ready, Applying, Applied, Undone, Failed }

/** A list of ribbon commands the model chose, to review, tick, apply and undo. */
data class PlanItem(
    override val id: Long, val request: String, val phase: PlanPhase,
    val plan: AgentPlan? = null, val picked: Set<Int> = emptySet(), val result: AgentRunResult? = null, val error: String? = null,
) : ThreadItem

/**
 * The conversation in the dock. Answers arrive as cards and are only put on the page when the user chooses where;
 * follow-ups see the last few turns, so "make it shorter" and "now in a table" mean what they should.
 */
class AiThread(
    private val ai: AiAssistant,
    private val scope: CoroutineScope,
    private val planFn: suspend (String) -> AgentPlan,
    private val applyFn: suspend (AgentPlan) -> AgentRunResult,
) {
    private val _items = MutableStateFlow<List<ThreadItem>>(emptyList())
    val items: StateFlow<List<ThreadItem>> = _items
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private var nextId = 1L
    private var job: Job? = null

    private fun add(vararg i: ThreadItem) = _items.update { it + i }
    private inline fun <reified T : ThreadItem> change(id: Long, f: (T) -> T) =
        _items.update { list -> list.map { if (it.id == id && it is T) f(it) else it } }

    /** The last few finished exchanges, for follow-up questions. */
    private fun history(): List<Pair<String, String>> {
        val list = _items.value
        val pairs = ArrayList<Pair<String, String>>()
        for (i in 0 until list.size - 1) {
            val q = list[i] as? UserItem ?: continue
            val a = list[i + 1] as? AnswerItem ?: continue
            if (a.text.isNotBlank() && !a.streaming) pairs += q.text.take(600) to a.text.take(1200)
        }
        return pairs.takeLast(3)
    }

    fun noteWrite(text: String) = add(UserItem(nextId++, text, AiMode.Write))

    /** An answer card. [shown] is what the conversation displays (a quick action's name, say); [question] is what the model gets. */
    fun ask(question: String, ctx: AiContext, previous: String? = null, shown: String = question) {
        val provider = ai.providerOrNull()
        val q = nextId++
        val a = nextId++
        if (provider == null) {
            add(UserItem(q, shown, AiMode.Ask), AnswerItem(a, question, "", false, "Set up an AI provider first: tap the gear above."))
            return
        }
        val hist = history()
        add(UserItem(q, shown, AiMode.Ask), AnswerItem(a, question, "", true, null))
        job?.cancel()
        _busy.value = true
        job = scope.launch {
            val text = StringBuilder()
            var error: String? = null
            try {
                provider.stream(AiPrompts.chatSystem, AiPrompts.chatUser(question, ctx, hist, previous), json = false, maxOutputTokens = 4096, temperature = 0.4).collect { chunk ->
                    text.append(chunk.text)
                    change<AnswerItem>(a) { it.copy(text = text.toString()) }
                }
            } catch (e: CancellationException) {
                // Stop pressed: the card keeps what arrived.
            } catch (e: Exception) {
                error = e.message ?: "The request failed."
            } finally {
                withContext(NonCancellable) {
                    change<AnswerItem>(a) { it.copy(text = text.toString(), streaming = false, error = error) }
                    _busy.value = false
                }
            }
        }
    }

    // ---- ribbon commands the model chose ---------------------------------------------------------------

    fun format(request: String) {
        val u = nextId++
        val p = nextId++
        add(UserItem(u, request, AiMode.Format), PlanItem(p, request, PlanPhase.Planning))
        job?.cancel()
        _busy.value = true
        job = scope.launch {
            try {
                val plan = planFn(request)
                change<PlanItem>(p) { it.copy(phase = PlanPhase.Ready, plan = plan, picked = plan.steps.indices.toSet()) }
            } catch (e: CancellationException) {
                change<PlanItem>(p) { it.copy(phase = PlanPhase.Failed, error = "Stopped.") }
            } catch (e: Exception) {
                change<PlanItem>(p) { it.copy(phase = PlanPhase.Failed, error = e.message ?: "The request failed.") }
            } finally { _busy.value = false }
        }
    }

    fun toggleStep(id: Long, index: Int) = change<PlanItem>(id) { it.copy(picked = if (index in it.picked) it.picked - index else it.picked + index) }

    fun applyPlan(id: Long) {
        val item = _items.value.firstOrNull { it.id == id } as? PlanItem ?: return
        val plan = item.plan ?: return
        val chosen = AgentPlan(plan.summary, plan.steps.filterIndexed { i, _ -> i in item.picked })
        change<PlanItem>(id) { it.copy(phase = PlanPhase.Applying) }
        scope.launch {
            val result = applyFn(chosen)
            change<PlanItem>(id) { it.copy(phase = PlanPhase.Applied, result = result) }
        }
    }

    fun markUndone(id: Long) = change<PlanItem>(id) { it.copy(phase = PlanPhase.Undone) }

    // ---- housekeeping ----------------------------------------------------------------------------------

    fun stop() { job?.cancel() }
    fun dismiss(id: Long) = _items.update { l -> l.filter { it.id != id } }
    fun clear() { job?.cancel(); _busy.value = false; _items.value = emptyList() }
}
