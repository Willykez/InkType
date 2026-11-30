package com.willkez.inktype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import org.json.JSONTokener
import com.willkez.inktype.editor.EditorUiState
import com.willkez.inktype.editor.EditorViewModel
import kotlin.math.abs

internal fun buildJson(cmd: Cmd, values: Map<String, String>): String {
    val o = JSONObject()
    for (f in cmd.fields) {
        val v = values[f.name]?.trim().orEmpty()
        when (f.kind) {
            FieldKind.BOOL -> if (values.containsKey(f.name)) o.put(f.name, v == "true")
            FieldKind.NUMBER -> v.toDoubleOrNull()?.let { o.put(f.name, if (it % 1.0 == 0.0 && abs(it) < 1e15) it.toLong() else it) }
            FieldKind.TEXT -> if (v.isNotEmpty()) o.put(f.name, v)
            FieldKind.JSON -> if (v.isNotEmpty()) o.put(f.name, runCatching { JSONTokener(v).nextValue() }.getOrDefault(v))
        }
    }
    return o.toString()
}

@Composable
fun ResultDialog(title: String, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
    )
}

/** Word's File tab: a full-screen page of document-level commands. */
@Composable
fun Backstage(ui: EditorUiState, vm: EditorViewModel, d: Dispatcher, actions: EditorActions) {
    fun go(block: () -> Unit) { vm.showBackstage(false); block() }
    val autoCap by vm.autoCapitalize.collectAsState()
    Surface(Modifier.fillMaxSize(), color = RibbonBg) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().background(WordBlue).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ vm.showBackstage(false) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Text("File", color = Color.White, fontSize = 18.sp)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                // One entry per job, grouped as the desktop File tab groups them. Where two entries did the same
                // thing (Save as .docx / Save as; Print / Export PDF) there is now one.
                @Composable fun cmdItem(id: String, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector?) {
                    if (ui.ribbon?.byId?.containsKey(id) != false) BsItem(label, icon) { go { ui.ribbon?.byId?.get(id)?.let { d(it) } ?: d.id(id) } }
                }
                BsSection("Document")
                BsItem("New", Icons.Default.NoteAdd) { go { d.id("file.new") } }
                BsItem("Open…", Icons.Default.FolderOpen) { go(actions::openFile) }
                BsItem("Close document", Icons.Default.Close) { go(actions::close) }

                BsSection("Save")
                BsItem("Save", Icons.Default.Save) { go(actions::save) }
                BsItem("Save as…", Icons.Default.SaveAs) { go { actions.saveCopy("docx") } }
                BsItem("Save location…", Icons.Default.FolderSpecial) { go(actions::chooseSaveFolder) }

                BsSection("Export and share")
                BsItem("Print or export as PDF", Icons.Default.Print) { go { actions.saveCopy("pdf") } }
                listOf("OpenDocument text (.odt)" to "odt", "Plain text (.txt)" to "txt", "Web page (.html)" to "html")
                    .forEach { (n, f) -> BsItem(n, Icons.Default.Description) { go { actions.saveCopy(f) } } }
                BsItem("Share as Word document…", Icons.Default.Share) { go { actions.share("docx") } }
                BsItem("Share as PDF…", Icons.Default.Share) { go { actions.share("pdf") } }

                BsSection("Info")
                BsItem("Document info", Icons.Default.Info) { go { vm.openPanel("info") } }
                cmdItem("file.protect", "Protect document", Icons.Default.Lock)
                cmdItem("file.inspect", "Inspect document", Icons.Default.FindInPage)
                cmdItem("file.accessibility", "Check accessibility", Icons.Default.Accessibility)
                cmdItem("file.compatibility", "Check compatibility", Icons.Default.CheckCircle)
                cmdItem("file.versions", "Version history", Icons.Default.History)

                BsSection("Settings")
                cmdItem("file.options", "Options…", Icons.Default.Settings)
                BsItem("App theme…", Icons.Default.Palette) { go(actions::chooseTheme) }
                BsItem("Capitalise sentences while typing: ${if (autoCap) "On" else "Off"}", Icons.Default.TextFields) { vm.setAutoCapitalize(!autoCap) }

                // Whatever else the engine lists under File (templates), once, without repeating the entries above.
                val handled = setOf(
                    "file.new", "file.open", "file.save", "file.saveAs", "file.print", "file.printMarkup", "file.close", "file.exportPdf", "file.exportPng",
                    "file.info", "file.properties", "file.options", "file.share", "file.protect", "file.inspect", "file.accessibility", "file.compatibility",
                    "file.versions", "file.recover",
                )
                ui.ribbon?.groups("File").orEmpty().forEach { g ->
                    val cmds = g.cmds.filter { it.id !in handled }
                    if (cmds.isNotEmpty()) {
                        BsSection(if (g.name == "Backstage") "Templates" else g.name)
                        cmds.forEach { c -> BsItem(c.label, null, c.shortcut.substringBefore(" / ")) { go { d(c) } } }
                    }
                }
            }
        }
    }
}

@Composable
private fun BsSection(title: String) =
    Text(title.uppercase(), Modifier.padding(start = 20.dp, top = 14.dp, bottom = 2.dp), fontSize = 11.sp, color = WordBlue)

@Composable
private fun BsItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector?, hint: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, tint = WordBlue, modifier = Modifier.size(22.dp)) else Spacer(Modifier.width(22.dp))
        Text(label, Modifier.padding(start = 16.dp).weight(1f), fontSize = 15.sp)
        if (hint.isNotEmpty()) Text(hint, fontSize = 11.sp, color = TextMuted)
    }
}
