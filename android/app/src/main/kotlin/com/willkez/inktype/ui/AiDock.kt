@file:OptIn(ExperimentalLayoutApi::class)

package com.willkez.inktype.ui

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willkez.inktype.ai.AiMode
import com.willkez.inktype.ai.AiPhase
import com.willkez.inktype.ai.AiRouter
import com.willkez.inktype.ai.AiSuggestions
import com.willkez.inktype.ai.AnswerItem
import com.willkez.inktype.ai.PlanItem
import com.willkez.inktype.ai.PlanPhase
import com.willkez.inktype.ai.Suggestion
import com.willkez.inktype.ai.UserItem
import com.willkez.inktype.editor.EditorUiState
import com.willkez.inktype.editor.EditorViewModel

/**
 * The AI dock. It sits below the page, not over it, so the document stays visible and usable while you work with the AI.
 *
 *  - Answers arrive as cards. Nothing touches the page until you pick where it goes: insert it, replace the selection,
 *    copy it, or refine it ("shorter", "formal", a translation) and carry on talking, since follow-ups remember the exchange.
 *  - Suggestions follow what you are doing: a selection, a table, a picture, or a blank page.
 *  - Three destinations, chosen for you in Auto: Ask (a card), Write (straight onto the page), Format (ribbon commands to review).
 *  - Speak your request with the mic; your recent prompts are one tap away.
 */
@Composable
fun AiDock(ui: EditorUiState, vm: EditorViewModel, modifier: Modifier = Modifier) {
    val ai = vm.ai
    val open by ai.dockOpen.collectAsState()
    if (!open) return
    val st by ai.state.collectAsState()
    val items by vm.thread.items.collectAsState()
    val threadBusy by vm.thread.busy.collectAsState()
    val cfg by ai.config.collectAsState()
    val recent by ai.recent.collectAsState()
    var mode by remember { mutableStateOf(AiMode.Auto) }
    var text by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(false) }
    var applyError by remember { mutableStateOf<String?>(null) }
    val hasSelection = ui.state?.hasSelection == true
    val busy = threadBusy || st.phase == AiPhase.Running || st.phase == AiPhase.Writing
    val list = rememberLazyListState()
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.45f
    val situation = remember(ui.state?.hasSelection, ui.state?.inTable, ui.state?.wordCount, ui.obj) { vm.aiSituation() }
    val suggestions = remember(situation) { AiSuggestions.forSituation(situation) }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val spoken = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) text = (text + " " + spoken).trim()
    }

    // Follow the newest card while an answer streams in.
    val tail = (items.lastOrNull() as? AnswerItem)?.text?.length ?: 0
    LaunchedEffect(items.size, tail, st.phase, st.written) { if (items.isNotEmpty()) list.scrollToItem(items.size) }

    fun send() {
        val q = text.trim()
        if (q.isEmpty() || busy) return
        if (!cfg.ready) { settings = true; return }
        ai.remember(q)
        when (if (mode == AiMode.Auto) AiRouter.route(q) else mode) {
            AiMode.Write -> { vm.thread.noteWrite(q); vm.aiAsk(q) }
            AiMode.Format -> vm.aiFormat(q)
            else -> vm.aiAskCard(q)
        }
        text = ""
    }

    fun run(s: Suggestion) {
        if (!cfg.ready) { settings = true; return }
        when (s) {
            is Suggestion.Task -> vm.aiTaskCard(s.task)
            is Suggestion.Ask -> vm.aiAskCard(s.prompt)
            is Suggestion.Write -> { vm.thread.noteWrite(s.prompt); vm.aiAsk(s.prompt) }
            is Suggestion.Format -> vm.aiFormat(s.prompt)
            is Suggestion.FixDocument -> vm.aiFixDocument()
        }
    }

    Surface(
        modifier.fillMaxWidth(), color = SurfaceWhite, contentColor = RibbonInk, shadowElevation = 14.dp,
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 2.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp), tint = PalettePurple)
                Text("AI", Modifier.padding(start = 6.dp), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    if (cfg.ready) "${cfg.info.label} · ${cfg.model}" else "Not connected",
                    Modifier.weight(1f).padding(start = 8.dp).clickable { settings = true },
                    fontSize = 11.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (items.isNotEmpty()) IconButton({ vm.thread.clear() }, Modifier.size(38.dp)) { Icon(Icons.Default.DeleteSweep, "Clear the conversation", Modifier.size(20.dp), tint = TextMuted) }
                IconButton({ settings = true }, Modifier.size(38.dp)) { Icon(Icons.Default.Settings, "AI settings", Modifier.size(20.dp), tint = TextMuted) }
                IconButton({ ai.closeDock() }, Modifier.size(38.dp)) { Icon(Icons.Default.ExpandMore, "Close the AI dock", Modifier.size(24.dp), tint = TextMuted) }
            }

            if (!cfg.ready) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = tint(PaletteAmber, 0.18f)), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Connect an AI provider", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("Gemini, Claude, OpenAI, OpenRouter, Groq or your own server. Your key stays on this device.", Modifier.padding(top = 2.dp), fontSize = 12.sp, color = TextMuted)
                        Button({ settings = true }, Modifier.padding(top = 8.dp), colors = ButtonDefaults.buttonColors(containerColor = WordBlue)) { Text("Set up") }
                    }
                }
            } else if (items.isEmpty() && st.phase == AiPhase.Idle) {
                Text(
                    "Ask a question, tell me what to write, or what to change. Answers come as cards you can insert, replace with, copy or refine.",
                    Modifier.padding(horizontal = 14.dp, vertical = 4.dp), fontSize = 12.sp, color = TextMuted,
                )
            }

            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = maxHeight), state = list,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    when (item) {
                        is UserItem -> UserBubble(item)
                        is AnswerItem -> AnswerCard(item, vm, hasSelection)
                        is PlanItem -> PlanCard(item, vm)
                    }
                }
                item(key = "live") {
                    when (st.phase) {
                        AiPhase.Running -> CardBox { RunningPane(st.title, st.streamed, ai::stop) }
                        AiPhase.Writing -> CardBox { RunningPane("Writing on the page…", "${st.written} characters so far", ai::stop) }
                        AiPhase.Review -> CardBox { ReviewPane(vm, st, applyError, { applyError = it }, { ai.reset() }) }
                        AiPhase.Written -> CardBox { WrittenPane(vm, st, onDone = { ai.reset() }) }
                        else -> {}
                    }
                }
            }
            st.error?.takeIf { st.phase == AiPhase.Idle }?.let { Text(it, Modifier.padding(horizontal = 14.dp, vertical = 2.dp), fontSize = 12.sp, color = Danger) }

            if (text.isBlank() && !busy) {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    items(suggestions) { s -> SuggestChip(s.label) { run(s) } }
                    items(recent.take(4)) { r -> SuggestChip("↺ " + r.take(26)) { text = r } }
                }
            }

            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AiMode.values().forEach { m -> ModeToggle(m.label, mode == m) { mode = m } }
                Spacer(Modifier.weight(1f))
                val target = if (mode == AiMode.Auto && text.isNotBlank()) AiRouter.route(text) else mode
                Text(
                    when { mode != AiMode.Auto -> mode.hint; text.isBlank() -> "Auto ${mode.hint}"; else -> "→ ${target.label}: ${target.hint}" },
                    fontSize = 10.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 190.dp),
                )
            }
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(
                    text, { text = it }, Modifier.weight(1f), maxLines = 4, shape = RoundedCornerShape(24.dp),
                    placeholder = {
                        Text(
                            when { hasSelection -> "Ask about the selection…"; situation.inTable -> "Ask about this table…"; else -> "Ask, or tell the AI what to do…" },
                            fontSize = 14.sp,
                        )
                    },
                )
                IconButton({
                    runCatching {
                        speech.launch(
                            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Tell the AI what to do"),
                        )
                    }.onFailure { vm.say("Voice input is not available on this device.") }
                }) { Icon(Icons.Default.Mic, "Speak your request", tint = TextMuted) }
                if (busy) {
                    FilledIconButton({ vm.thread.stop(); ai.stop() }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = Danger)) { Icon(Icons.Default.Stop, "Stop") }
                } else {
                    FilledIconButton({ send() }, enabled = text.isNotBlank(), colors = IconButtonDefaults.filledIconButtonColors(containerColor = WordBlue)) { Icon(Icons.Default.ArrowUpward, "Send") }
                }
            }
        }
    }
    if (settings) AiSettingsSheet(ai) { settings = false }
}

