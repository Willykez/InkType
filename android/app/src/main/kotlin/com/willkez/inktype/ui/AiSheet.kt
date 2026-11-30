package com.willkez.inktype.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willkez.inktype.ai.AiAssistant
import com.willkez.inktype.ai.AiConfig
import com.willkez.inktype.ai.AiPhase
import com.willkez.inktype.ai.AiPlans
import com.willkez.inktype.ai.AiPrompts
import com.willkez.inktype.ai.AiProviders
import com.willkez.inktype.ai.AiState
import com.willkez.inktype.ai.ProviderKind
import com.willkez.inktype.editor.EditorViewModel

/** AI settings: provider, key, model and privacy. Opened from the dock's gear, or when no provider is set up yet. */
@Composable
fun AiSettingsSheet(ai: AiAssistant, onDismiss: () -> Unit) {
    val cfg = ai.config.collectAsState().value
    AppSheet(onDismiss) {
        SheetTitle("AI settings", "Provider and privacy")
        SetupPane(ai, cfg, onSaved = onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupPane(ai: AiAssistant, current: AiConfig, onSaved: () -> Unit) {
    var provider by remember { mutableStateOf(current.provider) }
    var cfg by remember(provider) { mutableStateOf(if (provider == current.provider) current else ai.configFor(provider)) }
    val info = AiProviders.byId(provider)
    SheetScroll(0.78f) {
        Text("AI provider", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = SheetInk)
        Text("Pick who answers. Each provider keeps its own key and model, so you can switch any time.", Modifier.padding(top = 2.dp, bottom = 6.dp), fontSize = 12.sp, color = SheetMuted)
        PillRow { AiProviders.all.forEach { p -> Pill(p.label, provider == p.id) { provider = p.id } } }

        Text(info.keyHelp, Modifier.padding(top = 10.dp), fontSize = 12.sp, color = SheetMuted)
        OutlinedTextField(
            cfg.key, { cfg = cfg.copy(key = it) }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true,
            label = { Text(if (info.keyOptional) "API key (optional)" else "API key") }, visualTransformation = PasswordVisualTransformation(),
        )
        if (info.customUrl) {
            OutlinedTextField(
                cfg.baseUrl, { cfg = cfg.copy(baseUrl = it) }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true,
                label = { Text("Server address") }, placeholder = { Text("https://…/v1") },
            )
        }
        if (info.presets.isNotEmpty()) {
            SectionLabel("Model")
            PillRow { info.presets.forEach { (label, id) -> Pill(label, cfg.model == id) { cfg = cfg.copy(model = id) } } }
        }
        OutlinedTextField(
            cfg.model, { cfg = cfg.copy(model = it) }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
            label = { Text("Model name") }, supportingText = { Text("Names change often. If one is rejected, copy the exact name from the provider's dashboard.") },
        )
        if (info.kind == ProviderKind.Gemini) SwitchRow("Use a backup model when the free quota runs out", cfg.autoFallback) { cfg = cfg.copy(autoFallback = it) }
        SwitchRow("Send the document's text with requests", cfg.shareDocument) { cfg = cfg.copy(shareDocument = it) }
        Text(
            if (cfg.shareDocument) "On: the assistant sees the document (up to a size limit) and answers better."
            else "Off: only the selected text and your instruction are sent.",
            fontSize = 12.sp, color = SheetMuted,
        )
        if (info.note.isNotBlank()) Text(info.note, Modifier.padding(top = 8.dp), fontSize = 12.sp, color = SheetInk)
        Text("Your key is stored only on this device and is sent only to the provider you chose.", Modifier.padding(top = 8.dp), fontSize = 12.sp, color = SheetMuted)
    }
    PrimaryButton("Save", cfg.copy(provider = provider).ready) { ai.saveConfig(cfg.copy(provider = provider)); onSaved() }
}

@Composable
internal fun RunningPane(title: String, detail: String, onStop: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(title.ifBlank { "Working…" }, Modifier.padding(start = 10.dp), fontSize = 14.sp, color = SheetInk)
    }
    if (detail.isNotBlank()) Text(detail, Modifier.padding(top = 8.dp), fontSize = 13.sp, color = SheetMuted)
    PrimaryButton("Stop", true, onStop)
}

@Composable
internal fun WrittenPane(vm: EditorViewModel, st: AiState, onDone: () -> Unit) {
    Text("Written to the page.", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = SheetInk)
    st.error?.let { Text(it, Modifier.padding(top = 6.dp), fontSize = 13.sp, color = Danger) }
    st.warning?.let { Text("Some steps were skipped: $it", Modifier.padding(top = 6.dp), fontSize = 13.sp, color = SheetMuted) }
    if (st.canContinue) OutlinedButton({ vm.aiContinue(); onDone() }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Continue writing") }
    PrimaryButton("Keep", true, onDone)
    OutlinedButton({ vm.aiUndoWrite(); onDone() }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Undo everything it wrote") }
}

@Composable
internal fun ReviewPane(vm: EditorViewModel, st: AiState, applyError: String?, onApplyError: (String?) -> Unit, onDone: () -> Unit) {
    val ai = vm.ai
    val plan = st.plan
    var picked by remember(plan) { mutableStateOf(plan?.ops?.indices?.toSet() ?: emptySet()) }

    if (plan != null) {
        Text(plan.summary.ifBlank { "Proposed changes" }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = SheetInk)
        if (plan.ops.isEmpty()) {
            Text("Nothing to change.", Modifier.padding(top = 8.dp), fontSize = 13.sp, color = SheetMuted)
        } else {
            SheetScroll(0.7f) {
                plan.ops.forEachIndexed { i, op ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                        Checkbox(i in picked, { on -> picked = if (on) picked + i else picked - i })
                        Text(AiPlans.describe(op), Modifier.padding(top = 12.dp), fontSize = 13.sp, color = SheetInk)
                    }
                }
            }
            if (plan.skipped > 0) Text("${plan.skipped} suggestion(s) could not be used and were left out.", Modifier.padding(top = 6.dp), fontSize = 12.sp, color = SheetMuted)
            PrimaryButton(if (picked.size == plan.ops.size) "Accept all" else "Accept ${picked.size}", picked.isNotEmpty()) {
                val chosen = plan.ops.filterIndexed { i, _ -> i in picked }
                vm.aiApply(AiPlans.commands(chosen).toString()) { err -> if (err == null) onDone() else onApplyError(err) }
            }
        }
    }
    applyError?.let { Text(it, Modifier.padding(top = 8.dp), fontSize = 13.sp, color = Danger) }
    OutlinedButton({ onApplyError(null); ai.reset() }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Reject") }
}

/**
 * Over the page while the assistant writes: a Stop button, and afterwards Keep / Undo. While it writes, touches on the
 * page are ignored, so nothing the user types or taps can land in the text being written.
 */
@Composable
fun AiLiveBar(vm: EditorViewModel, modifier: Modifier = Modifier) {
    val st by vm.ai.state.collectAsState()
    val dockOpen by vm.ai.dockOpen.collectAsState()
    if (st.phase != AiPhase.Writing && st.phase != AiPhase.Written) return
    if (dockOpen && st.phase == AiPhase.Written) return // the dock shows Keep / Undo itself

    if (st.phase == AiPhase.Writing) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } })
    }
    Surface(modifier.padding(12.dp), shape = RoundedCornerShape(28.dp), color = SurfaceWhite, contentColor = RibbonInk, shadowElevation = 8.dp, tonalElevation = 0.dp) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (st.phase == AiPhase.Writing) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Writing… ${st.written}", fontSize = 13.sp)
                TextButton({ vm.ai.stop() }) { Text("Stop") }
            } else {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp), tint = WordBlue)
                Text(
                    st.error ?: st.warning?.let { "Written, but: $it" } ?: "Written", fontSize = 12.sp, maxLines = 3,
                    color = if (st.error != null) Danger else RibbonInk, modifier = Modifier.widthIn(max = 220.dp),
                )
                if (st.canContinue) TextButton({ vm.aiContinue() }) { Text("Continue") }
                TextButton({ vm.ai.reset() }) { Text("Keep") }
                TextButton({ vm.aiUndoWrite() }) { Text("Undo") }
            }
        }
    }
}



/** Selection toolbar entry: every quick action opens a card in the AI dock, so the result can be checked before it replaces anything. */
@Composable
fun AiQuickMenu(vm: EditorViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }, Modifier.size(34.dp)) { Icon(Icons.Default.AutoAwesome, "AI actions for the selection", Modifier.size(20.dp), tint = PalettePurple) }
        DropdownMenu(open, { open = false }) {
            AiPrompts.selectionTasks.forEach { t ->
                DropdownMenuItem(text = { Text(t.label) }, onClick = { open = false; vm.aiTaskCard(t) })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Ask the AI…") }, onClick = { open = false; vm.ai.openDock() })
        }
    }
}
