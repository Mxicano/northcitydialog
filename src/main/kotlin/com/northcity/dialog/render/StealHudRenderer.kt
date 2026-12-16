package com.northcity.dialog.render

import com.northcity.dialog.steal.StealDifficulty
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.entity.Player

object StealHudRenderer {
    private val HUD_FONT = Key.key("luxtw", "hud")
    private val LABEL_FONT = Key.key("luxtw", "steal_label")

    private const val FRAME_GLYPH = '\uE070'
    private const val FRAME_WIDTH = 160
    private const val TRACK_START_IN_FRAME = 10
    const val TRACK_WIDTH = 140

    private const val MARKER_GLYPH = '\uE075'
    private const val MARKER_WIDTH = 5

    fun compose(
        player: Player,
        itemName: String,
        difficulty: StealDifficulty,
        greenStartPx: Int,
        cursorPx: Int
    ): Component {
        val builder = Component.text()

        // 1. Dark Urban Frame with baked Red Bar (140x8) & Horizontal Track underneath
        val frameX = -(FRAME_WIDTH / 2) // -80
        builder.append(drawGlyphAt(frameX, FRAME_WIDTH + 1, FRAME_GLYPH))

        // 2. Random Green Success Zone placed directly inside the Red Bar
        val trackOriginX = frameX + TRACK_START_IN_FRAME // -70
        val greenX = trackOriginX + greenStartPx
        builder.append(drawGlyphAt(greenX, difficulty.greenWidthPx + 1, difficulty.greenGlyph))

        // 3. Sliding Vertical White Marker Needle spanning Track & Red/Green Bar
        val markerX = trackOriginX + cursorPx - (MARKER_WIDTH / 2)
        builder.append(drawGlyphAt(markerX, MARKER_WIDTH + 1, MARKER_GLYPH))

        // 4. Crisp Prompt Label centered right above the frame
        val rawPrompt = "<#FCC860>[SPACE]</#FCC860> STEAL <#8A98AE>-</#8A98AE> <white>$itemName</white>"
        val styled = FontMetrics.truncateStyled(
            FontMetrics.parseStyled(rawPrompt, defaultColor = TextColor.color(0xE8EEF5)),
            maxWidthPx = 210
        )
        val labelW = FontMetrics.styledWidth(styled)
        val labelX = -(labelW / 2)
        builder.append(drawAt(labelX, labelW, FontMetrics.toComponent(styled, LABEL_FONT)))

        // 5. Keep Schedule 1 Cash & Bank Money HUD seamlessly visible on the right!
        val moneyHud = MoneyHudRenderer.composeFor(player)
        return Component.text().append(builder.build()).append(moneyHud).build()
    }

    private fun drawGlyphAt(offsetX: Int, advanceWidth: Int, glyph: Char): Component {
        val comp = Component.text(glyph.toString())
            .font(HUD_FONT)
            .color(NamedTextColor.WHITE)
            .shadowColor(ShadowColor.none())
        return drawAt(offsetX, advanceWidth, comp)
    }

    private fun drawAt(offsetX: Int, advanceWidth: Int, content: Component): Component {
        return Component.text()
            .append(FontMetrics.space(offsetX))
            .append(content)
            .append(FontMetrics.space(-(offsetX + advanceWidth)))
            .build()
    }
}