// ---- small parts ------------------------------------------------------------------------------------------

@Composable
private fun SuggestChip(label: String, onClick: () -> Unit) {
    Surface(
        Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(16.dp),
        color = tint(PalettePurple, 0.10f), border = androidx.compose.foundation.BorderStroke(1.dp, tint(PalettePurple, 0.30f)),
    ) { Text(label, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 12.sp, maxLines = 1, color = RibbonInk) }
}

@Composable
private fun ModeToggle(label: String, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = if (selected) WordBlue else TextMuted)
        Box(Modifier.padding(top = 2.dp).width(18.dp).height(2.dp).background(if (selected) WordBlue else androidx.compose.ui.graphics.Color.Transparent))
    }
}

@Composable
private fun CardBox(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = tint(PalettePurple, 0.07f)) { Column(Modifier.padding(12.dp), content = content) }
}

@Composable
private fun UserBubble(item: UserItem) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(shape = RoundedCornerShape(14.dp), color = tint(WordBlue, 0.16f), modifier = Modifier.widthIn(max = 300.dp)) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Text(item.mode.label.uppercase(), fontSize = 9.sp, color = TextMuted, fontWeight = FontWeight.SemiBold)
                Text(item.text, fontSize = 13.sp)
            }
        }
    }
}

private val REFINES = listOf("Shorter" to "Make it shorter.", "Longer" to "Make it longer, with more detail.", "More formal" to "Make it more formal.", "Friendlier" to "Make it friendlier.", "Simpler" to "Make it simpler and easier to read.")
private val LANGUAGES = listOf("English", "Arabic", "French", "Spanish", "German", "Chinese", "Portuguese", "Turkish")

