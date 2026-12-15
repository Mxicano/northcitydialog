package com.northcity.dialog.config

import com.northcity.dialog.theme.DialogTheme
import com.northcity.dialog.theme.FreezeMode
import net.kyori.adventure.text.format.TextColor
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin
import java.io.File

data class MoneyHudConfig(
    val enabled: Boolean = true,
    val offsetX: Int = 94,
    val gapPx: Int = 3,
    val compactFormat: Boolean = true,
    val currencySymbol: String = "$",
    val cashEnabled: Boolean = true,
    val cashPlaceholder: String = "%vault_eco_balance%",
    val cashUseVaultFallback: Boolean = true,
    val bankEnabled: Boolean = true,
    val bankPlaceholder: String = "%vault_eco_bank_balance%",
    val bankUseVaultFallback: Boolean = false,
    val effectsEnabled: Boolean = true,
    val pollIntervalTicks: Int = 4,
    val ticksPerFrame: Int = 2,
    val gainColor: TextColor = TextColor.color(0x5BFF82),
    val lossColor: TextColor = TextColor.color(0xFF5E5E),
    val gainSound: String = "minecraft:entity.experience_orb.pickup",
    val lossSound: String = "minecraft:ui.button.click",
    val effectSoundVolume: Float = 0.45f
)

object DialogConfig {
    @Volatile
    var baseTheme: DialogTheme = DialogTheme.NORTH_CITY
        private set

    @Volatile
    var moneyHud: MoneyHudConfig = MoneyHudConfig()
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
        val defaults = DialogTheme.NORTH_CITY
        val base = DialogTheme(
            showFog = yaml.getBoolean("hud.show-fog", true),
            showPortrait = yaml.getBoolean("hud.show-portrait", true),
            showControlsHint = yaml.getBoolean("hud.show-controls-hint", true),
            nameColor = parseHex(yaml.getString("colors.name"), 0xFCC860),
            textColor = parseHex(yaml.getString("colors.text"), 0xE8EEF5),
            hintColor = parseHex(yaml.getString("colors.hint"), 0x8A98AE),
            optionColor = parseHex(yaml.getString("colors.option"), 0xA8B5C8),
            selectedOptionColor = parseHex(yaml.getString("colors.selected-option"), 0xFFF3D1),
            hintTyping = yaml.getString("hints.typing") ?: defaults.hintTyping,
            hintNext = yaml.getString("hints.next") ?: defaults.hintNext,
            hintOptions = yaml.getString("hints.options") ?: defaults.hintOptions,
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

        moneyHud = MoneyHudConfig(
            enabled = yaml.getBoolean("money-hud.enabled", true),
            offsetX = yaml.getInt("money-hud.offset-x", 94),
            gapPx = yaml.getInt("money-hud.gap-px", 3).coerceIn(0, 20),
            compactFormat = yaml.getBoolean("money-hud.compact-format", true),
            currencySymbol = yaml.getString("money-hud.currency-symbol") ?: "$",
            cashEnabled = yaml.getBoolean("money-hud.cash.enabled", true),
            cashPlaceholder = yaml.getString("money-hud.cash.placeholder") ?: "%vault_eco_balance%",
            cashUseVaultFallback = yaml.getBoolean("money-hud.cash.use-vault-fallback", true),
            bankEnabled = yaml.getBoolean("money-hud.bank.enabled", true),
            bankPlaceholder = yaml.getString("money-hud.bank.placeholder") ?: "%vault_eco_bank_balance%",
            bankUseVaultFallback = yaml.getBoolean("money-hud.bank.use-vault-fallback", false),
            effectsEnabled = yaml.getBoolean("money-hud.effects.enabled", true),
            pollIntervalTicks = yaml.getInt("money-hud.effects.poll-interval-ticks", 4).coerceIn(1, 40),
            ticksPerFrame = yaml.getInt("money-hud.effects.ticks-per-frame", 2).coerceIn(1, 6),
            gainColor = parseHex(yaml.getString("money-hud.effects.gain-color"), 0x5BFF82),
            lossColor = parseHex(yaml.getString("money-hud.effects.loss-color"), 0xFF5E5E),
            gainSound = yaml.getString("money-hud.effects.gain-sound") ?: "minecraft:entity.experience_orb.pickup",
            lossSound = yaml.getString("money-hud.effects.loss-sound") ?: "minecraft:ui.button.click",
            effectSoundVolume = yaml.getDouble("money-hud.effects.sound-volume", 0.45).toFloat().coerceIn(0.0f, 2.0f)
        )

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
          show-controls-hint: true

        # Schedule 1 style Cash & Bank boxes + Rising/Fading Delta FX (+$300 / -$50)
        money-hud:
          enabled: true
          offset-x: 94
          gap-px: 3
          compact-format: true
          currency-symbol: "$"
          cash:
            enabled: true
            placeholder: "%vault_eco_balance%"
            use-vault-fallback: true
          bank:
            enabled: true
            placeholder: "%vault_eco_bank_balance%"
            use-vault-fallback: false
          effects:
            enabled: true
            # How often (in ticks) to check Vault/PlaceholderAPI for balance changes (4 ticks = 0.2s)
            poll-interval-ticks: 4
            # Animation speed: 2 = fast & snappy (0.8s total), 3 = slightly slower (1.2s total)
            ticks-per-frame: 2
            gain-color: "#5BFF82"
            loss-color: "#FF5E5E"
            gain-sound: "minecraft:entity.experience_orb.pickup"
            loss-sound: "minecraft:ui.button.click"
            sound-volume: 0.45

        colors:
          name: "#FCC860"
          text: "#E8EEF5"
          hint: "#8A98AE"
          option: "#A8B5C8"
          selected-option: "#FFF3D1"

        hints:
          typing: "<#FCC860>[F]</#FCC860> Skip   <#4E5B70>|</#4E5B70>   <#FCC860>[Shift]</#FCC860> Exit"
          next: "<#FCC860>[F]</#FCC860> Next   <#4E5B70>|</#4E5B70>   <#FCC860>[Shift]</#FCC860> Exit"
          options: "<#FCC860>[Scroll]</#FCC860> Select  <#4E5B70>|</#4E5B70>  <#FCC860>[F]</#FCC860> Confirm  <#4E5B70>|</#4E5B70>  <#FCC860>[Shift]</#FCC860> Exit"

        behavior:
          typing-ticks-per-char: 1
          max-range-blocks: 4.0
          freeze-mode: "POSITION"
          hide-chat: true
          allow-sneak-exit: true
          scroll-cooldown-ms: 110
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
