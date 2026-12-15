package com.northcity.dialog.render

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer

data class StyledChar(
    val ch: Char,
    val color: TextColor,
    val bold: Boolean = false,
    val italic: Boolean = false
) {
    val widthPx: Int get() = FontMetrics.charWidth(ch, bold)
}

object FontMetrics {
    val SPACES_FONT: Key = Key.key("luxtw", "spaces")
    private val LEGACY_AMP_REGEX = Regex("&[0-9a-fk-orA-FK-OR]")

    fun charWidth(c: Char, bold: Boolean = false): Int {
        val base = when (c) {
            '!', ',', '.', ':', ';', 'i', '|' -> 2
            '\'', '`', 'l' -> 3
            ' ', '"', '(', ')', '*', 'I', '[', ']', 't', '{', '}' -> 4
            '<', '>', 'f', 'k' -> 5
            '@', '~' -> 7
            else -> 6
        }
        return if (bold && c != ' ') base + 1 else base
    }

    fun styledWidth(chars: List<StyledChar>): Int {
        var total = 0
        for (sc in chars) total += sc.widthPx
        return total
    }

    private val NEG_SHIFTS = listOf(
        512 to '\uF009', 256 to '\uF008', 128 to '\uF007', 64 to '\uF006', 32 to '\uF005',
        16 to '\uF004', 8 to '\uF003', 4 to '\uF002', 2 to '\uF001', 1 to '\uF000'
    )
    private val POS_SHIFTS = listOf(
        512 to '\uF109', 256 to '\uF108', 128 to '\uF107', 64 to '\uF106', 32 to '\uF105',
        16 to '\uF104', 8 to '\uF103', 4 to '\uF102', 2 to '\uF101', 1 to '\uF100'
    )

    fun space(pixels: Int): Component {
        if (pixels == 0) return Component.empty()
        val sb = StringBuilder()
        var remaining = kotlin.math.abs(pixels)
        val table = if (pixels < 0) NEG_SHIFTS else POS_SHIFTS

        for ((value, glyph) in table) {
            while (remaining >= value) {
                sb.append(glyph)
                remaining -= value
            }
        }
        return Component.text(sb.toString())
            .font(SPACES_FONT)
            .shadowColor(ShadowColor.none())
    }

    fun parseStyled(raw: String, defaultColor: TextColor, defaultBold: Boolean = false): List<StyledChar> {
        val trimmed = raw.replace("\r\n", " ").replace("\n", " ").trim()
        if (trimmed.isEmpty()) return emptyList()

        val root: Component = when {
            trimmed.contains('§') -> LegacyComponentSerializer.legacySection().deserialize(trimmed)
            LEGACY_AMP_REGEX.containsMatchIn(trimmed) -> LegacyComponentSerializer.legacyAmpersand().deserialize(trimmed)
            trimmed.contains('<') && trimmed.contains('>') -> runCatching {
                MiniMessage.miniMessage().deserialize(trimmed)
            }.getOrElse { Component.text(trimmed) }
            else -> Component.text(trimmed)
        }

        val result = mutableListOf<StyledChar>()
        flattenComponent(root, defaultColor, defaultBold, false, result)
        return result
    }

    private fun flattenComponent(
        comp: Component,
        parentColor: TextColor,
        parentBold: Boolean,
        parentItalic: Boolean,
        out: MutableList<StyledChar>
    ) {
        val color = comp.color() ?: parentColor
        val bold = when (comp.decoration(TextDecoration.BOLD)) {
            TextDecoration.State.TRUE -> true
            TextDecoration.State.FALSE -> false
            TextDecoration.State.NOT_SET -> parentBold
        }
        val italic = when (comp.decoration(TextDecoration.ITALIC)) {
            TextDecoration.State.TRUE -> true
            TextDecoration.State.FALSE -> false
            TextDecoration.State.NOT_SET -> parentItalic
        }

        if (comp is TextComponent) {
            for (ch in comp.content()) {
                val safeChar = if (ch.code in 32..126) ch else ' '
                out.add(StyledChar(safeChar, color, bold, italic))
            }
        }
        for (child in comp.children()) {
            flattenComponent(child, color, bold, italic, out)
        }
    }

    fun wrapStyledLines(chars: List<StyledChar>, maxWidthPx: Int, maxLines: Int = 3): List<List<StyledChar>> {
        if (chars.isEmpty()) return emptyList()

        val words = mutableListOf<List<StyledChar>>()
        var currentWord = mutableListOf<StyledChar>()
        for (sc in chars) {
            if (sc.ch == ' ') {
                if (currentWord.isNotEmpty()) {
                    words.add(currentWord)
                    currentWord = mutableListOf()
                }
            } else {
                currentWord.add(sc)
            }
        }
        if (currentWord.isNotEmpty()) words.add(currentWord)

        val lines = mutableListOf<List<StyledChar>>()
        var currentLine = mutableListOf<StyledChar>()
        var currentWidth = 0

        for (word in words) {
            val safeWord = truncateStyled(word, maxWidthPx)
            val wordWidth = styledWidth(safeWord)
            val spaceWidth = if (currentLine.isEmpty()) 0 else charWidth(' ')

            if (currentWidth + spaceWidth + wordWidth <= maxWidthPx) {
                if (currentLine.isNotEmpty()) {
                    currentLine.add(StyledChar(' ', safeWord.first().color))
                    currentWidth += spaceWidth
                }
                currentLine.addAll(safeWord)
                currentWidth += wordWidth
            } else {
                if (currentLine.isNotEmpty()) {
                    lines.add(currentLine)
                    if (lines.size >= maxLines) return lines
                }
                currentLine = safeWord.toMutableList()
                currentWidth = wordWidth
            }
        }
        if (currentLine.isNotEmpty() && lines.size < maxLines) {
            lines.add(currentLine)
        }
        return lines
    }

    fun truncateStyled(chars: List<StyledChar>, maxWidthPx: Int): List<StyledChar> {
        if (styledWidth(chars) <= maxWidthPx) return chars
        val ellipsisWidth = charWidth('.') * 2
        val limit = (maxWidthPx - ellipsisWidth).coerceAtLeast(0)
        val out = mutableListOf<StyledChar>()
        var width = 0
        for (sc in chars) {
            if (width + sc.widthPx > limit) break
            out.add(sc)
            width += sc.widthPx
        }
        val tailColor = out.lastOrNull()?.color ?: chars.first().color
        val tailBold = out.lastOrNull()?.bold ?: false
        out.add(StyledChar('.', tailColor, tailBold))
        out.add(StyledChar('.', tailColor, tailBold))
        return out
    }

    fun toComponent(chars: List<StyledChar>, fontKey: Key): Component {
        if (chars.isEmpty()) return Component.empty()
        val builder = Component.text()

        var runStart = 0
        while (runStart < chars.size) {
            val first = chars[runStart]
            val sb = StringBuilder()
            sb.append(first.ch)
            var idx = runStart + 1
            while (idx < chars.size) {
                val next = chars[idx]
                if (next.color == first.color && next.bold == first.bold && next.italic == first.italic) {
                    sb.append(next.ch)
                    idx++
                } else {
                    break
                }
            }

            val part = Component.text(sb.toString())
                .font(fontKey)
                .color(first.color)
                .decoration(TextDecoration.BOLD, first.bold)
                .decoration(TextDecoration.ITALIC, first.italic)
            builder.append(part)
            runStart = idx
        }
        return builder.build()
    }
}
