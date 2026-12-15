package com.northcity.dialog.config

import com.northcity.dialog.theme.DialogTheme
import com.northcity.dialog.theme.FreezeMode
import net.kyori.adventure.text.format.TextColor
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File

object DialogConfig {
    @Volatile
    var baseTheme: DialogTheme = DialogTheme.NORTH_CITY
        private set

    @Volatile
    private var npcOverrides: Map<String, DialogTheme> = emptyMap()

    fun load(plugin: Plugin) {
        val file = File(plugin.dataFolder, "config.yml")
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            file.writeText(DEFAULT_YAML, Charsets.UTF_8)
        }

        val yaml = YamlConfiguration.loadConfiguration(file)
        val base = DialogTheme(
            showFog = yaml.getBoolean("hud.show-fog", true),
            showPortrait = yaml.getBoolean("hud.show-portrait", true),
            nameColor = parseHex(yaml.getString("colors.name"), 0xFCC860),
            textColor = parseHex(yaml.getString("colors.text"), 0xE8EEF5),
            optionColor = parseHex(yaml.getString("colors.option"), 0xA8B5C8),
            selectedOptionColor = parseHex(yaml.getString("colors.selected-option"), 0xFFF3D1),
            typingTicksPerChar = yaml.getInt("behavior.typing-ticks-per-char", 1).coerceIn(1, 20),
            maxRangeBlocks = yaml.getDouble("behavior.max-range-blocks", 4.0).coerceIn(1.5, 64.0),
            freezeMode = FreezeMode.parse(yaml.getString("behavior.freeze-mode")),
            hideChat = yaml.getBoolean("behavior.hide-chat", true),
            allowSneakExit = yaml.getBoolean("behavior.allow-sneak-exit", true),
            scrollCooldownMs = yaml.getLong("behavior.scroll-cooldown-ms", 110L).coerceIn(0L, 1000L),
            bedrockFallback = yaml.getBoolean("behavior.bedrock-fallback", true),
            typingSound = yaml.getString("sounds.typing") ?: "luxtw:dialog.type",
            scrollSound = yaml.getString("sounds.scroll") ?: "luxtw:dialog.scroll",
            confirmSound = yaml.getString("sounds.confirm") ?: "luxtw:dialog.confirm",
            soundVolume = yaml.getDouble("sounds.volume", 0.65).toFloat().coerceIn(0.0f, 2.0f)
        )
        baseTheme = base

        val overrides = mutableMapOf<String, DialogTheme>()
        val section = yaml.getConfigurationSection("npc-overrides")
        if (section != null) {
            for (key in section.getKeys(false)) {
                val sub = section.getConfigurationSection(key) ?: continue
                val parsedGlyph = parseUnicodeChar(sub.getString("portrait-glyph")) ?: base.portraitGlyph
                val overrideTheme = base.copy(
                    id = key.lowercase(),
                    showPortrait = sub.getBoolean("show-portrait", base.showPortrait),
                    portraitGlyph = parsedGlyph,
                    nameColor = if (sub.contains("name-color")) parseHex(sub.getString("name-color"), base.nameColor.value()) else base.nameColor,
                    freezeMode = if (sub.contains("freeze-mode")) FreezeMode.parse(sub.getString("freeze-mode")) else base.freezeMode,
                    typingTicksPerChar = sub.getInt("typing-ticks-per-char", base.typingTicksPerChar).coerceIn(1, 20)
                )
                overrides[normalizeKey(key)] = overrideTheme
            }
        }
        npcOverrides = overrides
    }

    fun themeForSpeaker(speakerName: String): DialogTheme =
        npcOverrides[normalizeKey(speakerName)] ?: baseTheme

    fun overrideCount(): Int = npcOverrides.size

    fun parseHex(raw: String?, fallback: Int): TextColor {
        if (raw.isNullOrBlank()) return TextColor.color(fallback)
        val cleaned = raw.trim().removePrefix("#")
        return runCatching { TextColor.color(cleaned.toInt(16)) }.getOrDefault(TextColor.color(fallback))
    }

    fun parseUnicodeChar(raw: String?): Char? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("\\u", ignoreCase = true) && trimmed.length == 6) {
            return runCatching { trimmed.substring(2).toInt(16).toChar() }.getOrNull()
        }
        if (trimmed.startsWith("0x", ignoreCase = true)) {
            return runCatching { trimmed.substring(2).toInt(16).toChar() }.getOrNull()
        }
        return trimmed.firstOrNull()
    }

    private fun normalizeKey(raw: String): String =
        raw.replace(Regex("§[0-9a-fk-orA-FK-OR]"), "")
            .replace(Regex("<[^>]+>"), "")
            .trim()
            .lowercase()

    private val DEFAULT_YAML = """
        # ============================================
        # NorthCityDialog Configuration (Paper 1.21.4)
        # Reload live in-game via: /ncdialog reload
        # ============================================
        hud:
          show-fog: true
          show-portrait: true

        colors:
          name: "#FCC860"
          text: "#E8EEF5"
          option: "#A8B5C8"
          selected-option: "#FFF3D1"

        behavior:
          # 1 = fast RPG typing (20 chars/sec), 2 = medium (10 chars/sec)
          typing-ticks-per-char: 1
          # Auto-closes dialogue if player walks farther than this distance
          max-range-blocks: 4.0
          # Options: POSITION (blocks walking safely), SLOWNESS, NONE
          freeze-mode: "POSITION"
          # Temporarily hides incoming chat while in dialogue
          hide-chat: true
          # Press Shift to exit dialogue
          allow-sneak-exit: true
          # Mouse wheel scroll cooldown in ms
          scroll-cooldown-ms: 110
          # Automatically switches Bedrock (Geyser/Floodgate) players to clean text UI
          bedrock-fallback: true

        sounds:
          typing: "luxtw:dialog.type"
          scroll: "luxtw:dialog.scroll"
          confirm: "luxtw:dialog.confirm"
          volume: 0.65

        npc-overrides:
          "Officer Marcus":
            show-portrait: true
            name-color: "#FCC860"
          "Sewer Technician":
            show-portrait: true
            name-color: "#58B8C2"
    """.trimIndent() + "\n"
}
