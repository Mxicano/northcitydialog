package com.northcity.dialog.dialogue

import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.theme.DialogTheme
import com.northcity.dialog.theme.FreezeMode
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.io.File

data class DialogueOption(
    val id: String,
    val text: String,
    val permission: String?,
    val gotoPage: String?,
    val replyText: String?,
    val commands: List<String>,
    val delayTicks: Long
)

data class DialoguePage(
    val id: String,
    val text: String,
    val gotoPage: String?,
    val commands: List<String>,
    val options: List<DialogueOption>
)

data class DialogueDefinition(
    val id: String,
    val speaker: String,
    val startPage: String,
    val theme: DialogTheme,
    val pages: Map<String, DialoguePage>
)

object DialogueRegistry {
    @Volatile
    private var dialogues: Map<String, DialogueDefinition> = emptyMap()

    fun loadAll(plugin: Plugin) {
        val dir = File(plugin.dataFolder, "dialogues")
        if (!dir.exists()) {
            dir.mkdirs()
            File(dir, "marcus.yml").writeText(DEFAULT_MARCUS_YML, Charsets.UTF_8)
            File(dir, "sewer_tech.yml").writeText(DEFAULT_SEWER_YML, Charsets.UTF_8)
        }

        val loaded = mutableMapOf<String, DialogueDefinition>()
        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".yml") || f.name.endsWith(".yaml")) } ?: emptyArray()

        for (file in files) {
            runCatching {
                val def = parseFile(file)
                if (def != null) {
                    loaded[def.id.lowercase()] = def
                }
            }.onFailure { err ->
                plugin.logger.warning("Failed to load dialogue ${file.name}: ${err.message}")
            }
        }
        dialogues = loaded
    }

    fun get(id: String): DialogueDefinition? = dialogues[id.lowercase()]

    fun ids(): List<String> = dialogues.keys.sorted()

    fun count(): Int = dialogues.size

    fun start(plugin: Plugin, player: Player, dialogueId: String, pageId: String? = null): Boolean {
        val def = get(dialogueId) ?: return false
        val targetPage = pageId ?: def.startPage
        openPage(plugin, player, def, targetPage)
        return true
    }

    private fun openPage(plugin: Plugin, player: Player, def: DialogueDefinition, pageId: String) {
        val page = def.pages[pageId] ?: return

        val visibleOptions = page.options.filter { opt ->
            opt.permission.isNullOrBlank() || player.isOp || player.hasPermission(opt.permission)
        }

        val session = DialogSession(
            player = player,
            theme = def.theme,
            rawSpeakerName = def.speaker,
            rawText = page.text,
            rawOptions = visibleOptions.map { it.text },
            origin = player.location.clone(),
            onSelectOption = { idx ->
                val chosen = visibleOptions.getOrNull(idx) ?: return@DialogSession
                runCommands(plugin, player, chosen.commands, chosen.delayTicks)
                when {
                    !chosen.gotoPage.isNullOrBlank() && def.pages.containsKey(chosen.gotoPage) -> {
                        openPage(plugin, player, def, chosen.gotoPage)
                    }
                    !chosen.replyText.isNullOrBlank() -> {
                        val replySession = DialogSession(
                            player = player,
                            theme = def.theme,
                            rawSpeakerName = def.speaker,
                            rawText = chosen.replyText,
                            rawOptions = emptyList(),
                            origin = player.location.clone(),
                            onSelectOption = {},
                            onAdvance = {},
                            onCancel = {}
                        )
                        DialogManager.start(replySession)
                    }
                }
            },
            onAdvance = {
                runCommands(plugin, player, page.commands, 0L)
                if (!page.gotoPage.isNullOrBlank() && def.pages.containsKey(page.gotoPage)) {
                    openPage(plugin, player, def, page.gotoPage)
                }
            },
            onCancel = {}
        )
        DialogManager.start(session)
    }

    private fun runCommands(plugin: Plugin, player: Player, commands: List<String>, delayTicks: Long) {
        if (commands.isEmpty()) return
        val runner = Runnable {
            for (raw in commands) {
                val cmd = PlatformHooks.resolvePlaceholders(player, raw).removePrefix("/").trim()
                if (cmd.isNotEmpty()) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
                }
            }
        }
        if (delayTicks > 0L) {
            Bukkit.getScheduler().runTaskLater(plugin, runner, delayTicks)
        } else {
            runner.run()
        }
    }

    private fun parseFile(file: File): DialogueDefinition? {
        val yaml = YamlConfiguration.loadConfiguration(file)
        val id = file.nameWithoutExtension.lowercase()
        val speaker = yaml.getString("speaker") ?: id
        val base = DialogConfig.themeForSpeaker(speaker)

        val theme = base.copy(
            id = id,
            showPortrait = yaml.getBoolean("show-portrait", base.showPortrait),
            portraitGlyph = DialogConfig.parseUnicodeChar(yaml.getString("portrait-glyph")) ?: base.portraitGlyph,
            nameColor = if (yaml.contains("name-color")) DialogConfig.parseHex(yaml.getString("name-color"), base.nameColor.value()) else base.nameColor,
            freezeMode = if (yaml.contains("freeze-mode")) FreezeMode.parse(yaml.getString("freeze-mode")) else base.freezeMode,
            maxRangeBlocks = yaml.getDouble("max-range", base.maxRangeBlocks),
            typingTicksPerChar = yaml.getInt("typing-ticks", base.typingTicksPerChar).coerceIn(1, 20),
            allowSneakExit = yaml.getBoolean("allow-sneak-exit", base.allowSneakExit),
            hideChat = yaml.getBoolean("hide-chat", base.hideChat)
        )

        val pagesSection = yaml.getConfigurationSection("pages") ?: return null
        val pages = LinkedHashMap<String, DialoguePage>()

        for (pageKey in pagesSection.getKeys(false)) {
            val pSec = pagesSection.getConfigurationSection(pageKey) ?: continue
            val linesList = pSec.getStringList("lines")
            val text = if (linesList.isNotEmpty()) linesList.joinToString(" ") else (pSec.getString("text") ?: "...")
            val gotoPage = pSec.getString("goto")
            val pageCommands = pSec.getStringList("commands")

            val options = mutableListOf<DialogueOption>()
            val ansSec = pSec.getConfigurationSection("answers")
            if (ansSec != null) {
                for (ansKey in ansSec.getKeys(false)) {
                    val aSec = ansSec.getConfigurationSection(ansKey) ?: continue
                    options.add(
                        DialogueOption(
                            id = ansKey,
                            text = aSec.getString("text") ?: "Continue",
                            permission = aSec.getString("permission"),
                            gotoPage = aSec.getString("goto"),
                            replyText = aSec.getString("reply"),
                            commands = aSec.getStringList("commands"),
                            delayTicks = aSec.getLong("delay-ticks", 0L).coerceAtLeast(0L)
                        )
                    )
                }
            }

            pages[pageKey] = DialoguePage(
                id = pageKey,
                text = text,
                gotoPage = gotoPage,
                commands = pageCommands,
                options = options
            )
        }

        if (pages.isEmpty()) return null
        val startPage = yaml.getString("start-page")?.takeIf { pages.containsKey(it) } ?: pages.keys.first()
        return DialogueDefinition(id, speaker, startPage, theme, pages)
    }

    private val DEFAULT_MARCUS_YML = """
        # North City Example Dialogue — Trigger via: /ncdialog start %player_name% marcus
        speaker: "Officer Marcus"
        show-portrait: true
        name-color: "#FCC860"
        freeze-mode: "POSITION"
        max-range: 4.0
        typing-ticks: 1
        start-page: "intro_1"

        pages:
          intro_1:
            text: "Welcome to <gold>North City</gold>, %player_name%! Keep your head up around the lower blocks."
            goto: "intro_2"

          intro_2:
            text: "The hospital and local shops are just ahead. Need directions, or did you hear rumors about the <aqua>Sewers</aqua>?"
            answers:
              1:
                text: "Where is the hospital?"
                goto: "hospital_info"
              2:
                text: "Tell me about the Sewers"
                goto: "sewer_info"
              3:
                text: "Thanks, I'll look around"
                reply: "Stay safe out there. Press <yellow>[F]</yellow> to close."

          hospital_info:
            text: "North City Medical is two blocks east, right past the corner pharmacy. Dr. Lena runs the morning shift."
            commands:
              - "playsound minecraft:entity.experience_orb.pickup master %player_name% ~ ~ ~ 0.6 1.2"

          sewer_info:
            text: "The storm drains branch under every street like a spiderweb. Only the <aqua>Sewer Technician</aqua> knows the safe tunnels."
            # Example: you can trigger ANY Typewriter entry or command here!
            # commands:
            #   - "tw trigger sewer_quest_start %player_name%"
    """.trimIndent() + "\n"

    private val DEFAULT_SEWER_YML = """
        # Underground Sewer Example — Trigger via: /ncdialog start %player_name% sewer_tech
        speaker: "Sewer Technician"
        show-portrait: true
        name-color: "#58B8C2"
        freeze-mode: "POSITION"
        max-range: 4.0
        typing-ticks: 1
        start-page: "start"

        pages:
          start:
            text: "These tunnels branch under every block of <gold>North City</gold> like a spiderweb. Stay on the lit paths."
            answers:
              1:
                text: "Show me the safe route"
                reply: "Follow the amber maintenance lamps north — they lead straight up behind the hospital."
              2:
                text: "What's hiding down here?"
                reply: "Smugglers mostly... and locked service gates nobody has opened in years."
              3:
                text: "Head back up"
                reply: "Smart choice. Watch your step on the wet grates."
    """.trimIndent() + "\n"
}
