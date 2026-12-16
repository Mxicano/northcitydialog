package com.northcity.dialog.gameplay

import com.northcity.dialog.compat.PlatformHooks
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import net.kyori.adventure.title.Title
import org.bukkit.entity.Player
import java.time.Duration

object CinematicTitleManager {
    private val TITLE_FONT = Key.key("luxtw", "cinematic_title")
    private val SUB_FONT = Key.key("luxtw", "cinematic_sub")
    private val DEFAULT_GOLD = TextColor.color(0xFCC860)

    /**
     * Renders a sleek custom-font Cinematic Title & Subtitle synced with Typewriter cutscenes!
     * Supports Hex MiniMessage (<#FCC860>TEXT) OR legacy color codes (&eTEXT) OR plain text.
     */
    fun show(
        player: Player,
        rawTitle: String,
        rawSubtitle: String,
        fadeInTicks: Int = 10,
        stayTicks: Int = 60,
        fadeOutTicks: Int = 15
    ) {
        val resolvedTitle = PlatformHooks.resolvePlaceholders(player, rawTitle).trim()
        val resolvedSub = PlatformHooks.resolvePlaceholders(player, rawSubtitle).trim()

        val titleComp = parseRich(resolvedTitle, DEFAULT_GOLD).font(TITLE_FONT)
        val subComp = if (resolvedSub.isNotEmpty()) {
            parseRich(resolvedSub, NamedTextColor.WHITE).font(SUB_FONT)
        } else {
            Component.empty()
        }

        val times = Title.Times.times(
            Duration.ofMillis(fadeInTicks.coerceAtLeast(0) * 50L),
            Duration.ofMillis(stayTicks.coerceAtLeast(1) * 50L),
            Duration.ofMillis(fadeOutTicks.coerceAtLeast(0) * 50L)
        )
        player.showTitle(Title.title(titleComp, subComp, times))
    }

    private fun parseRich(raw: String, defaultColor: TextColor): Component {
        if (raw.isEmpty()) return Component.empty()
        return when {
            raw.contains('<') && raw.contains('>') -> runCatching {
                MiniMessage.miniMessage().deserialize(raw)
            }.getOrElse { Component.text(raw, defaultColor) }
            raw.contains('&') -> LegacyComponentSerializer.legacyAmpersand().deserialize(raw)
            raw.contains('§') -> LegacyComponentSerializer.legacySection().deserialize(raw)
            else -> Component.text(raw, defaultColor)
        }
    }
}
