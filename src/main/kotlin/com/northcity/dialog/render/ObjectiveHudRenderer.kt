package com.northcity.dialog.render

import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.quest.ObjectiveManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.entity.Player

object ObjectiveHudRenderer {
    private val HUD_FONT = Key.key("luxtw", "hud")
    private val TITLE_FONT = Key.key("luxtw", "quest_title")
    private val OBJ_FONTS = listOf(
        Key.key("luxtw", "quest_obj_1"),
        Key.key("luxtw", "quest_obj_2"),
        Key.key("luxtw", "quest_obj_3")
    )

    private const val FRAME_GLYPH = '\uE080'
    private const val FRAME_WIDTH = 144

    private val TITLE_COLOR = TextColor.color(0xFCC860)
    private val ACTIVE_OBJ_COLOR = TextColor.color(0xE8EEF5)
    private val DONE_OBJ_COLOR = TextColor.color(0x5BFF82)

    fun composeFor(player: Player, inDialogue: Boolean = false): Component {
        val cfg = DialogConfig.objectivesHud
        if (!cfg.enabled) return Component.empty()
        if (inDialogue && cfg.hideDuringDialogue) return Component.empty()

        val quest = ObjectiveManager.getQuest(player.uniqueId) ?: return Component.empty()
        val builder = Component.text()
        val boxX = cfg.offsetX

        val frameComp = Component.text(FRAME_GLYPH.toString())
            .font(HUD_FONT)
            .color(NamedTextColor.WHITE)
            .shadowColor(ShadowColor.none())
        builder.append(drawAt(boxX, FRAME_WIDTH + 1, frameComp))

        val titleChars = FontMetrics.truncateStyled(
            FontMetrics.parseStyled(PlatformHooks.resolvePlaceholders(player, quest.title), defaultColor = TITLE_COLOR, defaultBold = true),
            maxWidthPx = 116
        )
        if (titleChars.isNotEmpty()) {
            builder.append(drawAt(boxX + 19, FontMetrics.styledWidth(titleChars), FontMetrics.toComponent(titleChars, TITLE_FONT)))
        }

        for (i in quest.objectives.indices.take(3)) {
            val obj = quest.objectives[i]
            val col = if (obj.completed) DONE_OBJ_COLOR else ACTIVE_OBJ_COLOR
            val lineChars = FontMetrics.truncateStyled(
                FontMetrics.parseStyled(PlatformHooks.resolvePlaceholders(player, obj.displayLine()), defaultColor = col),
                maxWidthPx = 128
            )
            if (lineChars.isNotEmpty()) {
                builder.append(drawAt(boxX + 9, FontMetrics.styledWidth(lineChars), FontMetrics.toComponent(lineChars, OBJ_FONTS[i])))
            }
        }

        return builder.build()
    }

    private fun drawAt(offsetX: Int, advanceWidth: Int, content: Component): Component {
        return Component.text()
            .append(FontMetrics.space(offsetX))
            .append(content)
            .append(FontMetrics.space(-(offsetX + advanceWidth)))
            .build()
    }
}
