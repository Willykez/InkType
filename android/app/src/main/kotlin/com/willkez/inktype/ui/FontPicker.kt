package com.willkez.inktype.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willkez.inktype.bridge.fontFamilies
import com.willkez.inktype.bridge.registerFontFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The font box on the ribbon and the selection toolbar. It opens the full picker instead of a short fixed list. */
@Composable
fun FontCombo(current: String, width: Int, d: Dispatcher) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.width(width.dp).height(28.dp).background(SurfaceWhite).border(1.dp, RibbonLine, RoundedCornerShape(2.dp))
            .clickable { open = true }.padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(current, Modifier.weight(1f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = RibbonInk)
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp), tint = RibbonInk)
    }
    if (open) FontPickerSheet(current, d) { open = false }
}

/**
 * Every font the engine can draw with, searchable, plus two ways to get the one you need:
 *  - **Add a font file** (.ttf, .otf…): copied into the app and available from then on, also after a restart.
 *  - **Use any name**: type the font's name and apply it even if it is not installed on this phone. The document records
 *    the name, so it shows in that font wherever the font is installed (a teacher's computer, say).
 */
@Composable
fun FontPickerSheet(current: String, d: Dispatcher, onDismiss: () -> Unit) {
    val vm = d.vm
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var families by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    val recent = remember { vm.recentFonts() }

    suspend fun load() {
        loading = true
        families = withContext(Dispatchers.Default) { runCatching { fontFamilies() }.getOrDefault(emptyList()) }
        loading = false
    }
    LaunchedEffect(Unit) { load() }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            note = withContext(Dispatchers.IO) { importFont(ctx, uri) }
            vm.fontsChanged()
            load()
        }
    }
    fun choose(name: String) { vm.useFont(name); d.id("format.font", mapOf("name" to name)); onDismiss() }

    val q = query.trim()
    val shown = remember(families, q) { if (q.isEmpty()) families else families.filter { it.contains(q, ignoreCase = true) } }
    val maxList = LocalConfiguration.current.screenHeightDp.dp * 0.46f

    AppSheet(onDismiss) {
        SheetTitle("Font", "Home › Font")
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search, or type any font name") })
        TextButton({ pick.launch(arrayOf("*/*")) }, Modifier.padding(top = 2.dp)) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
            Text("Add a font file (.ttf or .otf)…", Modifier.padding(start = 6.dp))
        }
        note?.let { Text(it, Modifier.padding(bottom = 4.dp), fontSize = 12.sp, color = SheetMuted) }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxList)) {
            if (q.isNotEmpty() && families.none { it.equals(q, ignoreCase = true) }) {
                item {
                    Column(Modifier.fillMaxWidth().clickable { choose(q) }.padding(vertical = 10.dp, horizontal = 4.dp)) {
                        Text("Use “$q”", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = WordBlue)
                        Text(
                            if (shown.isEmpty()) "Not installed on this phone. The document will name this font, so it shows in it wherever the font is installed."
                            else "Apply this exact name instead",
                            fontSize = 11.sp, color = SheetMuted,
                        )
                    }
                    HorizontalDivider(color = SheetLine)
                }
            }
            if (q.isEmpty() && recent.isNotEmpty()) {
                item { Text("Recent", Modifier.padding(top = 6.dp, bottom = 2.dp), fontSize = 11.sp, color = SheetMuted, fontWeight = FontWeight.SemiBold) }
                items(recent) { f -> FontRow(f, f.equals(current, true)) { choose(f) } }
                item { Text("All fonts", Modifier.padding(top = 8.dp, bottom = 2.dp), fontSize = 11.sp, color = SheetMuted, fontWeight = FontWeight.SemiBold) }
            }
            items(shown) { f -> FontRow(f, f.equals(current, true)) { choose(f) } }
            if (loading) item { Text("Loading fonts…", Modifier.padding(12.dp), fontSize = 13.sp, color = SheetMuted) }
            else if (shown.isEmpty() && q.isEmpty()) item { Text("No fonts found.", Modifier.padding(12.dp), fontSize = 13.sp, color = SheetMuted) }
        }
    }
}

@Composable
private fun FontRow(name: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            name, Modifier.weight(1f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected) WordBlue else SheetInk, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
        if (selected) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = WordBlue)
    }
}

/** Copy a picked font into the app's font folder (so it is registered at every start) and add it now. */
private fun importFont(ctx: Context, uri: Uri): String {
    val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "font.ttf"
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext !in setOf("ttf", "otf", "ttc", "otc", "woff", "woff2")) return "That is not a font file. Choose a .ttf or .otf file."
    val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
    val file = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    val copied = runCatching { ctx.contentResolver.openInputStream(uri)?.use { i -> file.outputStream().use { o -> i.copyTo(o) } } }.getOrNull()
    if (copied == null) return "Could not read that file."
    val added = runCatching { registerFontFile(file.path) }.getOrDefault(0u)
    return if (added > 0u) "Added $added font style(s) from $name. Search for it below." else { file.delete(); "$name is not a usable font file." }
}
