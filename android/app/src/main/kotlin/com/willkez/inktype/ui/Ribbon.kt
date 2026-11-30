package com.willkez.inktype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.willkez.inktype.editor.EditorUiState

val FONTS = listOf("Inter", "Roboto", "Noto Serif", "JetBrains Mono", "Aptos", "Calibri", "Arial", "Times New Roman", "Georgia", "Verdana", "Courier New", "Cambria", "Consolas", "Segoe UI", "Roboto", "Noto Serif", "Open Sans")
val SIZES = listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 36, 48, 72)

private val BULLETS = listOf("Round bullet •" to "bullet", "Circle ○" to "○", "Square ■" to "■", "Arrow ➢" to "➢", "Check ✓" to "✓", "Dash –" to "–")
private val NUMBERINGS = listOf("1. 2. 3." to "numbered", "1) 2) 3)" to "numberedParen", "A. B. C." to "upperLetter", "a. b. c." to "lowerLetter", "i. ii. iii." to "lowerRoman", "Outline 1. 1.1. 1.1.1." to "outline")
private val SPACINGS = listOf("1.0" to 1.0, "1.15" to 1.15, "1.5" to 1.5, "2.0" to 2.0, "2.5" to 2.5, "3.0" to 3.0)
private val CASES = listOf("Sentence case" to "sentence", "lowercase" to "lower", "UPPERCASE" to "upper", "Capitalize Each Word" to "title", "tOGGLE cASE" to "toggle")

/** Groups drawn by hand (with a "More" menu for the rest of their commands); the registry fills in everything else. */
private val CURATED: Map<String, Set<String>> = mapOf(
    "Home" to setOf("Clipboard", "Font", "Paragraph", "Styles", "Editing"),
    "Insert" to setOf("Pages", "Tables", "Illustrations", "Header & Footer", "Text", "Links", "Symbols"),
    "Layout" to setOf("Page Setup", "Paragraph", "Arrange"),
    "Design" to setOf("Page Background", "Document Formatting"),
    // Draw › Insert only holds Drawing Canvas, which Insert › Illustrations already has.
    "Draw" to setOf("Tools", "Pens", "Insert"),
    "References" to setOf("Table of Contents", "Footnotes", "Captions", "Index"),
) + CONTEXT_CURATED

/** The ribbon body for one tab: Home, Insert and Layout are hand-laid-out; the rest is built from the engine's registry. */
@Composable
fun RibbonBody(ui: EditorUiState, tab: String, d: Dispatcher) {
    Surface(color = RibbonPanel, contentColor = RibbonInk) {
      CompositionLocalProvider(LocalAccent provides WordBlue) {
       Column {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            when (tab) {
                "Home" -> HomeGroups(ui, d)
                "Insert" -> InsertGroups(ui, d)
                "Layout" -> LayoutGroups(ui, d)
                "Design" -> DesignGroups(ui, d)
                "References" -> ReferencesGroups(ui, d)
                "Review" -> ReviewAiGroup(d)
                "Draw" -> DrawGroups(ui, d)
                "Table Design" -> TableDesignGroups(ui, d)
                "Table Layout" -> TableLayoutGroups(ui, d)
                "Picture Format" -> PictureFormatGroups(ui, d)
            }
            val skip = CURATED[tab].orEmpty()
            ui.ribbon?.groups(tab)?.filter { it.name !in skip }?.forEach { g -> GenericGroup(g, ui, d) }
        }
        HorizontalDivider(color = RibbonLine)
       }
      }
    }
}

/** Whether a toggle command is currently on; null for commands that aren't toggles. */
internal fun toggleState(ui: EditorUiState, id: String): Boolean? = when (id) {
    "review.trackChanges" -> ui.state?.trackChanges
    "view.marks" -> ui.state?.showMarks
    else -> null
}

internal fun Cmd.entry(ui: EditorUiState, d: Dispatcher) = MenuEntry(label, ui.isEnabled(id), shortcut.substringBefore(" / ")) { d(this) }

/**
 * A group as Word lays it out: one or two big buttons, or stacked small buttons (icon + label, three
 * to a column). Long groups show the first nine and keep the rest under "More".
 */
