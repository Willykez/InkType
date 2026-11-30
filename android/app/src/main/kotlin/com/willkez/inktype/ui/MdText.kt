package com.willkez.inktype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Para(val text: String) : MdBlock
    data class Item(val marker: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Table(val rows: List<List<String>>) : MdBlock
}

private val HEADING = Regex("^(#{1,3})\\s+(.*)")
private val NUMBERED = Regex("^(\\d+)[.)]\\s+(.*)")

private fun mdBlocks(src: String): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val lines = src.lines()
    var i = 0
    while (i < lines.size) {
        val t = lines[i].trim()
        when {
            t.isEmpty() -> i++
            t.startsWith("|") -> {
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                    val separator = cells.all { c -> c.isNotEmpty() && c.all { it == '-' || it == ':' } }
                    if (!separator) rows += cells
                    i++
                }
                out += MdBlock.Table(rows)
            }
            else -> {
                val h = HEADING.find(t)
                val n = NUMBERED.find(t)
                out += when {
                    h != null -> MdBlock.Heading(h.groupValues[1].length, h.groupValues[2])
                    t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ") -> MdBlock.Item("•", t.drop(2))
                    n != null -> MdBlock.Item(n.groupValues[1] + ".", n.groupValues[2])
                    t.startsWith("> ") -> MdBlock.Quote(t.drop(2))
                    else -> MdBlock.Para(t)
                }
                i++
            }
        }
    }
    return out
}

/** Bold, italic, underline, strikethrough and highlight marks as styled text. Marks that never close just end with the line. */
internal fun mdInline(raw: String): AnnotatedString {
    val s = raw.replace(Regex("\\{/?c(:[^}]*)?\\}"), "")
    return buildAnnotatedString {
        var bold = false; var ital = false; var strike = false; var under = false; var mark = false
        val cur = StringBuilder()
        fun flush() {
            if (cur.isEmpty()) return
            val deco = buildList { if (strike) add(TextDecoration.LineThrough); if (under) add(TextDecoration.Underline) }
            withStyle(
                SpanStyle(
                    fontWeight = if (bold) FontWeight.Bold else null,
                    fontStyle = if (ital) FontStyle.Italic else null,
                    textDecoration = if (deco.isEmpty()) null else TextDecoration.combine(deco),
                    background = if (mark) Color(0x66FFEB3B) else Color.Unspecified,
                ),
            ) { append(cur.toString()) }
            cur.clear()
        }
        var i = 0
        while (i < s.length) {
            val two = if (i + 1 < s.length) s.substring(i, i + 2) else ""
            when {
                two == "**" -> { flush(); bold = !bold; i += 2 }
                two == "~~" -> { flush(); strike = !strike; i += 2 }
                two == "__" -> { flush(); under = !under; i += 2 }
                two == "==" -> { flush(); mark = !mark; i += 2 }
                s[i] == '*' -> { flush(); ital = !ital; i++ }
                else -> { cur.append(s[i]); i++ }
            }
        }
        flush()
    }
}

/** An AI answer, drawn the way it will land on the page: headings, lists, quotes, tables and marks. */
@Composable
fun MdText(text: String, modifier: Modifier = Modifier, color: Color = SheetInk) {
    val blocks = remember(text) { mdBlocks(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Heading -> Text(mdInline(b.text), fontSize = when (b.level) { 1 -> 18.sp; 2 -> 16.sp; else -> 15.sp }, fontWeight = FontWeight.Bold, color = color)
                is MdBlock.Para -> Text(mdInline(b.text), fontSize = 14.sp, lineHeight = 20.sp, color = color)
                is MdBlock.Item -> Row {
                    Text(b.marker, Modifier.width(22.dp), fontSize = 14.sp, color = color)
                    Text(mdInline(b.text), Modifier.weight(1f), fontSize = 14.sp, lineHeight = 20.sp, color = color)
                }
                is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(WordBlue))
                    Text(mdInline(b.text), Modifier.padding(start = 8.dp), fontSize = 14.sp, fontStyle = FontStyle.Italic, color = color)
                }
                is MdBlock.Table -> {
                    val cols = b.rows.maxOfOrNull { it.size } ?: 0
                    Column(Modifier.horizontalScroll(rememberScrollState()).border(1.dp, SheetLine, RoundedCornerShape(6.dp))) {
                        b.rows.forEachIndexed { r, row ->
                            Row(Modifier.background(if (r == 0) tint(WordBlue, 0.14f) else Color.Transparent)) {
                                for (c in 0 until cols) {
                                    Text(
                                        mdInline(row.getOrElse(c) { "" }), Modifier.width(112.dp).padding(horizontal = 8.dp, vertical = 5.dp),
                                        fontSize = 13.sp, fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal, color = color,
                                    )
                                }
                            }
                            if (r < b.rows.size - 1) HorizontalDivider(color = SheetLine)
                        }
                    }
                }
            }
        }
    }
}