@Composable
private fun AnswerCard(item: AnswerItem, vm: EditorViewModel, hasSelection: Boolean) {
    val clipboard = LocalClipboardManager.current
    var translate by remember { mutableStateOf(false) }
    val lines = remember(item.text) { item.text.lines().map { it.trim() } }
    val hasTable = lines.any { it.startsWith("|") }
    val hasList = lines.any { it.startsWith("- ") || it.startsWith("* ") || Regex("^\\d+[.)]\\s").containsMatchIn(it) }
    val insertLabel = when {
        hasSelection && hasTable -> "Insert table below"
        hasSelection -> "Insert below"
        hasTable -> "Insert table"
        hasList -> "Insert list"
        else -> "Insert"
    }
    CardBox {
        if (item.text.isBlank() && item.streaming) Text("Thinking…", fontSize = 13.sp, color = TextMuted)
        if (item.text.isNotBlank()) SelectionContainer { MdText(item.text) }
        if (item.streaming) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        item.error?.let { Text(it, Modifier.padding(top = 6.dp), fontSize = 12.sp, color = Danger) }
        if (!item.streaming && item.text.isNotBlank()) {
            FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                FilledTonalButton({ vm.aiPlace(item.text, replace = false) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(insertLabel, fontSize = 13.sp) }
                if (hasSelection) Button({ vm.aiPlace(item.text, replace = true) }, contentPadding = PaddingValues(horizontal = 12.dp), colors = ButtonDefaults.buttonColors(containerColor = WordBlue)) { Text("Replace selection", fontSize = 13.sp) }
                OutlinedButton({ clipboard.setText(AnnotatedString(item.text)) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Copy", fontSize = 13.sp) }
            }
            Text("Refine", Modifier.padding(top = 6.dp, bottom = 2.dp), fontSize = 10.sp, color = TextMuted, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                REFINES.forEach { (label, instruction) -> SuggestChip(label) { vm.aiRefine(item.text, instruction) } }
                Box {
                    SuggestChip("Translate ▾") { translate = true }
                    DropdownMenu(translate, { translate = false }) {
                        LANGUAGES.forEach { l -> DropdownMenuItem(text = { Text(l) }, onClick = { translate = false; vm.aiRefine(item.text, "Translate it into $l.") }) }
                    }
                }
                SuggestChip("↻ Try again") { vm.aiAskCard(item.question) }
            }
        }
        if (!item.streaming && item.text.isBlank() && item.error != null) {
            TextButton({ vm.aiAskCard(item.question) }) { Text("Try again") }
        }
    }
}

@Composable
private fun PlanCard(item: PlanItem, vm: EditorViewModel) {
    val thread = vm.thread
    CardBox {
        when (item.phase) {
            PlanPhase.Planning -> {
                Text("Working out the steps…", fontSize = 13.sp, color = TextMuted)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            PlanPhase.Ready -> {
                val plan = item.plan
                Text(plan?.summary ?: "Proposed changes", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                if (plan == null || plan.steps.isEmpty()) {
                    Text("Nothing to apply.", Modifier.padding(top = 4.dp), fontSize = 13.sp, color = TextMuted)
                } else {
                    plan.steps.forEachIndexed { i, step ->
                        val detail = step.params.toString().takeIf { it != "{}" }?.take(70)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Checkbox(i in item.picked, { thread.toggleStep(item.id, i) })
                            Text(vm.agentLabel(step.command) + if (detail != null) "  $detail" else "", Modifier.padding(top = 12.dp), fontSize = 12.sp, color = SheetInk)
                        }
                    }
                }
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ thread.applyPlan(item.id) }, enabled = item.picked.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = WordBlue)) { Text("Apply ${item.picked.size}") }
                    OutlinedButton({ thread.dismiss(item.id) }) { Text("Discard") }
                }
            }
            PlanPhase.Applying -> {
                Text("Applying…", fontSize = 13.sp, color = TextMuted)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            PlanPhase.Applied -> {
                Text("${item.result?.applied ?: 0} step(s) applied", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                item.result?.errors?.forEach { Text("Skipped: $it", Modifier.padding(top = 3.dp), fontSize = 12.sp, color = Danger) }
                OutlinedButton({ vm.undo(); thread.markUndone(item.id) }, Modifier.padding(top = 6.dp)) { Text("Undo these changes") }
            }
            PlanPhase.Undone -> Text("Undone.", fontSize = 13.sp, color = TextMuted)
            PlanPhase.Failed -> {
                Text(item.error ?: "That did not work.", fontSize = 13.sp, color = Danger)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ vm.aiFormat(item.request) }) { Text("Try again") }
                    TextButton({ thread.dismiss(item.id) }) { Text("Dismiss") }
                }
            }
        }
    }
}
