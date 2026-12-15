package com.northcity.dialog.command

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.command.TabCompleter
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin

class NorthCityCommand(private val plugin: Plugin) : CommandExecutor, TabCompleter {

    private val accent = TextColor.color(0xFCC860)

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!sender.hasPermission("northcity.dialog.admin") && !sender.isOp) {
            sender.sendMessage(Component.text("You don't have permission to use /ncdialog.", NamedTextColor.RED))
            return true
        }

        when (args.firstOrNull()?.lowercase()) {
            "test" -> {
                if (sender !is Player) {
                    sender.sendMessage(Component.text("Run /ncdialog test in-game as a player.", NamedTextColor.RED))
                    return true
                }
                if (!DialogueRegistry.start(plugin, sender, "marcus")) {
                    sender.sendMessage(Component.text("Could not load default 'marcus' dialogue.", NamedTextColor.RED))
                }
            }

            "start" -> {
                if (args.size < 3) {
                    sender.sendMessage(Component.text("Usage: /ncdialog start <player> <dialogue_id> [page]", NamedTextColor.YELLOW))
                    return true
                }
                val target = Bukkit.getPlayerExact(args[1])
                if (target == null) {
                    sender.sendMessage(Component.text("Player '${args[1]}' is not online.", NamedTextColor.RED))
                    return true
                }
                val dialogId = args[2]
                val pageId = args.getOrNull(3)
                if (!DialogueRegistry.start(plugin, target, dialogId, pageId)) {
                    sender.sendMessage(Component.text("Dialogue '$dialogId' not found. Use /ncdialog list.", NamedTextColor.RED))
                }
            }

            "say" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog say <player> <speaker_with_underscores> <text...>", NamedTextColor.YELLOW))
                    return true
                }
                val target = Bukkit.getPlayerExact(args[1])
                if (target == null) {
                    sender.sendMessage(Component.text("Player '${args[1]}' is not online.", NamedTextColor.RED))
                    return true
                }
                val speaker = args[2].replace('_', ' ')
                val text = args.drop(3).joinToString(" ")
                val theme = DialogConfig.themeForSpeaker(speaker)
                val session = DialogSession(
                    player = target,
                    theme = theme,
                    rawSpeakerName = speaker,
                    rawText = text,
                    rawOptions = emptyList(),
                    origin = target.location.clone(),
                    onSelectOption = {},
                    onAdvance = {},
                    onCancel = {}
                )
                DialogManager.start(session)
            }

            "moneyfx" -> {
                // Supports:
                //   /ncdialog moneyfx <cash|bank> <+amount|-amount>          (for self)
                //   /ncdialog moneyfx <player> <cash|bank> <+amount|-amount> (for any player / console / Typewriter)
                val target: Player?
                val slotArg: String
                val amountArg: String

                if (args.size >= 4) {
                    target = Bukkit.getPlayerExact(args[1])
                    slotArg = args[2]
                    amountArg = args[3]
                } else if (args.size == 3 && sender is Player) {
                    target = sender
                    slotArg = args[1]
                    amountArg = args[2]
                } else {
                    sender.sendMessage(
                        Component.text("Usage: ", accent)
                            .append(Component.text("/ncdialog moneyfx [player] <cash|bank> <+300|-50>", NamedTextColor.WHITE))
                    )
                    return true
                }

                if (target == null) {
                    sender.sendMessage(Component.text("Target player is not online.", NamedTextColor.RED))
                    return true
                }

                val slot = when (slotArg.lowercase()) {
                    "cash" -> MoneySlot.CASH
                    "bank" -> MoneySlot.BANK
                    else -> {
                        sender.sendMessage(Component.text("Slot must be 'cash' or 'bank'.", NamedTextColor.RED))
                        return true
                    }
                }

                val delta = amountArg.replace("$", "").replace(",", "").toDoubleOrNull()
                if (delta == null || delta == 0.0) {
                    sender.sendMessage(Component.text("Invalid amount '$amountArg'. Example: +300 or -50", NamedTextColor.RED))
                    return true
                }

                MoneyEffectManager.triggerEffect(target, slot, delta)
                DialogManager.refreshPlayerNow(target)
            }

            "close" -> {
                val target = if (args.size >= 2) Bukkit.getPlayerExact(args[1]) else (sender as? Player)
                if (target == null) {
                    sender.sendMessage(Component.text("Specify an online player: /ncdialog close <player>", NamedTextColor.RED))
                    return true
                }
                DialogManager.end(target.uniqueId, clearVisuals = true)
            }

            "list" -> {
                val list = DialogueRegistry.ids()
                sender.sendMessage(
                    Component.text("[NorthCityDialog] ", accent)
                        .append(Component.text("Loaded dialogues (${list.size}): ${list.joinToString(", ")}", NamedTextColor.WHITE))
                )
            }

            "reload" -> {
                DialogConfig.load(plugin)
                DialogueRegistry.loadAll(plugin)
                MoneyHook.refreshHooks()
                DialogManager.refreshIdleMoneyHuds()
                sender.sendMessage(
                    Component.text("[NorthCityDialog] ", accent)
                        .append(Component.text("Reloaded config.yml, Money HUD & ${DialogueRegistry.count()} dialogue(s).", NamedTextColor.GREEN))
                )
            }

            "status" -> {
                val mCfg = DialogConfig.moneyHud
                val moneySummary = if (sender is Player) {
                    val c = MoneyHook.getFormattedBalance(sender, mCfg.cashPlaceholder, mCfg.cashUseVaultFallback, mCfg.currencySymbol, mCfg.compactFormat)
                    val b = MoneyHook.getFormattedBalance(sender, mCfg.bankPlaceholder, mCfg.bankUseVaultFallback, mCfg.currencySymbol, mCfg.compactFormat)
                    " | Cash: $c | Bank: $b"
                } else ""
                sender.sendMessage(
                    Component.text("[NorthCityDialog v1.3.0] ", accent)
                        .append(Component.text("Vault: ${MoneyHook.isVaultConnected()} | PAPI: ${MoneyHook.isPlaceholderApiConnected()} | FX: ${mCfg.effectsEnabled}$moneySummary", NamedTextColor.GRAY))
                )
            }

            else -> {
                sender.sendMessage(
                    Component.text("Usage: ", accent)
                        .append(Component.text("/ncdialog <test|start|say|moneyfx|close|list|reload|status>", NamedTextColor.WHITE))
                )
            }
        }
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>
    ): MutableList<String> {
        return when (args.size) {
            1 -> listOf("test", "start", "say", "moneyfx", "close", "list", "reload", "status")
                .filter { it.startsWith(args[0], ignoreCase = true) }
                .toMutableList()
            2 -> when (args[0].lowercase()) {
                "start", "say", "close" -> Bukkit.getOnlinePlayers().map { it.name }
                    .filter { it.startsWith(args[1], ignoreCase = true) }
                    .toMutableList()
                "moneyfx" -> (listOf("cash", "bank") + Bukkit.getOnlinePlayers().map { it.name })
                    .filter { it.startsWith(args[1], ignoreCase = true) }
                    .toMutableList()
                else -> mutableListOf()
            }
            3 -> when (args[0].lowercase()) {
                "start" -> DialogueRegistry.ids()
                    .filter { it.startsWith(args[2], ignoreCase = true) }
                    .toMutableList()
                "moneyfx" -> if (args[1].lowercase() in listOf("cash", "bank")) {
                    listOf("+300", "-50", "+1500", "-120").filter { it.startsWith(args[2]) }.toMutableList()
                } else {
                    listOf("cash", "bank").filter { it.startsWith(args[2], ignoreCase = true) }.toMutableList()
                }
                else -> mutableListOf()
            }
            4 -> if (args[0].equals("moneyfx", ignoreCase = true)) {
                listOf("+300", "-50", "+1500", "-120").filter { it.startsWith(args[3]) }.toMutableList()
            } else mutableListOf()
            else -> mutableListOf()
        }
    }
}
