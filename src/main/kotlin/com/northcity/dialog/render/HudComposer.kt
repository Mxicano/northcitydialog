package com.northcity.dialog.render

import com.northcity.dialog.theme.DialogTheme
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor

object HudComposer {
    private val HUD_FONT = Key.key("luxtw", "hud")
    private val NAME_FONT = Key.key("luxtw", "line_name")
    private val LINE_FONTS = listOf(
        Key.key("luxtw", "line_1"),
        Key.key("luxtw", "line_2"),
        Key.key("luxtw", "line_3")
    )
    private val OPT_FONTS = listOf(
        Key.key("luxtw", "opt_1"),
        Key.key("luxtw", "opt_2"),
        Key.key("luxtw", "opt_3")
    )

    fun compose(
        theme: DialogTheme,
        speakerChars: List<StyledChar>,
        fullLines: List<List<StyledChar>>,
        revealedChars: Int,
        options: List<String>,
        selectedIndex: Int,
        showOptions: Boolean
    ): Component {
        val builder = Component.text()

        if (theme.showFog) {
            builder.append(drawGlyphAt(-(theme.fogWidth / 2), theme.fogWidth, theme.fogGlyph))
        }

        builder.append(drawGlyphAt(-(theme.boxWidth / 2), theme.boxWidth, theme.boxGlyph))

        val nameOffsetX = if (theme.showPortrait) {
            builder.append(drawGlyphAt(-124, theme.portraitWidth, theme.portraitFrameGlyph))
            builder.append(drawGlyphAt(-124, theme.portraitWidth, theme.portraitGlyph))
            -86
        } else {
            -118
        }

        val maxNameWidth = if (theme.showPortrait) 182 else 214
        val safeSpeaker = FontMetrics.truncateStyled(speakerChars, maxNameWidth)
        if (safeSpeaker.isNotEmpty()) {
            val nameComp = FontMetrics.toComponent(safeSpeaker, NAME_FONT)
            builder.append(drawAt(nameOffsetX, FontMetrics.styledWidth(safeSpeaker), nameComp))
        }

        var charsLeft = revealedChars
        val textStartX = -116
        for (i in fullLines.indices.take(3)) {
            if (charsLeft <= 0) break
            val line = fullLines[i]
            val visible = if (charsLeft >= line.size) line else line.subList(0, charsLeft)
            charsLeft -= line.size

            if (visible.isNotEmpty()) {
                val lineComp = FontMetrics.toComponent(visible, LINE_FONTS[i])
                builder.append(drawAt(textStartX, FontMetrics.styledWidth(visible), lineComp))
            }
        }

        if (showOptions && options.isNotEmpty()) {
            val boxX = (theme.boxWidth / 2) - theme.answersBoxWidth
            builder.append(drawGlyphAt(boxX, theme.answersBoxWidth, theme.answersBoxGlyph))

            val windowStart = (selectedIndex - 1).coerceIn(0, (options.size - 3).coerceAtLeast(0))
            val visibleOptions = options.drop(windowStart).take(3)

            for (slot in visibleOptions.indices) {
                val actualIdx = windowStart + slot
                val isSelected = actualIdx == selectedIndex
                val defaultCol = if (isSelected) theme.selectedOptionColor else theme.optionColor

                if (isSelected) {
                    val hlGlyph = theme.highlightGlyphs.getOrElse(slot) { theme.highlightGlyphs.first() }
                    builder.append(drawGlyphAt(boxX + 5, theme.highlightWidth, hlGlyph))

                    val cursorGlyph = theme.cursorGlyphs.getOrElse(slot) { theme.cursorGlyphs.first() }
                    builder.append(drawGlyphAt(boxX + 8, theme.cursorWidth, cursorGlyph))
                }

                val rawLabel = "${actualIdx + 1}. ${visibleOptions[slot]}"
                val parsedLabel = FontMetrics.truncateStyled(
                    FontMetrics.parseStyled(rawLabel, defaultCol),
                    maxWidthPx = 108
                )
                val optComp = FontMetrics.toComponent(parsedLabel, OPT_FONTS[slot])
                builder.append(drawAt(boxX + 18, FontMetrics.styledWidth(parsedLabel), optComp))
            }
        }

        return builder.build()
    }

    private fun drawGlyphAt(offsetX: Int, width: Int, glyph: Char): Component {
        val comp = Component.text(glyph.toString())
            .font(HUD_FONT)
            .color(NamedTextColor.WHITE)
            .shadowColor(ShadowColor.none())
        return drawAt(offsetX, width, comp)
    }

    private fun drawAt(offsetX: Int, width: Int, content: Component): Component {
        return Component.text()
            .append(FontMetrics.space(offsetX))
            .append(content)
            .append(FontMetrics.space(-(offsetX + width)))
            .build()
    }
}