@Composable
private fun GenericGroup(g: RibbonGroup, ui: EditorUiState, d: Dispatcher) {
    val cmds = g.cmds
    val shown = if (cmds.size > 9) cmds.take(9) else cmds
    val rest = cmds.drop(shown.size)
    GroupBox(g.name) {
        if (shown.size <= 2) {
            shown.forEach { c -> CmdButton(c, ui, d, big = true) }
        } else {
            shown.chunked(3).forEach { col -> Column(Modifier.padding(horizontal = 1.dp)) { col.forEach { c -> CmdButton(c, ui, d, big = false) } } }
        }
        if (rest.isNotEmpty()) MenuBtn("More", Icons.Default.MoreHoriz, rest.map { it.entry(ui, d) })
    }
}

/** One command as a ribbon button: big (icon over label) or compact (icon beside label). */
@Composable
private fun CmdButton(c: Cmd, ui: EditorUiState, d: Dispatcher, big: Boolean) {
    val on = toggleState(ui, c.id)
    val enabled = ui.isEnabled(c.id)
    val action = { if (on != null && c.id == "review.trackChanges") d.id(c.id, mapOf("value" to !on)) else d(c) }
    if (big) {
        RBtn(c.label, iconFor(c.id), enabled, active = on == true, cmd = c) { action() }
    } else {
        val ink = if (enabled) RibbonIcon else RibbonInk.copy(alpha = 0.35f)
        Row(
            Modifier.height(30.dp).widthIn(min = 92.dp, max = 138.dp).padding(vertical = 1.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(5.dp))
                .background(if (on == true) WordBlue.copy(alpha = 0.22f) else Color.Transparent)
                .clickable(enabled = enabled) { action() }.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CmdIcon(c, c.label, ink, 16)
            Spacer(Modifier.width(6.dp))
            Text(c.label, fontSize = 11.sp, color = ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** Overflow menu: the group's registry commands that the hand-built controls don't already show. */
@Composable
internal fun MoreMenu(tab: String, group: String, shownIds: Set<String>, ui: EditorUiState, d: Dispatcher) {
    val rest = ui.ribbon?.tabCmds(tab)?.filter { it.group == group && it.id !in shownIds }.orEmpty()
    if (rest.isNotEmpty()) MenuBtn("More", Icons.Default.MoreHoriz, rest.map { it.entry(ui, d) })
}

@Composable
internal fun Tool(ui: EditorUiState, d: Dispatcher, id: String, label: String, icon: ImageVector, active: Boolean = false) =
    MiniToggle(icon, label, active, ui.isEnabled(id)) { d.id(id) }

@Composable
private fun HomeGroups(ui: EditorUiState, d: Dispatcher) {
    val st = ui.state
    fun on(id: String) = ui.isEnabled(id)

    // ---- Clipboard
    // Everything that moves or picks text lives together: paste variants, cut/copy/format, and all the Select commands.
    GroupBox("Clipboard") {
        SplitBtn(
            "Paste", Icons.Default.ContentPaste, on("edit.paste"),
            listOf(
                MenuEntry("Paste", on("edit.paste")) { d.id("edit.paste") },
                MenuEntry("Keep text only", on("edit.pasteText")) { d.id("edit.pasteText") },
                MenuEntry("Merge formatting", on("edit.pasteMerge")) { d.id("edit.pasteMerge") },
                MenuEntry("Clipboard pane") { d.id("edit.clipboardPane") },
            ),
        ) { d.id("edit.paste") }
        Column {
            SmallBtn("Cut", Icons.Default.ContentCut, on("edit.cut")) { d.id("edit.cut") }
            SmallBtn("Copy", Icons.Default.ContentCopy, on("edit.copy")) { d.id("edit.copy") }
            SmallBtn("Format", Icons.Default.FormatPaint, on("edit.formatPainter")) { d.id("edit.formatPainter") }
        }
        Column {
            SmallBtn("Select all", Icons.Default.SelectAll, on("select.all")) { d.id("select.all") }
            SmallMenuBtn("Select", Icons.Default.HighlightAlt, true, selectEntries(ui, d))
            SmallBtn("Clipboard", Icons.Default.Assignment, on("edit.clipboardPane")) { d.id("edit.clipboardPane") }
        }
        MoreMenu(
            "Home", "Clipboard",
            setOf("edit.paste", "edit.pasteText", "edit.pasteMerge", "edit.pasteSpecial", "edit.cut", "edit.copy", "edit.formatPainter", "edit.clipboardPane", "select.all", "select.objects", "select.similar"),
            ui, d,
        )
    }

    // ---- Font
    GroupBox("Font") {
        Column(Modifier.padding(horizontal = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Combo(st?.font ?: "Calibri", 112, FONTS.map { f -> MenuEntry(f) { d.id("format.font", mapOf("name" to f)) } })
                Spacer(Modifier.width(4.dp))
                Combo(st?.size?.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() } ?: "11", 52, SIZES.map { sz -> MenuEntry("$sz") { d.id("format.size", mapOf("size" to sz)) } })
                Tool(ui, d, "format.growFont", "Grow font", Icons.Default.Add)
                Tool(ui, d, "format.shrinkFont", "Shrink font", Icons.Default.Remove)
                MiniMenu(Icons.Default.TextFields, "Change case", on("format.changeCase"), CASES.map { (n, m) -> MenuEntry(n) { d.id("format.changeCase", mapOf("mode" to m)) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tool(ui, d, "format.bold", "Bold", Icons.Default.FormatBold, st?.bold == true)
                Tool(ui, d, "format.italic", "Italic", Icons.Default.FormatItalic, st?.italic == true)
                Tool(ui, d, "format.underline", "Underline", Icons.Default.FormatUnderlined, st?.underline == true)
                Tool(ui, d, "format.strikethrough", "Strikethrough", Icons.Default.StrikethroughS, st?.strike == true)
                Tool(ui, d, "format.subscript", "Subscript", Icons.Default.Subscript, st?.subscript == true)
                Tool(ui, d, "format.superscript", "Superscript", Icons.Default.Superscript, st?.superscript == true)
                ColorMenu("Font color", Icons.Default.FormatColorText, on("format.color"), st?.color ?: "auto", fallbackBar = Color.Red) { d.id("format.color", mapOf("color" to it)) }
                HighlightMenu(on("format.highlight"), st?.highlight) { d.id("format.highlight", mapOf("color" to it)) }
                Tool(ui, d, "format.clear", "Clear formatting", Icons.Default.FormatClear)
            }
        }
        MoreMenu(
            "Home", "Font",
            setOf("format.font", "format.size", "format.growFont", "format.shrinkFont", "format.bold", "format.italic", "format.underline", "format.strikethrough", "format.subscript", "format.superscript", "format.color", "format.highlight", "format.clear", "format.state", "format.changeCase"),
            ui, d,
        )
    }

    // ---- Paragraph
    GroupBox("Paragraph") {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SplitMini(
                    Icons.Default.FormatListBulleted, "Bullets", false, on("para.bullets"),
                    BULLETS.map { (n, k) -> MenuEntry(n) { d.id("para.bullets", mapOf("kind" to k)) } } + MenuEntry("None") { d.id("para.bullets", mapOf("off" to true)) },
                ) { d.id("para.bullets") }
                SplitMini(
                    Icons.Default.FormatListNumbered, "Numbering", false, on("para.numbering"),
                    NUMBERINGS.map { (n, k) -> MenuEntry(n) { d.id("para.numbering", mapOf("kind" to k)) } } + MenuEntry("None") { d.id("para.numbering", mapOf("off" to true)) },
                ) { d.id("para.numbering") }
                Tool(ui, d, "para.outdent", "Decrease indent", Icons.Default.FormatIndentDecrease)
                Tool(ui, d, "para.indent", "Increase indent", Icons.Default.FormatIndentIncrease)
                MiniMenu(Icons.Default.FormatLineSpacing, "Line and paragraph spacing", on("para.lineSpacing"), lineSpacingEntries(d))
                ColorMenu("Shading", Icons.Default.FormatColorFill, on("para.shading"), null, fallbackBar = Color(0xFFB0BEC5)) { d.id("para.shading", mapOf("color" to if (it == "auto") org.json.JSONObject.NULL else it)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tool(ui, d, "para.alignLeft", "Align left", Icons.Default.FormatAlignLeft, st?.alignment == "left")
                Tool(ui, d, "para.alignCenter", "Center", Icons.Default.FormatAlignCenter, st?.alignment == "center")
                Tool(ui, d, "para.alignRight", "Align right", Icons.Default.FormatAlignRight, st?.alignment == "right")
                Tool(ui, d, "para.justify", "Justify", Icons.Default.FormatAlignJustify, st?.alignment == "justify" || st?.alignment == "both")
                Tool(ui, d, "view.marks", "Show/Hide ¶", Icons.Default.Visibility, st?.showMarks == true)
                Tool(ui, d, "para.sort", "Sort", Icons.Default.SortByAlpha)
                MiniToggle(Icons.Default.BorderAll, "Borders and shading", false, on("para.borders")) { d.vm.openPanel("borders") }
            }
        }
        val lineIds = ui.ribbon?.tabCmds("Home").orEmpty().filter { it.sub == "Line Spacing" }.map { it.id }
        MoreMenu(
            "Home", "Paragraph",
            setOf("para.bullets", "para.numbering", "para.outdent", "para.indent", "para.alignLeft", "para.alignCenter", "para.alignRight", "para.justify", "para.lineSpacing", "para.shading", "view.marks", "para.sort", "para.borders") + lineIds,
            ui, d,
        )
    }

    // ---- Styles gallery: Word-style tiles
    GroupBox("Styles") {
        Row(
            Modifier.widthIn(max = 300.dp).background(Color.White).border(1.dp, RibbonLine, RoundedCornerShape(2.dp)).horizontalScroll(rememberScrollState()),
        ) {
            styleTiles(ui.styles).forEach { spec ->
                StyleTile(spec, styleMatches(st?.styleName, spec)) { d.id("para.style", mapOf("style" to spec.id)) }
            }
        }
        RBtn("Styles pane", Icons.Default.Style) { d.id("styles.pane") }
        MoreMenu("Home", "Styles", setOf("para.style", "styles.pane", "styles.list", "view.stylesPane"), ui, d)
    }

    // ---- Editing
    GroupBox("Editing") {
        RBtn("Find", Icons.Default.Search, on("edit.find")) { d.id("edit.find") }
        RBtn("Replace", Icons.Default.FindReplace, on("edit.replace")) { d.id("edit.replace") }
        // Select (all / objects / similar) moved to Clipboard; Home's catalog lists those under Editing too, so they stay out of More.
        MoreMenu("Home", "Editing", setOf("edit.find", "edit.replace", "select.all", "select.objects", "select.similar"), ui, d)
    }
    // AI: the dock for anything, plus the writing helpers people reach for most. Results arrive as cards to check first.
    GroupBox("AI") {
        RBtn("Ask AI", Icons.Default.AutoAwesome) { d.vm.ai.openDock() }
        MenuBtn(
            "Rewrite", Icons.Default.Edit,
            listOf(com.willkez.inktype.ai.TextTask.Rewrite, com.willkez.inktype.ai.TextTask.Fix, com.willkez.inktype.ai.TextTask.Shorten, com.willkez.inktype.ai.TextTask.Expand,
                com.willkez.inktype.ai.TextTask.Formal, com.willkez.inktype.ai.TextTask.Friendly, com.willkez.inktype.ai.TextTask.Simplify)
                .map { t -> MenuEntry(t.label) { d.vm.aiTaskCard(t) } },
        )
        MenuBtn(
            "Translate", Icons.Default.Translate,
            listOf(com.willkez.inktype.ai.TextTask.TranslateEn, com.willkez.inktype.ai.TextTask.TranslateAr, com.willkez.inktype.ai.TextTask.TranslateFr, com.willkez.inktype.ai.TextTask.TranslateEs)
                .map { t -> MenuEntry(t.label) { d.vm.aiTaskCard(t) } },
        )
        RBtn("Summarize", Icons.Default.Notes) {
            if (ui.state?.hasSelection == true) d.vm.aiTaskCard(com.willkez.inktype.ai.TextTask.Summarize)
            else d.vm.aiAskCard("Summarize the document in five bullet points.")
        }
    }
}

/** Every way to select: the whole document, objects, similar formatting, and (in a table) a cell, row, column or the table. */
internal fun selectEntries(ui: EditorUiState, d: Dispatcher): List<MenuEntry> {
    fun on(id: String) = ui.isEnabled(id)
    val base = listOf(
        MenuEntry("Select all", on("select.all")) { d.id("select.all") },
        MenuEntry("Select objects", on("select.objects")) { d.id("select.objects") },
        MenuEntry("Select text with similar formatting", on("select.similar")) { d.id("select.similar") },
    )
    val inTable = ui.state?.inTable == true
    return if (!inTable) base else base + tableSelectEntries(d)
}

/** Word's Line and Paragraph Spacing menu: multiples plus space before/after the paragraph. */
internal fun lineSpacingEntries(d: Dispatcher): List<MenuEntry> =
    SPACINGS.map { (n, v) -> MenuEntry("Line spacing $n") { d.id("para.lineSpacing", mapOf("value" to v)) } } +
        listOf(
            MenuEntry("Add 12 pt before paragraph") { d.id("para.spacing", mapOf("before" to 12)) },
            MenuEntry("Remove space before paragraph") { d.id("para.spacing", mapOf("before" to 0)) },
            MenuEntry("Add 12 pt after paragraph") { d.id("para.spacing", mapOf("after" to 12)) },
            MenuEntry("Remove space after paragraph") { d.id("para.spacing", mapOf("after" to 0)) },
        )

private fun hexColor(hex: String?): Color? = hex?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

/** Word's highlight colours: the engine takes these names, not hex values. */
private val HIGHLIGHTS = listOf(
    Triple("yellow", "Yellow", 0xFFFFFF00), Triple("brightGreen", "Bright green", 0xFF00FF00), Triple("turquoise", "Turquoise", 0xFF00FFFF),
    Triple("pink", "Pink", 0xFFFF00FF), Triple("blue", "Blue", 0xFF0000FF), Triple("red", "Red", 0xFFFF0000),
    Triple("darkBlue", "Dark blue", 0xFF000080), Triple("teal", "Teal", 0xFF008080), Triple("green", "Green", 0xFF008000),
    Triple("violet", "Violet", 0xFF800080), Triple("darkRed", "Dark red", 0xFF800000), Triple("darkYellow", "Dark yellow", 0xFF808000),
    Triple("gray50", "Gray 50%", 0xFF808080), Triple("gray25", "Gray 25%", 0xFFC0C0C0), Triple("black", "Black", 0xFF000000),
)

/** Text highlight colour button; `current` is the engine's name for the colour under the caret. */
@Composable
fun HighlightMenu(enabled: Boolean, current: String?, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val bar = HIGHLIGHTS.firstOrNull { it.first.equals(current, ignoreCase = true) }?.let { Color(it.third) } ?: Color(0xFFFFEB3B)
    Box {
        Box(contentAlignment = Alignment.BottomCenter) {
            MiniToggle(Icons.Default.FormatColorFill, "Text highlight color", false, enabled) { open = true }
            Box(Modifier.padding(bottom = 2.dp).width(16.dp).height(3.dp).background(bar))
        }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 400.dp)) {
            Column(Modifier.width(236.dp).padding(horizontal = 10.dp, vertical = 4.dp)) {
                // The engine takes Word's 15 named highlighters; a swatch grid shows them all at once.
                HIGHLIGHTS.chunked(5).forEach { row ->
                    Row(Modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { (name, label, argb) ->
                            Box(
                                Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).background(Color(argb))
                                    .border(if (name.equals(current, true)) 3.dp else 1.dp, if (name.equals(current, true)) WordBlue else RibbonIcon.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                    .semantics { contentDescription = label }
                                    .clickable { open = false; onPick(name) },
                            )
                        }
                    }
                }
                TextButton({ open = false; onPick("none") }) { Text("No colour") }
            }
        }
    }
}

/** A colour button with Word's colour bar under the icon showing the current value. */
@Composable
fun ColorMenu(label: String, icon: ImageVector, enabled: Boolean, current: String? = null, fallbackBar: Color? = null, onPick: (String) -> Unit) {
    val autoLabel = if (label.contains("Page", ignoreCase = true)) "No colour" else "Automatic"
    var open by remember { mutableStateOf(false) }
    val bar = hexColor(current) ?: fallbackBar
    Box {
        Box(contentAlignment = Alignment.BottomCenter) {
            MiniToggle(icon, label, false, enabled) { open = true }
            if (bar != null) Box(Modifier.padding(bottom = 2.dp).width(16.dp).height(3.dp).background(bar))
        }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 520.dp)) {
            ColorChooser(autoLabel) { open = false; onPick(it) }
        }
    }
}
