package com.northcity.dialog.command

import com.northcity.dialog.catalog.CatalogMenuManager
import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.catalog.Schedule1Category
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.dialogue.DialogueRegistry
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcRole
import com.northcity.dialog.npc.WaypointGraph
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.AdditiveType
import com.northcity.dialog.farming.SoilType
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.furniture.PlantDecoType
import com.northcity.dialog.furniture.PlantFurnitureManager
import com.northcity.dialog.jobs.JobRegistry
import com.northcity.dialog.property.PropertyManager
import com.northcity.dialog.quest.ObjectiveManager
import com.northcity.dialog.admin.AdminSetupMenuManager
import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.sales.StreetSaleManager
import com.northcity.dialog.util.DatabaseManager
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.gameplay.CinematicTitleManager
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.gameplay.InventoryLockManager
import com.northcity.dialog.gameplay.PlayerResetManager
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.RankUnlockMenuManager
import com.northcity.dialog.progression.StreetRank
import com.northcity.dialog.util.SafeStorage
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.MapAppManager
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.phone.SupplierPaymentStashManager
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.shop.ShopManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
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
        if (!com.northcity.dialog.util.AdminPermissions.isAdmin(sender)) {
            sender.sendMessage(Component.text("You don't have permission to use /ncdialog.", NamedTextColor.RED))
            return true
        }

        when (args.firstOrNull()?.lowercase()) {
            "test" -> {
                if (sender !is Player) return playerOnly(sender)
                if (!DialogueRegistry.start(plugin, sender, "marcus")) {
                    sender.sendMessage(Component.text("Could not load default 'marcus' dialogue.", NamedTextColor.RED))
                }
            }

            "start" -> {
                if (args.size < 3) {
                    sender.sendMessage(Component.text("Usage: /ncdialog start <player> <dialogue_id> [page]", NamedTextColor.YELLOW))
                    return true
                }
                val target = Bukkit.getPlayerExact(args[1]) ?: return notOnline(sender, args[1])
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
                val target = Bukkit.getPlayerExact(args[1]) ?: return notOnline(sender, args[1])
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

            "setup", "admin" -> {
                if (sender !is Player) { playerOnly(sender); return true }
                AdminSetupMenuManager.openDashboard(sender)
            }

            "invlock", "backpack" -> handleInvLockCommand(sender, args)

            "sale", "sales" -> handleSaleCommand(sender, args)

            "rank", "xp" -> handleRankCommand(sender, args)

            "atm" -> handleAtmCommand(sender, args)

            "bank" -> handleBankCommand(sender, args)

            "cinematic", "cin" -> handleCinematicCommand(sender, args)

            "reset", "wipe" -> handleResetCommand(sender, args)

            "intro" -> handleIntroCommand(sender, args)

            "db", "database" -> handleDatabaseCommand(sender, args)

            "customer", "customers" -> handleCustomerAdminCommand(sender, args)

            "phone" -> handlePhoneAdminCommand(sender, args)

            "map" -> handleMapAdminCommand(sender, args)

            "stash", "stashes" -> handleStashCommand(sender, args)

            "meetup", "meetups" -> handleMeetupCommand(sender, args)

            "supplier", "suppliers" -> handleSupplierCommand(sender, args)

            "dealer", "dealers" -> handleDealerCommand(sender, args)

            "shop", "shops" -> handleShopCommand(sender, args)

            "eco", "money" -> handleEcoCommand(sender, args)

            "catalog", "items", "shopitems" -> handleCatalogCommand(sender, args)

            "item" -> handleItemCommand(sender, args)

            "plant", "plants" -> handlePlantCommand(sender, args)

            "quest", "obj" -> handleQuestCommand(sender, args)

            "farm" -> handleFarmCommand(sender, args)

            "machine" -> handleMachineCommand(sender, args)

            "job" -> handleJobCommand(sender, args)

            "prop", "property" -> handlePropertyCommand(sender, args)

            "node" -> handleNodeCommand(sender, args)

            "npc" -> handleNpcCommand(sender, args)

            "trust" -> handleTrustCommand(sender, args)

            "time" -> handlePersonalTimeCommand(sender, args)

            "police" -> {
                if (args.size < 2) {
                    sender.sendMessage(Component.text("Usage: /ncdialog police <investigating|arrest|dead|clear> [player]", NamedTextColor.YELLOW))
                    return true
                }
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) {
                    sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED))
                    return true
                }
                when (args[1].lowercase()) {
                    "investigating", "1" -> PoliceWantedManager.setPhase(target, WantedPhase.INVESTIGATING)
                    "arrest", "under_arrest", "pursuit", "2" -> PoliceWantedManager.setPhase(target, WantedPhase.UNDER_ARREST)
                    "dead", "dead_or_alive", "3" -> PoliceWantedManager.setPhase(target, WantedPhase.WANTED_DEAD_OR_ALIVE)
                    "clear", "none", "0" -> PoliceWantedManager.clearWanted(target)
                    else -> sender.sendMessage(Component.text("Phases: investigating | arrest | dead | clear", NamedTextColor.YELLOW))
                }
            }

            "moneyfx" -> {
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
                    sender.sendMessage(Component.text("Usage: /ncdialog moneyfx [player] <cash|bank> <+300|-50>", NamedTextColor.YELLOW))
                    return true
                }

                if (target == null) return notOnline(sender, args[1])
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
                        .append(Component.text("Dialogues (${list.size}): ${list.joinToString(", ")}", NamedTextColor.WHITE))
                )
            }

            "reload" -> {
                DialogConfig.load(plugin)
                JobRegistry.load(plugin)
                DialogueRegistry.loadAll(plugin)
                MoneyHook.refreshHooks()
                NpcLifeManager.reload(plugin)
                PropertyManager.reload(plugin)
                ShopManager.reload(plugin)
                DealerManager.reload(plugin)
                DialogManager.refreshIdleMoneyHuds()
                sender.sendMessage(
                    Component.text("[NorthCityDialog] ", accent)
                        .append(Component.text("Reloaded config, ${DialogueRegistry.count()} dialogues, ${NpcLifeManager.count()} NPCs & ${WaypointGraph.count()} waypoints.", NamedTextColor.GREEN))
                )
            }

            "status" -> {
                val mCfg = DialogConfig.moneyHud
                val world = (sender as? Player)?.world ?: NpcLifeManager.getPrimaryWorld()
                val day = NpcLifeManager.currentInGameDay(world)
                val extra = if (sender is Player) {
                    val c = MoneyHook.getFormattedBalance(sender, mCfg.cashPlaceholder, mCfg.cashUseVaultFallback, mCfg.currencySymbol, mCfg.compactFormat)
                    val b = MoneyHook.getFormattedBalance(sender, mCfg.bankPlaceholder, mCfg.bankUseVaultFallback, mCfg.currencySymbol, mCfg.compactFormat)
                    val phase = PoliceWantedManager.getPhase(sender.uniqueId)
                    " | Cash: $c | Bank: $b | Police: $phase"
                } else ""
                sender.sendMessage(
                    Component.text("[NorthCityDialog v5.2.0] ", accent)
                        .append(Component.text("Day $day | NPCs: ${NpcLifeManager.count()} | Nodes: ${WaypointGraph.count()} | Vault: ${MoneyHook.isVaultConnected()}$extra", NamedTextColor.GRAY))
                )
            }

            else -> {
                sender.sendMessage(
                    Component.text("Usage: ", accent)
                        .append(Component.text("/ncdialog <setup|invlock|test|start|say|sale|rank|atm|bank|cinematic|reset|intro|db|customer|phone|map|stash|meetup|supplier|dealer|shop|eco|catalog|item|plant|quest|farm|machine|job|prop|node|npc|trust|time|police|moneyfx|close|list|reload|status>", NamedTextColor.WHITE))
                )
            }
        }
        return true
    }


    private fun handleRankCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                sender.sendMessage(
                    Component.text("[Street Ranks (${StreetRank.entries.size})] ", accent, TextDecoration.BOLD)
                        .append(Component.text(RankManager.allRankIds().joinToString(", "), NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "get" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val rank = RankManager.getRank(target.uniqueId)
                val xp = RankManager.getXp(target.uniqueId)
                val pct = RankManager.getProgressPercent(target.uniqueId)
                sender.sendMessage(Component.text("[Rank] ${target.name}: ${rank.displayName} ($xp XP | $pct%)", rank.color))
            }
            "addxp" -> {
                if (args.size < 4) { sender.sendMessage(Component.text("Usage: /ncdialog rank addxp <player> <amount>", NamedTextColor.YELLOW)); return }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val amt = args[3].toIntOrNull() ?: return
                RankManager.addXp(target, amt, "Admin Grant")
                sender.sendMessage(Component.text("[Rank] Granted +$amt XP to ${target.name}.", NamedTextColor.GREEN))
            }
            "set" -> {
                if (args.size < 4) { sender.sendMessage(Component.text("Usage: /ncdialog rank set <player> <rank_id>", NamedTextColor.YELLOW)); return }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val rank = StreetRank.parse(args[3]) ?: run {
                    sender.sendMessage(Component.text("Unknown rank '${args[3]}'. Run /ncdialog rank list.", NamedTextColor.RED))
                    return
                }
                RankManager.setRank(target, rank)
                sender.sendMessage(Component.text("[Rank] Set ${target.name} to ${rank.displayName}.", NamedTextColor.GREEN))
            }
            "unlocks" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val specificRank = StreetRank.parse(args.getOrNull(3)) ?: RankManager.getRank(target.uniqueId)
                RankUnlockMenuManager.openUnlocksGui(target, listOf(specificRank), isLiveRankUp = false)
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog rank <get|set|addxp|unlocks|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handleAtmCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "add" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val id = args.getOrNull(2) ?: run { sender.sendMessage(Component.text("Usage: /ncdialog atm add <id> (Look at a block)", NamedTextColor.YELLOW)); return }
                val loc = sender.getTargetBlockExact(5)?.location ?: sender.location
                val rec = BankManager.addAtm(id, loc)
                sender.sendMessage(Component.text("[ATM] Registered ATM '${rec.id}' at X:${rec.x}, Y:${rec.y}, Z:${rec.z}!", NamedTextColor.GREEN))
            }
            "remove", "delete" -> {
                val id = args.getOrNull(2) ?: return
                if (BankManager.removeAtm(id)) {
                    sender.sendMessage(Component.text("[ATM] Removed ATM '$id'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("ATM '$id' not found.", NamedTextColor.RED))
                }
            }
            "list" -> {
                val list = BankManager.allAtms()
                sender.sendMessage(Component.text("[ATMs (${list.size})] ", accent).append(Component.text(list.joinToString(", ") { "${it.id} (${it.x},${it.y},${it.z})" }, NamedTextColor.WHITE)))
            }
            "open" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                BankManager.openAtmGui(target)
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog atm <add|remove|list|open>", NamedTextColor.YELLOW))
        }
    }

    private fun handleBankCommand(sender: CommandSender, args: Array<out String>) {
        val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
        if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
        BankManager.openBankAppGui(target)
    }

    private fun handleCinematicCommand(sender: CommandSender, args: Array<out String>) {
        if (!args.getOrNull(1).equals("title", ignoreCase = true) || args.size < 7) {
            sender.sendMessage(Component.text("Usage: /ncdialog cinematic title <player|all> <fadeInTicks> <stayTicks> <fadeOutTicks> <Title | Subtitle>", NamedTextColor.YELLOW))
            return
        }
        val targets: List<Player> = if (args[2].equals("all", ignoreCase = true) || args[2] == "@a") {
            Bukkit.getOnlinePlayers().toList()
        } else {
            listOfNotNull(Bukkit.getPlayerExact(args[2]))
        }
        if (targets.isEmpty()) {
            sender.sendMessage(Component.text("No matching online player found.", NamedTextColor.RED))
            return
        }
        val fadeIn = args[3].toIntOrNull() ?: 10
        val stay = args[4].toIntOrNull() ?: 60
        val fadeOut = args[5].toIntOrNull() ?: 15
        val joined = args.drop(6).joinToString(" ")
        val parts = joined.split("|", limit = 2)
        val rawTitle = parts[0].trim()
        val rawSub = parts.getOrNull(1)?.trim() ?: ""
        for (p in targets) {
            CinematicTitleManager.show(p, rawTitle, rawSub, fadeIn, stay, fadeOut)
        }
    }

    private fun handleResetCommand(sender: CommandSender, args: Array<out String>) {
        val targetName = args.getOrNull(1) ?: run {
            sender.sendMessage(Component.text("Usage: /ncdialog reset <player> [nointro]", NamedTextColor.YELLOW))
            return
        }
        val target = Bukkit.getPlayerExact(targetName) ?: run { notOnline(sender, targetName); return }
        val triggerIntro = !args.getOrNull(2).equals("nointro", ignoreCase = true)
        PlayerResetManager.wipePlayerToBrandNew(plugin, target, triggerIntro)
        sender.sendMessage(
            Component.text("[Reset] Completely wiped ${target.name} to a brand-new player! (Trigger first_join_intro: $triggerIntro)", NamedTextColor.GREEN)
        )
    }

    private fun handleIntroCommand(sender: CommandSender, args: Array<out String>) {
        val act = args.getOrNull(1)?.lowercase()
        val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
        if (act == null || target == null) {
            sender.sendMessage(Component.text("Usage: /ncdialog intro <done|reset|status> <player>", NamedTextColor.YELLOW))
            return
        }
        when (act) {
            "start" -> {
                IntroManager.beginIntro(target)
                sender.sendMessage(Component.text("[Intro] Activated Intro Protection & Disconnect-Replay Lock for ${target.name}.", NamedTextColor.GREEN))
            }
            "done" -> {
                IntroManager.completeIntro(target)
                sender.sendMessage(Component.text("[Intro] Marked first_join_intro COMPLETED & lifted protection for ${target.name}.", NamedTextColor.GREEN))
            }
            "reset" -> {
                RankManager.setIntroCompleted(target.uniqueId, false)
                RankManager.setIntroInProgress(target.uniqueId, false)
                sender.sendMessage(Component.text("[Intro] Reset intro flag for ${target.name} (will replay on next join).", NamedTextColor.YELLOW))
            }
            "status" -> {
                val done = RankManager.isIntroCompleted(target.uniqueId)
                val active = IntroManager.isInIntro(target.uniqueId)
                sender.sendMessage(Component.text("[Intro] ${target.name} | completed=$done | in_progress=$active | is_new_player=${!done}", NamedTextColor.WHITE))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog intro <start|done|reset|status> <player>", NamedTextColor.YELLOW))
        }
    }

    private fun handleDatabaseCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "status", null -> {
                val connected = DatabaseManager.isConnected()
                val keys = DatabaseManager.listStoreKeys()
                sender.sendMessage(
                    Component.text("[Database] ", accent, TextDecoration.BOLD)
                        .append(Component.text("Engine: ${DatabaseManager.engineLabel()} | Connected: $connected | Stored Tables/Keys: ${keys.size}", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                if (keys.isNotEmpty()) {
                    sender.sendMessage(Component.text("Keys: ${keys.joinToString(", ")}", NamedTextColor.GRAY))
                }
            }
            "migrate" -> {
                if (!DatabaseManager.isConnected()) {
                    sender.sendMessage(Component.text("[Database] Not connected to SQLite/MySQL. Check database.type in config.yml.", NamedTextColor.RED))
                    return
                }
                val count = SafeStorage.migrateAllLegacyYamls(plugin.dataFolder)
                sender.sendMessage(Component.text("[Database] Migrated $count legacy YAML data file(s) into ${DatabaseManager.engineLabel()}!", NamedTextColor.GREEN))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog db <status|migrate>", NamedTextColor.YELLOW))
        }
    }

    private fun handleCustomerAdminCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val all = CustomerOrderManager.allCustomers()
                sender.sendMessage(Component.text("=== North City Customers (${all.size}) ===", accent, TextDecoration.BOLD))
                for (c in all) {
                    sender.sendMessage(
                        Component.text("• ${c.id} ", NamedTextColor.WHITE)
                            .append(Component.text("(${c.name} • ${c.status.displayName}) ", c.status.color))
                            .append(Component.text("Likes: ${c.favoriteStrain.displayName} [${c.preferredEffects.joinToString(", ")}]", NamedTextColor.GRAY))
                    )
                }
            }
            "spawn" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val cid = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog customer spawn <customer_id>", NamedTextColor.YELLOW))
                    return
                }
                val skinArg = args.getOrNull(3)
                val rec = CustomerOrderManager.spawnCustomerNpc(sender.location, cid, skinArg)
                if (rec == null) {
                    sender.sendMessage(Component.text("Unknown customer '$cid'. Run /ncdialog customer list.", NamedTextColor.RED))
                    return
                }
                sender.sendMessage(Component.text("[Customer] Spawned customer NPC '${rec.customerId}'! Players can hand them a Free Sample to unlock them.", NamedTextColor.GREEN))
            }
            "remove", "delete" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val removed = CustomerOrderManager.removeNearestCustomerNpc(sender.location, 5.0)
                if (removed != null) {
                    sender.sendMessage(Component.text("[Customer] Removed customer NPC '${removed.customerId}'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("No customer NPC found within 5 blocks.", NamedTextColor.RED))
                }
            }
            "unlock" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog customer unlock <player> <customer_id|all>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val cid = args[3].lowercase()
                if (cid == "all") {
                    val count = CustomerOrderManager.unlockAllCustomers(target.uniqueId)
                    sender.sendMessage(Component.text("[Customer] Unlocked $count customer(s) for ${target.name}.", NamedTextColor.GREEN))
                } else {
                    if (CustomerOrderManager.getCustomer(cid) == null) {
                        sender.sendMessage(Component.text("Unknown customer '$cid'.", NamedTextColor.RED))
                        return
                    }
                    CustomerOrderManager.unlockCustomer(target.uniqueId, cid)
                    sender.sendMessage(Component.text("[Customer] Unlocked '$cid' for ${target.name}.", NamedTextColor.GREEN))
                }
            }
            "region" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog customer region <customer_id> <wg_region_id>", NamedTextColor.YELLOW))
                    return
                }
                val cid = args[2]
                val reg = args[3]
                if (CustomerOrderManager.setCustomerRegion(cid, reg)) {
                    sender.sendMessage(Component.text("[Customer] Bound '$cid' to WorldGuard region '$reg'!", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("Unknown customer '$cid'.", NamedTextColor.RED))
                }
            }
            "walktest" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val cid = args.getOrNull(2)
                val ord = CustomerOrderManager.forceTestWalkingOrder(sender, cid)
                if (ord != null) {
                    sender.sendMessage(Component.text("[Walk Test] ${ord.customerName} started walking to '${ord.meetupLabel}'!", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("Could not start walking meetup test.", NamedTextColor.RED))
                }
            }
            "interact" -> {
                val cid = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog customer interact <customer_id> <player>", NamedTextColor.YELLOW))
                    return
                }
                val target = if (args.size >= 4) Bukkit.getPlayerExact(args[3]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                if (!CustomerOrderManager.handleExternalCustomerInteract(target, cid, target.location)) {
                    if (CustomerOrderManager.getCustomer(cid) == null) {
                        sender.sendMessage(Component.text("Unknown customer '$cid'. Run /ncdialog customer list.", NamedTextColor.RED))
                    }
                }
            }
            "spawnfancy" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val cid = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog customer spawnfancy <customer_id> [skin_name_or_url]", NamedTextColor.YELLOW))
                    return
                }
                val skin = args.getOrNull(3)
                if (!FancyNpcsHook.spawnFancyCustomer(sender, cid, skin)) {
                    if (FancyNpcsHook.isAvailable()) {
                        sender.sendMessage(Component.text("Unknown customer '$cid'. Run /ncdialog customer list.", NamedTextColor.RED))
                    }
                    return
                }
                sender.sendMessage(
                    Component.text("[FancyNpcs Customer] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Spawned human FancyNpc '$cid' & linked it for Free Samples, Street Sales & Phone Orders!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "link" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog customer link <fancy_npc_name> <customer_id>", NamedTextColor.YELLOW))
                    return
                }
                val fancyName = args[2]
                val cid = args[3]
                if (!FancyNpcsHook.linkCustomer(fancyName, cid)) {
                    sender.sendMessage(Component.text("Unknown customer '$cid'. Run /ncdialog customer list.", NamedTextColor.RED))
                    return
                }
                sender.sendMessage(
                    Component.text("[FancyNpcs] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Linked FancyNpc '$fancyName' -> Customer '$cid' (Free Samples + Street Sales + Scheduled Orders active!).", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "unlink" -> {
                val fancyName = args.getOrNull(2) ?: return
                if (FancyNpcsHook.unlinkCustomer(fancyName)) {
                    sender.sendMessage(Component.text("[FancyNpcs] Unlinked '$fancyName'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("No FancyNpcs customer link found for '$fancyName'.", NamedTextColor.RED))
                }
            }
            "links" -> {
                val links = FancyNpcsHook.allCustomerLinks()
                sender.sendMessage(
                    Component.text("[FancyNpcs Customer Links (${links.size})] ", accent)
                        .append(Component.text(if (links.isEmpty()) "None" else links.entries.joinToString(", ") { "${it.key}->${it.value}" }, NamedTextColor.WHITE))
                )
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog customer <spawnfancy|link|unlink|links|interact|spawn|unlock|remove|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handlePersonalTimeCommand(sender: CommandSender, args: Array<out String>) {
        val sub = args.getOrNull(1)?.lowercase() ?: "get"
        when (sub) {
            "get", "status" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val st = com.northcity.dialog.phone.PlayerTimeManager.getOrCreate(target.uniqueId)
                val clk = com.northcity.dialog.phone.DayPeriod.formatClock12(st.tickOfDay)
                val status = when {
                    !st.apartmentBought -> "FROZEN (Needs Apartment)"
                    st.needsSleep -> "PAUSED AT 04:00 AM (Needs Sleep)"
                    else -> "RUNNING"
                }
                sender.sendMessage(
                    Component.text("[Personal Clock • ${target.name}] ", accent, TextDecoration.BOLD)
                        .append(Component.text("Day ${st.day} — $clk (${st.tickOfDay} ticks) | $status", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "set" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog time set <player> <HH:MM|ticks>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val tick = args[3].toLongOrNull() ?: NpcLifeManager.parseClockToTick(args[3])
                com.northcity.dialog.phone.PlayerTimeManager.setPlayerClock(target, tickOfDay = tick)
                sender.sendMessage(Component.text("[Personal Clock] Set ${target.name}'s time to ${com.northcity.dialog.phone.DayPeriod.formatClock12(tick)}!", NamedTextColor.GREEN))
            }
            "day" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog time day <player> <dayNumber>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val d = args[3].toLongOrNull()?.coerceAtLeast(1L) ?: return
                com.northcity.dialog.phone.PlayerTimeManager.setPlayerClock(target, day = d)
                sender.sendMessage(Component.text("[Personal Clock] Set ${target.name} to Day $d!", NamedTextColor.GREEN))
            }
            "unlock" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                com.northcity.dialog.phone.PlayerTimeManager.unlockApartmentTime(target, announce = true)
                sender.sendMessage(Component.text("[Personal Clock] Unlocked ${target.name}'s personal clock!", NamedTextColor.GREEN))
            }
            "freeze" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                com.northcity.dialog.phone.PlayerTimeManager.freezeApartmentTime(target)
                sender.sendMessage(Component.text("[Personal Clock] Froze ${target.name} at 07:00 AM.", NamedTextColor.YELLOW))
            }
            "sleep" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                com.northcity.dialog.phone.PlayerTimeManager.forceSleepNextDay(target)
                sender.sendMessage(Component.text("[Personal Clock] Advanced ${target.name} to next morning (07:00 AM)!", NamedTextColor.GREEN))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog time <get|set|day|unlock|freeze|sleep> ...", NamedTextColor.YELLOW))
        }
    }

    private fun handleInvLockCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "status" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val extra = InventoryLockManager.getUnlockedExtraSlots(target.uniqueId)
                val locked = 27 - extra
                val active = InventoryLockManager.shouldEnforceLock(target)
                sender.sendMessage(
                    Component.text("[Inventory Lock] ", accent, TextDecoration.BOLD)
                        .append(Component.text("${target.name}: Active=$active | Hotbar=9 | Unlocked Backpack=$extra/27 | Locked=$locked", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "slots" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog invlock slots <player> <0..27>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val count = args[3].toIntOrNull()?.coerceIn(0, 27) ?: run {
                    sender.sendMessage(Component.text("Enter a number between 0 and 27.", NamedTextColor.RED))
                    return
                }
                InventoryLockManager.setUnlockedExtraSlots(target, count)
                sender.sendMessage(Component.text("[Inventory Lock] Set ${target.name}'s unlocked backpack slots to $count/27!", NamedTextColor.GREEN))
            }
            "bypass" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val on = InventoryLockManager.toggleAdminBypass(target)
                sender.sendMessage(Component.text("[Inventory Lock] Admin unlock bypass for ${target.name}: ${if (on) "ON (All 36 slots unlocked)" else "OFF (Normal lock active)"}.", NamedTextColor.GREEN))
            }
            "refresh" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target != null) {
                    InventoryLockManager.enforce(target)
                    sender.sendMessage(Component.text("[Inventory Lock] Refreshed locked slots for ${target.name}.", NamedTextColor.GREEN))
                } else {
                    for (p in Bukkit.getOnlinePlayers()) InventoryLockManager.enforce(p)
                    sender.sendMessage(Component.text("[Inventory Lock] Refreshed locked slots for all online players.", NamedTextColor.GREEN))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog invlock <status|slots|refresh> ...", NamedTextColor.YELLOW))
        }
    }

    private fun handleSaleCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "open" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog sale open <player> <npc_key> [Display Name...]", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val npcKey = args[3].lowercase()
                val display = args.drop(4).joinToString(" ").ifBlank {
                    npcKey.replace("_", " ").split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                }
                StreetSaleManager.openCitizenDealDialog(target, null, "fancy:$npcKey", target.location, null, display, null)
            }
            "spawnfancy" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val npcName = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog sale spawnfancy <npc_name> [skin] [Display Name...]", NamedTextColor.YELLOW))
                    return
                }
                val skin = args.getOrNull(3)
                val display = args.drop(4).joinToString(" ").takeIf { it.isNotBlank() }
                if (FancyNpcsHook.spawnFancyStreetCitizen(sender, npcName, skin, display)) {
                    sender.sendMessage(Component.text("[FancyNpcs] Spawned human street-sale citizen '$npcName'! Hold a Baggie/Jar/Brick & right-click them.", NamedTextColor.GREEN))
                }
            }
            "link" -> {
                val fancyName = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog sale link <fancy_npc_name> [Display Name...]", NamedTextColor.YELLOW))
                    return
                }
                val display = args.drop(3).joinToString(" ").takeIf { it.isNotBlank() }
                FancyNpcsHook.linkStreetCitizen(fancyName, display)
                sender.sendMessage(Component.text("[FancyNpcs] Enabled direct Street Sales on FancyNpc '$fancyName'!", NamedTextColor.GREEN))
            }
            "unlink" -> {
                val fancyName = args.getOrNull(2) ?: return
                if (FancyNpcsHook.unlinkStreetCitizen(fancyName)) {
                    sender.sendMessage(Component.text("[FancyNpcs] Removed street-sale link from '$fancyName'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("No street-sale link found for '$fancyName'.", NamedTextColor.RED))
                }
            }
            "links" -> {
                val links = FancyNpcsHook.allCitizenLinks()
                sender.sendMessage(
                    Component.text("[FancyNpcs Street-Sale Citizens (${links.size})] ", accent)
                        .append(Component.text(if (links.isEmpty()) "None" else links.entries.joinToString(", ") { "${it.key} (${it.value})" }, NamedTextColor.WHITE))
                )
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog sale <open|spawnfancy|link|unlink|links>", NamedTextColor.YELLOW))
        }
    }

    private fun handlePhoneAdminCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "open" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                PhoneManager.openHome(target)
            }
            "give" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                PhoneManager.givePhone(target)
                sender.sendMessage(Component.text("[Phone] Gave North City Smartphone to ${target.name}.", NamedTextColor.GREEN))
            }
            "teststack" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val cnt = args.getOrNull(2)?.toIntOrNull()?.coerceIn(1, 6) ?: 5
                val created = CustomerOrderManager.forceTestOrderStack(sender, cnt)
                sender.sendMessage(Component.text("[Phone Stack Test] Scheduled $created NPC Order(s) to preview the stacked HUD & overflow queue!", NamedTextColor.GREEN))
            }
            "testorder" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val ord = CustomerOrderManager.forceTestOrder(target)
                if (ord != null) {
                    sender.sendMessage(Component.text("[Phone] Sent test customer order from ${ord.customerName} to ${target.name}'s Messages app!", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("No customers available in customers.yml.", NamedTextColor.RED))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog phone <open|give|testorder> [player]", NamedTextColor.YELLOW))
        }
    }

    private fun handleMapAdminCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "aerial" -> {
                if (sender !is Player) { playerOnly(sender); return }
                AerialMapManager.enterAerialMap(sender)
            }
            "clear" -> {
                if (sender !is Player) { playerOnly(sender); return }
                AerialMapManager.clearRoute(sender)
            }
            "open" -> {
                if (sender !is Player) { playerOnly(sender); return }
                MapAppManager.openMapGui(sender, 0)
            }
            "item" -> {
                if (sender !is Player) { playerOnly(sender); return }
                MapAppManager.giveLiveGpsMapItem(sender)
            }
            "poi" -> when (args.getOrNull(2)?.lowercase()) {
                "add" -> {
                    if (sender !is Player) { playerOnly(sender); return }
                    if (args.size < 5) {
                        sender.sendMessage(Component.text("Usage: /ncdialog map poi add <id> <shop|dealer|stash|meetup|landmark> <Label...>", NamedTextColor.YELLOW))
                        return
                    }
                    val id = args[3]
                    val cat = args[4]
                    val label = args.drop(5).joinToString(" ").ifBlank { id }
                    val poi = MapAppManager.addPoi(id, cat, label, sender.location)
                    sender.sendMessage(Component.text("[Map] Added POI '${poi.id}' (${poi.label}) at X:${poi.x.toInt()} Z:${poi.z.toInt()}.", NamedTextColor.GREEN))
                }
                "remove", "delete" -> {
                    val id = args.getOrNull(3) ?: run {
                        sender.sendMessage(Component.text("Usage: /ncdialog map poi remove <id>", NamedTextColor.YELLOW))
                        return
                    }
                    if (MapAppManager.removePoi(id)) {
                        sender.sendMessage(Component.text("[Map] Removed POI '$id'.", NamedTextColor.YELLOW))
                    } else {
                        sender.sendMessage(Component.text("POI '$id' not found.", NamedTextColor.RED))
                    }
                }
                "list" -> {
                    val pois = MapAppManager.allCustomPois()
                    sender.sendMessage(Component.text("[Map Custom POIs (${pois.size})] ", accent).append(Component.text(pois.joinToString(", ") { "${it.id} (${it.category})" }, NamedTextColor.WHITE)))
                }
                else -> sender.sendMessage(Component.text("Usage: /ncdialog map poi <add|remove|list>", NamedTextColor.YELLOW))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog map <open|item|poi>", NamedTextColor.YELLOW))
        }
    }

    private fun handleStashCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "give" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                target.inventory.addItem(SupplierManager.createWallStashPlacerItem(1))
                sender.sendMessage(Component.text("[Stash] Gave 3D Wall-Mounted Dead-Drop Stash item to ${target.name}! Place it on any wall.", NamedTextColor.GREEN))
            }
            "paygive" -> {
                val supId = args.getOrNull(2)?.lowercase() ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog stash paygive <albert|shirley|salvador> [player]", NamedTextColor.YELLOW))
                    return
                }
                val target = if (args.size >= 4) Bukkit.getPlayerExact(args[3]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                val item = SupplierPaymentStashManager.createPayStashPlacerItem(supId) ?: run {
                    sender.sendMessage(Component.text("Unknown supplier '$supId'. Available: ${SupplierManager.supplierIds().joinToString(", ")}", NamedTextColor.RED))
                    return
                }
                target.inventory.addItem(item)
                sender.sendMessage(Component.text("[Pay Stash] Gave 3D Wall Payment Stash for '$supId' to ${target.name}! Place it on any wall.", NamedTextColor.GREEN))
            }
            "payadd" -> {
                if (sender !is Player) { playerOnly(sender); return }
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog stash payadd <id> <albert|shirley|salvador> [Label...]", NamedTextColor.YELLOW))
                    return
                }
                val id = args[2]
                val supId = args[3].lowercase()
                val label = args.drop(4).joinToString(" ").ifBlank { "$supId Pay Stash" }
                val loc = sender.getTargetBlockExact(5)?.location ?: sender.location
                val rec = SupplierPaymentStashManager.addPayStash(id, supId, label, loc) ?: run {
                    sender.sendMessage(Component.text("Unknown supplier '$supId'. Available: ${SupplierManager.supplierIds().joinToString(", ")}", NamedTextColor.RED))
                    return
                }
                sender.sendMessage(Component.text("[Pay Stash] Registered '${rec.id}' for ${rec.supplierId} at X:${rec.x}, Y:${rec.y}, Z:${rec.z}!", NamedTextColor.GREEN))
            }
            "payremove" -> {
                val id = args.getOrNull(2) ?: return
                if (SupplierPaymentStashManager.removePayStash(id)) {
                    sender.sendMessage(Component.text("[Pay Stash] Removed '$id'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("Payment stash '$id' not found.", NamedTextColor.RED))
                }
            }
            "paylist" -> {
                val list = SupplierPaymentStashManager.allPayStashes()
                sender.sendMessage(Component.text("[Supplier Payment Stashes (${list.size})] ", accent).append(Component.text(list.joinToString(", ") { "${it.id} (${it.supplierId} @ ${it.x},${it.y},${it.z})" }, NamedTextColor.WHITE)))
            }
            "add" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog stash add <id> [Label...] (Look at a barrel/chest or stand at drop spot)", NamedTextColor.YELLOW))
                    return
                }
                val label = args.drop(3).joinToString(" ").ifBlank { id }
                val targetBlock = sender.getTargetBlockExact(5)
                val loc = targetBlock?.location ?: sender.location
                val rec = SupplierManager.addStash(id, label, loc)
                sender.sendMessage(Component.text("[Stash] Registered Dead-Drop Stash '${rec.id}' (${rec.label}) at X:${rec.x}, Y:${rec.y}, Z:${rec.z}!", NamedTextColor.GREEN))
            }
            "remove", "delete" -> {
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog stash remove <id>", NamedTextColor.YELLOW))
                    return
                }
                if (SupplierManager.removeStash(id)) {
                    sender.sendMessage(Component.text("[Stash] Removed stash '$id'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("Stash '$id' not found.", NamedTextColor.RED))
                }
            }
            "list" -> {
                val list = SupplierManager.allStashes()
                sender.sendMessage(Component.text("[Dead-Drop Stashes (${list.size})] ", accent).append(Component.text(list.joinToString(", ") { "${it.id} (${it.x},${it.y},${it.z})" }, NamedTextColor.WHITE)))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog stash <add|remove|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handleMeetupCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "add" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog meetup add <id> [Label...]", NamedTextColor.YELLOW))
                    return
                }
                val label = args.drop(3).joinToString(" ").ifBlank { id }
                val rec = SupplierManager.addMeetupSpot(id, label, sender.location)
                sender.sendMessage(Component.text("[Meetup] Added Meetup Spot '${rec.id}' (${rec.label}) at X:${rec.x.toInt()}, Y:${rec.y.toInt()}, Z:${rec.z.toInt()}!", NamedTextColor.GREEN))
            }
            "region" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog meetup region <spot_id> <wg_region_id>", NamedTextColor.YELLOW))
                    return
                }
                if (SupplierManager.setMeetupSpotRegion(args[2], args[3])) {
                    sender.sendMessage(Component.text("[Meetup] Bound spot '${args[2]}' to WorldGuard region '${args[3]}'!", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("Meetup spot '${args[2]}' not found.", NamedTextColor.RED))
                }
            }
            "remove", "delete" -> {
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog meetup remove <id>", NamedTextColor.YELLOW))
                    return
                }
                if (SupplierManager.removeMeetupSpot(id)) {
                    sender.sendMessage(Component.text("[Meetup] Removed meetup spot '$id'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("Meetup spot '$id' not found.", NamedTextColor.RED))
                }
            }
            "list" -> {
                val list = SupplierManager.allMeetupSpots()
                sender.sendMessage(Component.text("[Meetup Spots (${list.size})] ", accent).append(Component.text(list.joinToString(", ") { "${it.id} (${it.x.toInt()},${it.y.toInt()},${it.z.toInt()})" }, NamedTextColor.WHITE)))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog meetup <add|remove|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handleSupplierCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val sups = SupplierManager.allSuppliers()
                sender.sendMessage(Component.text("[Suppliers (${sups.size})] ", accent).append(Component.text(sups.joinToString(", ") { "${it.id} (${it.name})" }, NamedTextColor.WHITE)))
            }
            "testreferral" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val sid = args.getOrNull(2) ?: "shirley"
                if (!com.northcity.dialog.phone.NpcNetworkManager.previewSupplierReferralDialog(sender, sid)) {
                    sender.sendMessage(Component.text("Unknown supplier referral '$sid'. Try: shirley, salvador.", NamedTextColor.RED))
                }
            }
            "unlock" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog supplier unlock <player> <albert|shirley|salvador|all>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val sid = args[3].lowercase()
                if (sid == "all") {
                    val n = com.northcity.dialog.phone.NpcNetworkManager.unlockAllSuppliers(target.uniqueId)
                    sender.sendMessage(Component.text("[Supplier] Unlocked $n supplier contact(s) for ${target.name}!", NamedTextColor.GREEN))
                } else {
                    com.northcity.dialog.phone.NpcNetworkManager.unlockSupplier(target.uniqueId, sid)
                    sender.sendMessage(Component.text("[Supplier] Unlocked supplier '$sid' for ${target.name}!", NamedTextColor.GREEN))
                }
            }
            "trust" -> {
                // /ncdialog supplier trust <player> <supplier_id> <set|add|get> [amount]
                if (args.size < 5) {
                    sender.sendMessage(Component.text("Usage: /ncdialog supplier trust <player> <albert|shirley|salvador> <get|set|add> [amount]", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val supId = args[3].lowercase()
                if (SupplierManager.getSupplier(supId) == null) {
                    sender.sendMessage(Component.text("Unknown supplier '$supId'. Available: ${SupplierManager.supplierIds().joinToString(", ")}", NamedTextColor.RED))
                    return
                }
                when (args[4].lowercase()) {
                    "get" -> sender.sendMessage(Component.text("[Supplier] ${target.name}'s trust with $supId: ${SupplierManager.getTrust(target.uniqueId, supId)}%", NamedTextColor.GREEN))
                    "set" -> {
                        val v = args.getOrNull(5)?.toIntOrNull() ?: return
                        SupplierManager.setTrust(target.uniqueId, supId, v)
                        sender.sendMessage(Component.text("[Supplier] Set ${target.name}'s trust with $supId to ${SupplierManager.getTrust(target.uniqueId, supId)}%.", NamedTextColor.GREEN))
                    }
                    "add" -> {
                        val v = args.getOrNull(5)?.toIntOrNull() ?: return
                        val next = SupplierManager.addTrust(target.uniqueId, supId, v)
                        sender.sendMessage(Component.text("[Supplier] ${target.name}'s trust with $supId is now $next%.", NamedTextColor.GREEN))
                    }
                }
            }
            "debt" -> {
                if (args.size < 5) {
                    sender.sendMessage(Component.text("Usage: /ncdialog supplier debt <player> <albert|shirley|salvador> <get|set|clear> [amount]", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val supId = args[3].lowercase()
                if (SupplierManager.getSupplier(supId) == null) {
                    sender.sendMessage(Component.text("Unknown supplier '$supId'.", NamedTextColor.RED))
                    return
                }
                val sym = DialogConfig.moneyHud.currencySymbol
                when (args[4].lowercase()) {
                    "get" -> {
                        val d = SupplierPaymentStashManager.getDebt(target.uniqueId, supId)
                        val lim = SupplierPaymentStashManager.getCreditLimit(target.uniqueId, supId)
                        sender.sendMessage(Component.text("[Supplier] ${target.name}'s debt with $supId: ${MoneyHook.formatCurrency(d, sym, false)} / ${MoneyHook.formatCurrency(lim, sym, false)} credit.", NamedTextColor.GREEN))
                    }
                    "set" -> {
                        val amt = args.getOrNull(5)?.replace("$", "")?.toDoubleOrNull() ?: return
                        SupplierPaymentStashManager.setDebt(target.uniqueId, supId, amt)
                        sender.sendMessage(Component.text("[Supplier] Set ${target.name}'s debt with $supId to ${MoneyHook.formatCurrency(amt, sym, false)}.", NamedTextColor.GREEN))
                    }
                    "clear" -> {
                        SupplierPaymentStashManager.setDebt(target.uniqueId, supId, 0.0)
                        sender.sendMessage(Component.text("[Supplier] Cleared ${target.name}'s debt with $supId.", NamedTextColor.GREEN))
                    }
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog supplier <list|trust|debt>", NamedTextColor.YELLOW))
        }
    }

    private fun handleDealerCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val ids = DealerManager.dealerIds()
                sender.sendMessage(Component.text("=== North City Dealers (${ids.size}) | Spawned NPCs: ${DealerManager.npcCount()} ===", accent, TextDecoration.BOLD))
                for (id in ids) {
                    val d = DealerManager.getDealer(id) ?: continue
                    val cutPct = (d.cutPercent * 100.0).toInt()
                    sender.sendMessage(
                        Component.text("• ${d.id} ", NamedTextColor.WHITE)
                            .append(Component.text("— ${d.name} ", d.accentColor, TextDecoration.BOLD))
                            .append(Component.text("(Fee: $${d.signingFee.toInt()} | Cut: $cutPct% | Slots: ${d.maxSlots})", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                }
            }
            "testreferral" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val did = args.getOrNull(2) ?: "benji"
                if (!com.northcity.dialog.phone.NpcNetworkManager.previewDealerReferralDialog(sender, did)) {
                    sender.sendMessage(Component.text("Unknown dealer referral '$did'. Try: benji, molly, brad, jane.", NamedTextColor.RED))
                }
            }
            "unlock" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog dealer unlock <player> <dealer_id|all>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val did = args[3].lowercase()
                if (did == "all") {
                    val n = com.northcity.dialog.phone.NpcNetworkManager.unlockAllDealers(target.uniqueId)
                    sender.sendMessage(Component.text("[Dealer] Unlocked $n dealer referral(s) for ${target.name}!", NamedTextColor.GREEN))
                } else {
                    com.northcity.dialog.phone.NpcNetworkManager.unlockDealer(target.uniqueId, did)
                    sender.sendMessage(Component.text("[Dealer] Unlocked dealer '$did' for ${target.name}!", NamedTextColor.GREEN))
                }
            }
            "spawn" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val did = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog dealer spawn <benji|molly|brad|jane> [Custom Name]", NamedTextColor.YELLOW))
                    return
                }
                val customName = args.drop(3).joinToString(" ").trim()
                val rec = DealerManager.spawnDealerNpc(sender.location, did, customName)
                if (rec == null) {
                    sender.sendMessage(Component.text("Dealer '$did' not found. Available: ${DealerManager.dealerIds().joinToString(", ")}", NamedTextColor.RED))
                    return
                }
                sender.sendMessage(
                    Component.text("[Dealer] ", accent, TextDecoration.BOLD)
                        .append(Component.text("Spawned dealer '${rec.displayName}' (${rec.dealerId})! Right-click them to hire, stock Baggies/Jars & collect cash.", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, false))
                )
            }
            "open" -> {
                val did = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog dealer open <dealer_id> [player]", NamedTextColor.YELLOW))
                    return
                }
                val target = if (args.size >= 4) Bukkit.getPlayerExact(args[3]) else (sender as? Player)
                if (target == null) {
                    sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED))
                    return
                }
                if (!DealerManager.openDealer(target, did)) {
                    sender.sendMessage(Component.text("Dealer '$did' not found. Available: ${DealerManager.dealerIds().joinToString(", ")}", NamedTextColor.RED))
                }
            }
            "remove", "delete" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val removed = DealerManager.removeNearestDealerNpc(sender.location, maxRadius = 5.0)
                if (removed != null) {
                    sender.sendMessage(Component.text("[Dealer] Removed dealer '${removed.displayName}' (${removed.dealerId}).", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("No dealer NPC found within 5 blocks.", NamedTextColor.RED))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog dealer <spawn|open|remove|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handleShopCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val ids = ShopManager.shopIds()
                sender.sendMessage(Component.text("=== North City Shops (${ids.size}) | Spawned Clerks: ${ShopManager.npcCount()} ===", accent, TextDecoration.BOLD))
                for (id in ids) {
                    val s = ShopManager.getShop(id) ?: continue
                    sender.sendMessage(
                        Component.text("• ${s.id} ", NamedTextColor.WHITE)
                            .append(Component.text("— ${s.title} ", s.accentColor, TextDecoration.BOLD))
                            .append(Component.text("(${s.items.size} items)", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                }
            }
            "spawn" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val shopId = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog shop spawn <hardware|gasmart|albert|...> [Custom Name]", NamedTextColor.YELLOW))
                    return
                }
                val customName = args.drop(3).joinToString(" ").trim()
                val rec = ShopManager.spawnShopNpc(sender.location, shopId, customName)
                if (rec == null) {
                    sender.sendMessage(Component.text("Shop '$shopId' not found. Available: ${ShopManager.shopIds().joinToString(", ")}", NamedTextColor.RED))
                    return
                }
                sender.sendMessage(
                    Component.text("[Shop] ", accent, TextDecoration.BOLD)
                        .append(Component.text("Spawned '${rec.displayName}' for shop '${rec.shopId}'! Right-click them to browse & buy.", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, false))
                )
            }
            "open" -> {
                val shopId = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog shop open <shop_id> [player]", NamedTextColor.YELLOW))
                    return
                }
                val target = if (args.size >= 4) Bukkit.getPlayerExact(args[3]) else (sender as? Player)
                if (target == null) {
                    sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED))
                    return
                }
                val direct = args.any { it.equals("direct", ignoreCase = true) }
                val ok = if (direct) ShopManager.openShop(target, shopId, 0) else ShopManager.openShopDialog(target, shopId, target.location)
                if (!ok && ShopManager.getShop(shopId) == null) {
                    sender.sendMessage(Component.text("Shop '$shopId' not found. Available: ${ShopManager.shopIds().joinToString(", ")}", NamedTextColor.RED))
                }
            }
            "remove", "delete" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val removed = ShopManager.removeNearestShopNpc(sender.location, maxRadius = 5.0)
                if (removed != null) {
                    sender.sendMessage(Component.text("[Shop] Removed shopkeeper '${removed.displayName}' (${removed.shopId}).", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("No shopkeeper NPC found within 5 blocks.", NamedTextColor.RED))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog shop <spawn|open|remove|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handleEcoCommand(sender: CommandSender, args: Array<out String>) {
        val action = args.getOrNull(1)?.lowercase()
        val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
        if (action == null || target == null) {
            sender.sendMessage(Component.text("Usage: /ncdialog eco <give|take|balance> <player> [amount]", NamedTextColor.YELLOW))
            return
        }
        if (!MoneyHook.isVaultConnected()) {
            sender.sendMessage(Component.text("[Vault] No Vault economy provider detected! Install Vault + an economy plugin (e.g. EssentialsX).", NamedTextColor.RED))
            return
        }
        val sym = DialogConfig.moneyHud.currencySymbol
        when (action) {
            "balance", "bal" -> {
                val cash = MoneyHook.resolveNumericBalance(target, DialogConfig.moneyHud.cashPlaceholder, true)
                val bank = BankManager.getBankBalance(target.uniqueId)
                sender.sendMessage(
                    Component.text("[Economy] ${target.name} — Cash: ${MoneyHook.formatCurrency(cash, sym, false)} | Bank: ${MoneyHook.formatCurrency(bank, sym, false)}", NamedTextColor.GREEN)
                )
            }
            "bankgive", "bankadd" -> {
                val amt = args.getOrNull(3)?.replace("$", "")?.toDoubleOrNull() ?: return
                if (amt <= 0.0) return
                BankManager.depositBankDirect(target, amt)
                sender.sendMessage(Component.text("[Bank] Added ${MoneyHook.formatCurrency(amt, sym, false)} to ${target.name}'s Bank.", NamedTextColor.GREEN))
            }
            "banktake", "bankremove" -> {
                val amt = args.getOrNull(3)?.replace("$", "")?.toDoubleOrNull() ?: return
                if (amt <= 0.0) return
                if (BankManager.withdrawBankDirect(target, amt)) {
                    sender.sendMessage(Component.text("[Bank] Deducted ${MoneyHook.formatCurrency(amt, sym, false)} from ${target.name}'s Bank.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("[Bank] ${target.name} does not have enough Bank balance.", NamedTextColor.RED))
                }
            }
            "bankset" -> {
                val amt = args.getOrNull(3)?.replace("$", "")?.toDoubleOrNull() ?: return
                BankManager.setBankBalance(target, amt)
                sender.sendMessage(Component.text("[Bank] Set ${target.name}'s Bank balance to ${MoneyHook.formatCurrency(amt, sym, false)}.", NamedTextColor.GREEN))
            }
            "cashitem", "cash" -> {
                val amt = args.getOrNull(3)?.replace("$", "")?.toDoubleOrNull() ?: 100.0
                if (amt <= 0.0) return
                val bundle = BankManager.createCashBundleItem(amt)
                val leftovers = target.inventory.addItem(bundle)
                for (extra in leftovers.values) target.world.dropItemNaturally(target.location, extra)
                sender.sendMessage(Component.text("[Cash] Gave physical Cash Bundle (${MoneyHook.formatCurrency(amt, sym, false)}) to ${target.name}.", NamedTextColor.GREEN))
            }
            "give", "add" -> {
                val amt = args.getOrNull(3)?.replace("$", "")?.toDoubleOrNull()
                if (amt == null || amt <= 0.0) {
                    sender.sendMessage(Component.text("Enter a positive amount. Example: /ncdialog eco give ${target.name} 1000", NamedTextColor.YELLOW))
                    return
                }
                MoneyEffectManager.depositCashWithEffect(target, amt)
                DialogManager.refreshPlayerNow(target)
                sender.sendMessage(Component.text("[Vault] Added ${MoneyHook.formatCurrency(amt, sym, false)} to ${target.name}.", NamedTextColor.GREEN))
            }
            "take", "remove" -> {
                val amt = args.getOrNull(3)?.replace("$", "")?.toDoubleOrNull()
                if (amt == null || amt <= 0.0) {
                    sender.sendMessage(Component.text("Enter a positive amount. Example: /ncdialog eco take ${target.name} 250", NamedTextColor.YELLOW))
                    return
                }
                if (MoneyEffectManager.withdrawCashWithEffect(target, amt)) {
                    DialogManager.refreshPlayerNow(target)
                    sender.sendMessage(Component.text("[Vault] Deducted ${MoneyHook.formatCurrency(amt, sym, false)} from ${target.name}.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("[Vault] ${target.name} does not have enough balance.", NamedTextColor.RED))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog eco <give|take|balance> <player> [amount]", NamedTextColor.YELLOW))
        }
    }

    private fun handleCatalogCommand(sender: CommandSender, args: Array<out String>) {
        if (sender !is Player) { playerOnly(sender); return }
        val catArg = args.getOrNull(1)
        if (catArg.isNullOrBlank()) {
            CatalogMenuManager.openCategoriesMenu(sender)
            return
        }
        val cat = Schedule1Category.parse(catArg)
        if (cat == null) {
            sender.sendMessage(Component.text("Categories: ${Schedule1Category.entries.joinToString(", ") { it.id }}", NamedTextColor.YELLOW))
            return
        }
        CatalogMenuManager.openCategory(sender, cat, 0)
    }

    private fun handleItemCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val cat = Schedule1Category.parse(args.getOrNull(2))
                val items = if (cat != null) Schedule1Catalog.byCategory(cat) else Schedule1Catalog.ALL_ITEMS
                val header = cat?.displayName ?: "All Schedule 1 Items"
                sender.sendMessage(
                    Component.text("[$header (${items.size})] ", accent, TextDecoration.BOLD)
                        .append(Component.text(items.joinToString(", ") { it.id }, NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "give" -> {
                var idx = 2
                val target: Player = if (args.size >= 4 && Bukkit.getPlayerExact(args[2]) != null) {
                    idx = 3
                    Bukkit.getPlayerExact(args[2])!!
                } else {
                    (sender as? Player) ?: run { playerOnly(sender); return }
                }
                val itemId = args.getOrNull(idx) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog item give [player] <item_id> [amount]", NamedTextColor.YELLOW))
                    return
                }
                val amt = args.getOrNull(idx + 1)?.toIntOrNull()?.coerceIn(1, 64) ?: 1
                val stack = Schedule1Catalog.createItem(itemId, amt) ?: run {
                    sender.sendMessage(Component.text("Unknown Schedule 1 item '$itemId'. Open /ncdialog catalog or run /ncdialog item list.", NamedTextColor.RED))
                    return
                }
                val leftovers = target.inventory.addItem(stack)
                for (extra in leftovers.values) target.world.dropItemNaturally(target.location, extra)
                sender.sendMessage(Component.text("[Catalog] Gave ${stack.amount}x $itemId to ${target.name}.", NamedTextColor.GREEN))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog item <give|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handlePlantCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val ids = PlantDecoType.entries.map { it.id }
                sender.sendMessage(
                    Component.text("[3D Plant Furniture (${ids.size})] ", accent, TextDecoration.BOLD)
                        .append(Component.text(ids.joinToString(", "), NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }
            "give" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val targetKey = args.getOrNull(2)?.lowercase() ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog plant give <plant_id|all> [amount]", NamedTextColor.YELLOW))
                    return
                }
                val amt = args.getOrNull(3)?.toIntOrNull()?.coerceIn(1, 64) ?: 1
                if (targetKey == "all") {
                    for (t in PlantDecoType.entries) {
                        val leftovers = sender.inventory.addItem(PlantFurnitureManager.createItem(t, 1))
                        for (extra in leftovers.values) sender.world.dropItemNaturally(sender.location, extra)
                    }
                    sender.sendMessage(Component.text("[Plants] Given all 19 3D decorative plants from Plants Furniture Set!", NamedTextColor.GREEN))
                    return
                }
                val type = PlantDecoType.parse(targetKey) ?: run {
                    sender.sendMessage(Component.text("Unknown plant '$targetKey'. Run /ncdialog plant list.", NamedTextColor.RED))
                    return
                }
                sender.inventory.addItem(PlantFurnitureManager.createItem(type, amt))
                sender.sendMessage(Component.text("[Plants] Given ${amt}x ${type.displayName} (3D Furniture)!", NamedTextColor.GREEN))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog plant <list|give>", NamedTextColor.YELLOW))
        }
    }

    private fun handleQuestCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "demo" -> {
                if (sender !is Player) { playerOnly(sender); return }
                ObjectiveManager.startDemoQuest(sender)
                sender.sendMessage(Component.text("[Quest] Started 'Getting Started' demo quest in left-middle HUD!", NamedTextColor.GREEN))
            }
            "set" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog quest set <player> <Quest Title...>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val title = args.drop(3).joinToString(" ")
                ObjectiveManager.setQuest(target, title)
                sender.sendMessage(Component.text("[Quest] Set active quest for ${target.name}: '$title'.", NamedTextColor.GREEN))
            }
            "addobj" -> {
                if (args.size < 6) {
                    sender.sendMessage(Component.text("Usage: /ncdialog quest addobj <player> <obj_id> <target_count> <Label...>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val objId = args[3]
                val count = args[4].toIntOrNull() ?: 1
                val label = args.drop(5).joinToString(" ")
                if (ObjectiveManager.addObjective(target, objId, label, count)) {
                    sender.sendMessage(Component.text("[Quest] Added objective '$objId' to ${target.name}.", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("${target.name} has no active quest yet. Run /ncdialog quest set first.", NamedTextColor.RED))
                }
            }
            "addregion" -> {
                if (args.size < 6) {
                    sender.sendMessage(Component.text("Usage: /ncdialog quest addregion <player> <obj_id> <wg_region_id> <Label...>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val objId = args[3]
                val regionId = args[4]
                val label = args.drop(5).joinToString(" ")
                if (ObjectiveManager.addObjective(target, objId, label, 1, regionId = regionId)) {
                    val wgWarn = if (WorldGuardHook.isAvailable()) "" else " (Note: WorldGuard not installed yet)"
                    sender.sendMessage(Component.text("[Quest] Added WorldGuard region objective '$objId' (region: '$regionId') to ${target.name}.$wgWarn", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("${target.name} has no active quest yet. Run /ncdialog quest set first.", NamedTextColor.RED))
                }
            }
            "progress" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog quest progress <player> <obj_id> [amount]", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val amt = args.getOrNull(4)?.toIntOrNull() ?: 1
                ObjectiveManager.progressObjective(target, args[3], amt)
            }
            "complete", "done" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog quest complete <player> <obj_id>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                ObjectiveManager.completeObjective(target, args[3])
            }
            "pos" -> {
                val newX = args.getOrNull(2)?.toIntOrNull()
                if (newX == null) {
                    sender.sendMessage(
                        Component.text("[Quest HUD] Current offset-x: ${DialogConfig.objectivesHud.offsetX}. Usage: /ncdialog quest pos <-470|-310|number>", NamedTextColor.YELLOW)
                    )
                    return
                }
                DialogConfig.setObjectivesOffsetX(plugin, newX)
                DialogManager.refreshIdleMoneyHuds()
                sender.sendMessage(
                    Component.text("[Quest HUD] Moved objectives frame to offset-x = $newX (saved to config.yml).", NamedTextColor.GREEN)
                )
            }
            "clear" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                ObjectiveManager.clearQuest(target)
                sender.sendMessage(Component.text("[Quest] Cleared objectives HUD for ${target.name}.", NamedTextColor.YELLOW))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog quest <demo|pos|set|addobj|progress|complete|clear>", NamedTextColor.YELLOW))
        }
    }

    private fun handleFarmCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "kit" -> {
                if (sender !is Player) { playerOnly(sender); return }
                sender.inventory.addItem(
                    FarmingItems.createGrowPot(2),
                    FarmingItems.createSoil(SoilType.BASIC, 2),
                    FarmingItems.createAdditive(AdditiveType.FERTILIZER, 2),
                    FarmingItems.createWateringCan(),
                    FarmingItems.createHarvestCutter(),
                    FarmingItems.createSeed(StrainType.OG_KUSH, ProductRarity.STANDARD, 2),
                    FarmingItems.createSeed(StrainType.SOUR_DIESEL, ProductRarity.STANDARD, 2),
                    FarmingItems.createSeed(StrainType.GREEN_CRACK, ProductRarity.PREMIUM, 2),
                    FarmingItems.createSeed(StrainType.GRANDDADDY_PURPLE, ProductRarity.HEAVENLY, 2)
                )
                sender.sendMessage(Component.text("[Farming] Given Starter Grow Kit! Try /ncdialog farm kit_pro for Grow Tent, Long-Life Soil, PGR, Speed Grow, Electric Trimmers & Sprinklers.", NamedTextColor.GREEN))
            }
            "kit_pro", "pro" -> {
                if (sender !is Player) { playerOnly(sender); return }
                sender.inventory.addItem(
                    FarmingItems.createGrowTent(2),
                    FarmingItems.createSoil(SoilType.LONG_LIFE, 4),
                    FarmingItems.createSoil(SoilType.EXTRA_LONG_LIFE, 4),
                    FarmingItems.createAdditive(AdditiveType.FERTILIZER, 4),
                    FarmingItems.createAdditive(AdditiveType.PGR, 4),
                    FarmingItems.createAdditive(AdditiveType.SPEED_GROW, 4),
                    FarmingItems.createElectricTrimmers(),
                    FarmingItems.createPotSprinkler(1),
                    FarmingItems.createBigSprinkler(1),
                    FarmingItems.createSoilPourer(1),
                    FarmingItems.createEmptyBaggie(10),
                    FarmingItems.createEmptyJar(5)
                )
                sender.sendMessage(Component.text("[Farming Pro] Given full Schedule 1 Automation, Additives, Grow Tent, Electric Trimmers & Jars Kit!", NamedTextColor.GREEN))
            }
            "give" -> {
                var idx = 2
                val target: Player = if (args.size >= 4 && Bukkit.getPlayerExact(args[2]) != null) {
                    idx = 3
                    Bukkit.getPlayerExact(args[2])!!
                } else {
                    (sender as? Player) ?: run { playerOnly(sender); return }
                }

                val itemKey = args.getOrNull(idx)?.lowercase() ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog farm give [player] <pot|grow_tent|soil|long_soil|extra_soil|fertilizer|pgr|speed_grow|water|cutter|electric_trimmers|sprinkler|big_sprinkler|soil_pourer|baggie|jar|seed_<strain>|bud_<strain>|jar_<strain>> [amount] [rarity]", NamedTextColor.YELLOW))
                    return
                }
                val amount = args.getOrNull(idx + 1)?.toIntOrNull()?.coerceIn(1, 64) ?: 1
                val rarity = ProductRarity.parse(args.getOrNull(idx + 2))

                val stack = when {
                    itemKey == "pot" || itemKey == "grow_pot" -> FarmingItems.createGrowPot(amount)
                    itemKey == "grow_tent" || itemKey == "tent" -> FarmingItems.createGrowTent(amount)
                    itemKey == "soil" || itemKey == "soil_basic" -> FarmingItems.createSoil(SoilType.BASIC, amount)
                    itemKey == "long_soil" || itemKey == "soil_long_life" -> FarmingItems.createSoil(SoilType.LONG_LIFE, amount)
                    itemKey == "extra_soil" || itemKey == "soil_extra_long_life" -> FarmingItems.createSoil(SoilType.EXTRA_LONG_LIFE, amount)
                    itemKey == "fertilizer" || itemKey == "soil_premium" -> FarmingItems.createAdditive(AdditiveType.FERTILIZER, amount)
                    itemKey == "pgr" -> FarmingItems.createAdditive(AdditiveType.PGR, amount)
                    itemKey == "speed_grow" || itemKey == "speedgrow" -> FarmingItems.createAdditive(AdditiveType.SPEED_GROW, amount)
                    itemKey == "water" || itemKey == "watering_can" -> FarmingItems.createWateringCan()
                    itemKey == "cutter" || itemKey == "harvest_cutter" || itemKey == "trimmers" -> FarmingItems.createHarvestCutter()
                    itemKey == "electric_trimmers" || itemKey == "electric_cutter" -> FarmingItems.createElectricTrimmers()
                    itemKey == "sprinkler" || itemKey == "pot_sprinkler" -> FarmingItems.createPotSprinkler(amount)
                    itemKey == "big_sprinkler" -> FarmingItems.createBigSprinkler(amount)
                    itemKey == "soil_pourer" || itemKey == "pourer" -> FarmingItems.createSoilPourer(amount)
                    itemKey == "baggie" || itemKey == "baggie_empty" -> FarmingItems.createEmptyBaggie(amount)
                    itemKey == "jar" || itemKey == "jar_empty" -> FarmingItems.createEmptyJar(amount)
                    itemKey == "cuke" || itemKey == "cola" -> FarmingItems.createCuke(amount)
                    itemKey == "energy_drink" || itemKey == "energy" -> FarmingItems.createEnergyDrink(amount)
                    itemKey == "coca_leaf" || itemKey == "coca" -> FarmingItems.createCocaLeaf(amount)
                    itemKey == "crystal" || itemKey == "crystal_shard" -> FarmingItems.createCrystalShard(amount)
                    itemKey == "powder" || itemKey == "powder_rock" -> FarmingItems.createPowderRock(amount)
                    itemKey.startsWith("seed_") -> {
                        val st = StrainType.parse(itemKey.removePrefix("seed_")) ?: run {
                            sender.sendMessage(Component.text("Strains: og_kush, sour_diesel, green_crack, granddaddy_purple", NamedTextColor.RED))
                            return
                        }
                        FarmingItems.createSeed(st, rarity, amount)
                    }
                    itemKey.startsWith("bud_") -> {
                        val st = StrainType.parse(itemKey.removePrefix("bud_")) ?: run {
                            sender.sendMessage(Component.text("Strains: og_kush, sour_diesel, green_crack, granddaddy_purple", NamedTextColor.RED))
                            return
                        }
                        FarmingItems.createBud(st, rarity, amount)
                    }
                    itemKey.startsWith("jar_") -> {
                        val st = StrainType.parse(itemKey.removePrefix("jar_")) ?: run {
                            sender.sendMessage(Component.text("Strains: og_kush, sour_diesel, green_crack, granddaddy_purple", NamedTextColor.RED))
                            return
                        }
                        FarmingItems.createJar(st, rarity, amount)
                    }
                    else -> {
                        sender.sendMessage(Component.text("Unknown farming item '$itemKey'. Try /ncdialog farm kit or kit_pro!", NamedTextColor.RED))
                        return
                    }
                }
                target.inventory.addItem(stack)
                sender.sendMessage(Component.text("[Farming] Gave ${amount}x $itemKey to ${target.name}.", NamedTextColor.GREEN))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog farm <kit|kit_pro|give>", NamedTextColor.YELLOW))
        }
    }

    private fun handleMachineCommand(sender: CommandSender, args: Array<out String>) {
        if (sender !is Player) { playerOnly(sender); return }
        if (args.getOrNull(1)?.equals("give", true) != true) {
            sender.sendMessage(Component.text("Usage: /ncdialog machine give <packaging|mixing|drying>", NamedTextColor.YELLOW))
            return
        }
        val kind = when (args.getOrNull(2)?.lowercase()) {
            "packaging", "pack" -> CustomItemKind.MACHINE_PACKAGING
            "mixing", "mix" -> CustomItemKind.MACHINE_MIXING
            "drying", "dry" -> CustomItemKind.MACHINE_DRYING
            "chemistry", "chem" -> CustomItemKind.MACHINE_CHEMISTRY
            "lab_oven", "oven" -> CustomItemKind.MACHINE_LAB_OVEN
            "cauldron" -> CustomItemKind.MACHINE_CAULDRON
            "brick_press", "brick" -> CustomItemKind.MACHINE_BRICK_PRESS
            else -> {
                sender.sendMessage(Component.text("Machines: packaging | mixing | drying", NamedTextColor.YELLOW))
                return
            }
        }
        sender.inventory.addItem(FarmingItems.createMachineItem(kind, 1))
        sender.sendMessage(Component.text("[Machines] Given ${kind.id}! Place it inside your property.", NamedTextColor.GREEN))
    }

    private fun handleJobCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "list" -> {
                val ids = JobRegistry.allIds()
                sender.sendMessage(Component.text("[NPC Jobs (${ids.size})] ", accent).append(Component.text(ids.joinToString(", "), NamedTextColor.WHITE)))
            }
            "info" -> {
                val jid = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog job info <job_id>", NamedTextColor.YELLOW))
                    return
                }
                val job = JobRegistry.get(jid) ?: run {
                    sender.sendMessage(Component.text("Job '$jid' not found in jobs.yml.", NamedTextColor.RED))
                    return
                }
                sender.sendMessage(Component.text("=== Job: ${job.displayName} (${job.id}) ===", accent, TextDecoration.BOLD))
                if (job.onlyPoliceGear) {
                    sender.sendMessage(Component.text("Pocket Rule: ONLY Service Pistol + Pistol Magazine (no random items)", NamedTextColor.AQUA))
                } else {
                    sender.sendMessage(Component.text("Pocket Count: ${job.minItems}..${job.maxItems} | Whitelist (${job.lootWhitelist.size}): ${job.lootWhitelist.joinToString(", ") { it.displayName }}", NamedTextColor.GRAY))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog job <list|info>", NamedTextColor.YELLOW))
        }
    }

    private fun handlePropertyCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "landlord" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val skin = args.getOrNull(2) ?: "nc_banker_arthur.png"
                val name = args.drop(3).joinToString(" ").ifBlank { "Apartment Landlord" }
                PropertyManager.spawnLandlordNpc(sender.location, name, skin)
                sender.sendMessage(Component.text("[Property] Spawned '$name' FancyNpc here! Players buy their first apartment from them to start their clock.", NamedTextColor.GREEN))
            }
            "pos1" -> {
                if (sender !is Player) { playerOnly(sender); return }
                PropertyManager.setPos1(sender)
            }
            "pos2" -> {
                if (sender !is Player) { playerOnly(sender); return }
                PropertyManager.setPos2(sender)
            }
            "save" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val tmplId = args.getOrNull(2)
                if (tmplId.isNullOrBlank()) {
                    sender.sendMessage(Component.text("Usage: /ncdialog prop save <template_id>", NamedTextColor.YELLOW))
                    return
                }
                PropertyManager.saveCustomTemplate(sender, tmplId)
            }
            "create" -> {
                if (sender !is Player) { playerOnly(sender); return }
                if (args.size < 6) {
                    sender.sendMessage(Component.text("Look at a door & run: /ncdialog prop create <id> <price> <motel_room|warehouse|template> <Display Name...>", NamedTextColor.YELLOW))
                    return
                }
                val id = args[2]
                val price = args[3].replace("$", "").toDoubleOrNull()
                if (price == null || price < 0.0) {
                    sender.sendMessage(Component.text("Invalid price '${args[3]}'. Example: 500", NamedTextColor.RED))
                    return
                }
                val tmpl = args[4]
                val name = args.drop(5).joinToString(" ")
                val created = PropertyManager.createPropertyAtDoor(sender, id, price, tmpl, name) ?: return
                sender.sendMessage(
                    Component.text("[Property] ", accent, TextDecoration.BOLD)
                        .append(Component.text("Created '${created.displayName}' (id: ${created.id}, $${created.price.toInt()}, template: ${created.templateId}) at door (${created.doorX},${created.doorY},${created.doorZ}). Right-click the door to buy/enter!", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, false))
                )
            }
            "delete" -> {
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog prop delete <property_id>", NamedTextColor.YELLOW))
                    return
                }
                if (PropertyManager.deleteProperty(id)) {
                    sender.sendMessage(Component.text("[Property] Deleted property '$id'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("Property '$id' not found.", NamedTextColor.RED))
                }
            }
            "give" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog prop give <player> <property_id>", NamedTextColor.YELLOW))
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run { notOnline(sender, args[2]); return }
                val def = PropertyManager.getProperty(args[3]) ?: run {
                    sender.sendMessage(Component.text("Property '${args[3]}' not found.", NamedTextColor.RED))
                    return
                }
                val inst = PropertyManager.purchaseOrGrantProperty(target, def, freeGrant = true)
                if (inst != null) {
                    sender.sendMessage(Component.text("[Property] Granted '${def.displayName}' to ${target.name} (grid cell #${inst.gridIndex}).", NamedTextColor.GREEN))
                }
            }
            "invite" -> {
                if (sender !is Player) { playerOnly(sender); return }
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog prop invite <property_id> <player>", NamedTextColor.YELLOW))
                    return
                }
                val guest = Bukkit.getPlayerExact(args[3]) ?: run { notOnline(sender, args[3]); return }
                if (PropertyManager.inviteGuest(sender, args[2], guest)) {
                    sender.sendMessage(Component.text("[Property] Invited ${guest.name} as a roommate to '${args[2]}'.", NamedTextColor.GREEN))
                    guest.sendMessage(Component.text("[Property] ${sender.name} invited you to their property '${args[2]}'! Right-click the door to visit.", accent))
                } else {
                    sender.sendMessage(Component.text("You don't own '${args[2]}' or player cannot be invited.", NamedTextColor.RED))
                }
            }
            "kick" -> {
                if (sender !is Player) { playerOnly(sender); return }
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog prop kick <property_id> <player>", NamedTextColor.YELLOW))
                    return
                }
                val guest = Bukkit.getOfflinePlayer(args[3])
                if (PropertyManager.kickGuest(sender, args[2], guest.uniqueId)) {
                    sender.sendMessage(Component.text("[Property] Removed ${args[3]} from '${args[2]}'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("Could not find guest '${args[3]}' in your property '${args[2]}'.", NamedTextColor.RED))
                }
            }
            "exit" -> {
                if (sender !is Player) { playerOnly(sender); return }
                if (!PropertyManager.exitInterior(sender)) {
                    sender.sendMessage(Component.text("You are not inside a property interior.", NamedTextColor.GRAY))
                }
            }
            "list" -> {
                val ids = PropertyManager.propertyIds()
                val tmpls = PropertyManager.templateIds()
                sender.sendMessage(Component.text("=== North City Properties (${ids.size}) | Owned Instances: ${PropertyManager.instanceCount()} ===", accent, TextDecoration.BOLD))
                for (pid in ids) {
                    val d = PropertyManager.getProperty(pid) ?: continue
                    sender.sendMessage(Component.text("• ${d.id} — ${d.displayName} ($${d.price.toInt()}, template: ${d.templateId})", NamedTextColor.WHITE))
                }
                sender.sendMessage(Component.text("Available Templates: ${tmpls.joinToString(", ")}", NamedTextColor.GRAY))
            }
            else -> sender.sendMessage(
                Component.text("Usage: /ncdialog prop <create|delete|list|pos1|pos2|save|give|invite|kick|exit>", NamedTextColor.YELLOW)
            )
        }
    }

    private fun handleNodeCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "add" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val id = args.getOrNull(2)
                if (id.isNullOrBlank()) {
                    sender.sendMessage(Component.text("Usage: /ncdialog node add <node_id>", NamedTextColor.YELLOW))
                    return
                }
                val node = WaypointGraph.addNode(id, sender.location)
                sender.sendMessage(
                    Component.text("[NorthCity Nodes] ", accent)
                        .append(Component.text("Saved waypoint '${node.id}' at (${node.x.toInt()}, ${node.y.toInt()}, ${node.z.toInt()}).", NamedTextColor.GREEN))
                )
            }
            "link" -> {
                val a = args.getOrNull(2)
                val b = args.getOrNull(3)
                if (a.isNullOrBlank() || b.isNullOrBlank()) {
                    sender.sendMessage(Component.text("Usage: /ncdialog node link <node1> <node2>", NamedTextColor.YELLOW))
                    return
                }
                if (WaypointGraph.link(a, b)) {
                    sender.sendMessage(Component.text("[NorthCity Nodes] Linked '$a' <-> '$b'.", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("Could not link '$a' and '$b' (ensure both exist in the same world).", NamedTextColor.RED))
                }
            }
            "unlink" -> {
                val a = args.getOrNull(2)
                val b = args.getOrNull(3)
                if (a.isNullOrBlank() || b.isNullOrBlank()) {
                    sender.sendMessage(Component.text("Usage: /ncdialog node unlink <node1> <node2>", NamedTextColor.YELLOW))
                    return
                }
                if (WaypointGraph.unlink(a, b)) {
                    sender.sendMessage(Component.text("[NorthCity Nodes] Unlinked '$a' <-> '$b'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("No link found between '$a' and '$b'.", NamedTextColor.RED))
                }
            }
            "autolink" -> {
                val radius = args.getOrNull(2)?.toDoubleOrNull()?.coerceIn(4.0, 64.0) ?: 24.0
                val worldName = (sender as? Player)?.world?.name
                val added = WaypointGraph.autoLinkNearby(worldName, radius)
                sender.sendMessage(Component.text("[NorthCity Nodes] Auto-linked $added street connection(s) within ${radius.toInt()}m!", NamedTextColor.GREEN))
            }
            "debug" -> {
                if (sender !is Player) { playerOnly(sender); return }
                AdminSetupMenuManager.toggleNodeDebugParticles(sender)
            }
            "check" -> {
                val wName = (sender as? Player)?.world?.name ?: Bukkit.getWorlds().first().name
                val rep = WaypointGraph.checkConnectivity(wName)
                sender.sendMessage(Component.text("[Waypoints Check] Nodes: ${rep.totalNodes} | Links: ${rep.totalLinks} | Groups: ${rep.componentCount} | Isolated: ${rep.isolatedNodeIds.size}", NamedTextColor.AQUA))
                if (rep.isolatedNodeIds.isNotEmpty()) {
                    sender.sendMessage(Component.text("Isolated: ${rep.isolatedNodeIds.joinToString(", ")}", NamedTextColor.RED))
                }
            }
            "remove" -> {
                val id = args.getOrNull(2)
                if (id.isNullOrBlank()) {
                    sender.sendMessage(Component.text("Usage: /ncdialog node remove <node_id>", NamedTextColor.YELLOW))
                    return
                }
                if (WaypointGraph.removeNode(id)) {
                    sender.sendMessage(Component.text("[NorthCity Nodes] Removed waypoint '$id'.", NamedTextColor.YELLOW))
                } else {
                    sender.sendMessage(Component.text("Waypoint '$id' not found.", NamedTextColor.RED))
                }
            }
            "list" -> {
                val ids = WaypointGraph.allIds()
                sender.sendMessage(
                    Component.text("[NorthCity Nodes (${ids.size})] ", accent)
                        .append(Component.text(if (ids.isEmpty()) "None yet. Use /ncdialog node add <id>" else ids.joinToString(", "), NamedTextColor.WHITE))
                )
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog node <add|link|remove|list>", NamedTextColor.YELLOW))
        }
    }

    private fun handleNpcCommand(sender: CommandSender, args: Array<out String>) {
        when (args.getOrNull(1)?.lowercase()) {
            "spawn" -> {
                if (sender !is Player) { playerOnly(sender); return }
                val customName = args.drop(3).joinToString(" ").trim()
                when (args.getOrNull(2)?.lowercase()) {
                    "homeless" -> {
                        val name = args.drop(3).joinToString(" ").ifBlank { "Old Eddie" }
                        StealManager.spawnTestCitizen(sender.location, name, jobId = "homeless")
                        sender.sendMessage(Component.text("Spawned Homeless NPC '$name' (asks nearby players for $1-$15).", NamedTextColor.GREEN))
                    }
                    "citizen" -> {
                        val name = customName.ifBlank { "North City Citizen" }
                        StealManager.spawnTestCitizen(sender.location, name)
                        sender.sendMessage(Component.text("[NorthCity] Spawned stealable citizen '$name'. Shift behind them to steal!", NamedTextColor.GREEN))
                    }
                    "cop", "police" -> {
                        val name = customName.ifBlank { "Officer Marcus" }
                        PoliceWantedManager.spawnTestCop(sender.location, name)
                        sender.sendMessage(Component.text("[NorthCity] Spawned armed patrol cop '$name' (stealable bag with Pistol + Ammo).", NamedTextColor.AQUA))
                    }
                    else -> sender.sendMessage(Component.text("Usage: /ncdialog npc spawn <citizen|cop> [name]", NamedTextColor.YELLOW))
                }
            }
            "create" -> {
                if (sender !is Player) { playerOnly(sender); return }
                if (args.size < 5) {
                    sender.sendMessage(Component.text("Usage: /ncdialog npc create <id> <citizen|cop> <Display Name...>", NamedTextColor.YELLOW))
                    return
                }
                val id = args[2]
                val role = NpcRole.parse(args[3])
                val name = args.drop(4).joinToString(" ")
                val profile = NpcLifeManager.createProfileAtLocation(id, role, name, sender.location)
                sender.sendMessage(
                    Component.text("[NorthCity Life] ", accent)
                        .append(Component.text("Created scheduled ${profile.role} '${profile.name}' (npcs/${profile.id}.yml) with home node '${profile.homeNodeId}'.", NamedTextColor.GREEN))
                )
            }
            "region" -> {
                if (args.size < 4) {
                    sender.sendMessage(Component.text("Usage: /ncdialog npc region <profile_id> <wg_region_id>", NamedTextColor.YELLOW))
                    return
                }
                if (NpcLifeManager.setProfileRegion(args[2], args[3])) {
                    sender.sendMessage(Component.text("[NorthCity Life] Bound NPC '${args[2]}' to WorldGuard region '${args[3]}'!", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("Unknown NPC profile '${args[2]}'.", NamedTextColor.RED))
                }
            }
            "installbatch1" -> {
                com.northcity.dialog.npc.CityRosterBatch1.ensureBatch1Installed(plugin, forceReinstall = true)
                DialogueRegistry.loadAll(plugin)
                NpcLifeManager.reload(plugin)
                sender.sendMessage(Component.text("[NorthCity Roster] Cleaned legacy test NPCs & installed Region 1 'Rustside' (10 Low-Budget + 2 Mid-Budget OG Kush Citizens + 3 Police Officers + 15 Dialogues & Skins)!", NamedTextColor.GREEN))
            }
            "list" -> {
                val day = NpcLifeManager.currentInGameDay()
                val all = NpcLifeManager.allProfiles()
                sender.sendMessage(Component.text("=== North City Scheduled NPCs (${all.size}) — Day $day ===", accent, TextDecoration.BOLD))
                for (p in all) {
                    val st = NpcLifeManager.getState(p.id)
                    val statusText = when {
                        st == null -> "UNSPAWNED"
                        st.isDead() -> "DEAD (${st.remainingDeadSeconds() / 60}m ${st.remainingDeadSeconds() % 60}s)"
                        st.isInsideHome -> "AT HOME (${st.currentActivity})"
                        else -> "ACTIVE @ ${st.currentNodeId.ifBlank { "?" }} (${st.currentActivity})"
                    }
                    val disarmTag = if (p.role == NpcRole.COP && st != null && st.isDisarmed(day)) {
                        " [UNARMED: ${st.remainingDisarmedDays(day)}d left]"
                    } else ""
                    val nightTag = if (p.personality.nocturnal) " [NIGHT]" else ""
                    sender.sendMessage(
                        Component.text("• ${p.id} ", NamedTextColor.WHITE)
                            .append(Component.text("(${p.role}$nightTag) ", if (p.role == NpcRole.COP) NamedTextColor.AQUA else NamedTextColor.YELLOW))
                            .append(Component.text("-> $statusText$disarmTag", NamedTextColor.GRAY))
                    )
                }
            }
            "info" -> {
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog npc info <npc_id>", NamedTextColor.YELLOW))
                    return
                }
                val p = NpcLifeManager.getProfile(id) ?: run {
                    sender.sendMessage(Component.text("NPC profile '$id' not found.", NamedTextColor.RED))
                    return
                }
                val st = NpcLifeManager.getState(p.id)
                val day = NpcLifeManager.currentInGameDay()
                sender.sendMessage(Component.text("=== ${p.name} (${p.role}) ===", accent, TextDecoration.BOLD))
                sender.sendMessage(Component.text("Story: ${p.story}", NamedTextColor.WHITE))
                sender.sendMessage(Component.text("Traits: ${p.personality.traits.joinToString(", ")} | Nocturnal: ${p.personality.nocturnal}", NamedTextColor.GRAY))
                sender.sendMessage(Component.text("Schedule: ${p.schedule.joinToString(" | ") { "${it.timeLabel}->${it.targetNodeId}(${it.action})" }}", NamedTextColor.GRAY))
                if (st != null) {
                    val deadInfo = if (st.isDead()) "${st.remainingDeadSeconds()}s left" else "Alive"
                    val gunInfo = if (p.role == NpcRole.COP) {
                        if (st.isDisarmed(day)) "DISARMED (${st.remainingDisarmedDays(day)} in-game days left)" else "ARMED"
                    } else "N/A"
                    sender.sendMessage(Component.text("Status: $deadInfo | Weapon: $gunInfo", NamedTextColor.YELLOW))
                }
            }
            "respawn" -> {
                val id = args.getOrNull(2) ?: run {
                    sender.sendMessage(Component.text("Usage: /ncdialog npc respawn <npc_id>", NamedTextColor.YELLOW))
                    return
                }
                if (NpcLifeManager.forceRespawn(id)) {
                    sender.sendMessage(Component.text("[NorthCity Life] Forced respawn of '$id'.", NamedTextColor.GREEN))
                } else {
                    sender.sendMessage(Component.text("NPC '$id' not found.", NamedTextColor.RED))
                }
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog npc <spawn|create|list|info|respawn>", NamedTextColor.YELLOW))
        }
    }

    private fun handleTrustCommand(sender: CommandSender, args: Array<out String>) {
        // /ncdialog trust <player> <npc_id> <get|add|set> [amount]
        if (args.size < 4) {
            sender.sendMessage(Component.text("Usage: /ncdialog trust <player> <npc_id> <get|add|set> [amount]", NamedTextColor.YELLOW))
            return
        }
        val target = Bukkit.getPlayerExact(args[1]) ?: run { notOnline(sender, args[1]); return }
        val npcId = args[2]
        when (args[3].lowercase()) {
            "get" -> {
                val valNow = NpcLifeManager.getTrust(target.uniqueId, npcId)
                sender.sendMessage(Component.text("[Trust] ${target.name} <-> $npcId: $valNow", accent))
            }
            "add" -> {
                val amt = args.getOrNull(4)?.toIntOrNull() ?: 0
                val updated = NpcLifeManager.addTrust(target.uniqueId, npcId, amt)
                sender.sendMessage(Component.text("[Trust] ${target.name} <-> $npcId is now $updated.", NamedTextColor.GREEN))
            }
            "set" -> {
                val amt = args.getOrNull(4)?.toIntOrNull() ?: 0
                val updated = NpcLifeManager.setTrust(target.uniqueId, npcId, amt)
                sender.sendMessage(Component.text("[Trust] ${target.name} <-> $npcId set to $updated.", NamedTextColor.GREEN))
            }
            else -> sender.sendMessage(Component.text("Use get, add, or set.", NamedTextColor.YELLOW))
        }
    }

    private fun playerOnly(sender: CommandSender): Boolean {
        sender.sendMessage(Component.text("Run this command in-game as a player.", NamedTextColor.RED))
        return true
    }

    private fun notOnline(sender: CommandSender, name: String): Boolean {
        sender.sendMessage(Component.text("Player '$name' is not online.", NamedTextColor.RED))
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>
    ): MutableList<String> {
        return when (args.size) {
            1 -> listOf("setup", "invlock", "test", "start", "say", "sale", "rank", "atm", "bank", "cinematic", "reset", "intro", "db", "customer", "phone", "map", "stash", "meetup", "supplier", "dealer", "shop", "eco", "catalog", "item", "plant", "quest", "farm", "machine", "job", "prop", "node", "npc", "trust", "time", "police", "moneyfx", "close", "list", "reload", "status")
                .filter { it.startsWith(args[0], ignoreCase = true) }
                .toMutableList()
            2 -> when (args[0].lowercase()) {
                "start", "say", "close", "trust" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[1], true) }.toMutableList()
                "police" -> listOf("investigating", "arrest", "dead", "clear").filter { it.startsWith(args[1], true) }.toMutableList()
                "npc" -> listOf("spawn", "create", "region", "installbatch1", "list", "info", "respawn").filter { it.startsWith(args[1], true) }.toMutableList()
                "rank", "xp" -> listOf("get", "set", "addxp", "unlocks", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "atm" -> listOf("add", "remove", "list", "open").filter { it.startsWith(args[1], true) }.toMutableList()
                "bank" -> listOf("open").filter { it.startsWith(args[1], true) }.toMutableList()
                "cinematic", "cin" -> listOf("title").filter { it.startsWith(args[1], true) }.toMutableList()
                "reset", "wipe" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[1], true) }.toMutableList()
                "intro" -> listOf("start", "done", "reset", "status").filter { it.startsWith(args[1], true) }.toMutableList()
                "db", "database" -> listOf("status", "migrate").filter { it.startsWith(args[1], true) }.toMutableList()
                "invlock", "backpack" -> listOf("status", "slots", "bypass", "refresh").filter { it.startsWith(args[1], true) }.toMutableList()
                "sale", "sales" -> listOf("open", "spawnfancy", "link", "unlink", "links").filter { it.startsWith(args[1], true) }.toMutableList()
                "customer", "customers" -> listOf("region", "walktest", "interact", "spawnfancy", "link", "unlink", "links", "spawn", "unlock", "remove", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "phone" -> listOf("open", "give", "testorder").filter { it.startsWith(args[1], true) }.toMutableList()
                "map" -> listOf("aerial", "open", "item", "clear", "poi").filter { it.startsWith(args[1], true) }.toMutableList()
                "stash", "stashes" -> listOf("give", "add", "remove", "list", "paygive", "payadd", "payremove", "paylist").filter { it.startsWith(args[1], true) }.toMutableList()
                "meetup", "meetups" -> listOf("add", "region", "remove", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "supplier", "suppliers" -> listOf("trust", "debt", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "dealer", "dealers" -> listOf("spawn", "open", "unlock", "testreferral", "remove", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "shop", "shops" -> listOf("spawn", "open", "remove", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "eco", "money" -> listOf("give", "take", "balance", "bankgive", "banktake", "bankset", "cashitem").filter { it.startsWith(args[1], true) }.toMutableList()
                "catalog", "items", "shopitems" -> Schedule1Category.entries.map { it.id }.filter { it.startsWith(args[1], true) }.toMutableList()
                "item" -> listOf("give", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "plant", "plants" -> listOf("list", "give").filter { it.startsWith(args[1], true) }.toMutableList()
                "quest", "obj" -> listOf("set", "addobj", "addregion", "progress", "complete", "clear", "pos", "demo").filter { it.startsWith(args[1], true) }.toMutableList()
                "farm" -> listOf("give", "kit", "kit_pro").filter { it.startsWith(args[1], true) }.toMutableList()
                "machine" -> listOf("give").filter { it.startsWith(args[1], true) }.toMutableList()
                "job" -> listOf("list", "info").filter { it.startsWith(args[1], true) }.toMutableList()
                "prop", "property" -> listOf("create", "delete", "list", "pos1", "pos2", "save", "give", "invite", "kick", "exit").filter { it.startsWith(args[1], true) }.toMutableList()
                "node" -> listOf("add", "link", "unlink", "autolink", "debug", "check", "remove", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "moneyfx" -> (listOf("cash", "bank") + Bukkit.getOnlinePlayers().map { it.name }).filter { it.startsWith(args[1], true) }.toMutableList()
                else -> mutableListOf()
            }
            3 -> when (args[0].lowercase()) {
                "start" -> DialogueRegistry.ids().filter { it.startsWith(args[2], true) }.toMutableList()
                "police" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                "npc" -> when (args[1].lowercase()) {
                    "spawn" -> listOf("citizen", "cop", "homeless").filter { it.startsWith(args[2], true) }.toMutableList()
                    "info", "respawn" -> NpcLifeManager.allProfiles().map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "sale", "sales" -> when (args[1].lowercase()) {
                    "open" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                    "unlink" -> FancyNpcsHook.allCitizenLinks().keys.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "customer", "customers" -> when (args[1].lowercase()) {
                    "spawn", "spawnfancy", "interact" -> CustomerOrderManager.customerIds().filter { it.startsWith(args[2], true) }.toMutableList()
                    "unlock" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                    "unlink" -> FancyNpcsHook.allCustomerLinks().keys.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "phone" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                "map" -> if (args[1].equals("poi", true)) listOf("add", "remove", "list").filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "stash", "stashes" -> when (args[1].lowercase()) {
                    "remove" -> SupplierManager.allStashes().map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                    "paygive" -> SupplierManager.supplierIds().filter { it.startsWith(args[2], true) }.toMutableList()
                    "payremove" -> SupplierPaymentStashManager.allPayStashes().map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "meetup", "meetups" -> if (args[1].equals("remove", true)) SupplierManager.allMeetupSpots().map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "customer", "customers" -> when (args[1].lowercase()) {
                    "unlock" -> (listOf("all") + CustomerOrderManager.customerIds()).filter { it.startsWith(args[3], true) }.toMutableList()
                    "interact" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[3], true) }.toMutableList()
                    "link" -> CustomerOrderManager.customerIds().filter { it.startsWith(args[3], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "supplier", "suppliers" -> if (args[1].lowercase() in listOf("trust", "debt")) Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "dealer", "dealers" -> when (args[1].lowercase()) {
                    "spawn", "open" -> DealerManager.dealerIds().filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "shop", "shops" -> when (args[1].lowercase()) {
                    "spawn", "open" -> ShopManager.shopIds().filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "eco", "money" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                "item" -> when (args[1].lowercase()) {
                    "give" -> (Schedule1Catalog.allIds() + Bukkit.getOnlinePlayers().map { it.name }).filter { it.startsWith(args[2], true) }.toMutableList()
                    "list" -> Schedule1Category.entries.map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "plant", "plants" -> if (args[1].equals("give", true)) (listOf("all") + PlantDecoType.entries.map { it.id }).filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "quest", "obj" -> when (args[1].lowercase()) {
                    "demo" -> mutableListOf()
                    "pos" -> listOf("-470", "-380", "-310", "-240").filter { it.startsWith(args[2]) }.toMutableList()
                    else -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                }
                "farm" -> if (args[1].equals("give", true)) {
                    (listOf("pot", "grow_tent", "soil", "long_soil", "extra_soil", "fertilizer", "pgr", "speed_grow", "water", "cutter", "electric_trimmers", "sprinkler", "big_sprinkler", "soil_pourer", "baggie", "jar", "cuke", "energy_drink", "coca_leaf", "crystal", "powder", "seed_og_kush", "seed_sour_diesel", "seed_green_crack", "seed_granddaddy_purple", "bud_og_kush", "bud_sour_diesel", "bud_green_crack", "bud_granddaddy_purple", "jar_og_kush", "jar_sour_diesel", "jar_green_crack", "jar_granddaddy_purple") + Bukkit.getOnlinePlayers().map { it.name })
                        .filter { it.startsWith(args[2], true) }.toMutableList()
                } else mutableListOf()
                "machine" -> if (args[1].equals("give", true)) {
                    listOf("packaging", "mixing", "drying", "chemistry", "lab_oven", "cauldron", "brick_press").filter { it.startsWith(args[2], true) }.toMutableList()
                } else mutableListOf()
                "job" -> if (args[1].equals("info", true)) JobRegistry.allIds().filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "prop", "property" -> when (args[1].lowercase()) {
                    "delete", "invite", "kick" -> PropertyManager.propertyIds().filter { it.startsWith(args[2], true) }.toMutableList()
                    "give" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "node" -> if (args[1].lowercase() in listOf("link", "remove")) WaypointGraph.allIds().filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "trust" -> NpcLifeManager.allProfiles().map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                "moneyfx" -> if (args[1].lowercase() in listOf("cash", "bank")) {
                    listOf("+300", "-50", "+1500").filter { it.startsWith(args[2]) }.toMutableList()
                } else {
                    listOf("cash", "bank").filter { it.startsWith(args[2], true) }.toMutableList()
                }
                else -> mutableListOf()
            }
            4 -> when (args[0].lowercase()) {
                "supplier", "suppliers" -> if (args[1].lowercase() in listOf("trust", "debt")) SupplierManager.supplierIds().filter { it.startsWith(args[3], true) }.toMutableList() else mutableListOf()
                "dealer", "dealers" -> if (args[1].equals("open", true)) Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[3], true) }.toMutableList() else mutableListOf()
                "shop", "shops" -> if (args[1].equals("open", true)) Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[3], true) }.toMutableList() else mutableListOf()
                "eco", "money" -> if (args[1].lowercase() in listOf("give", "take")) listOf("100", "500", "1000", "5000").filter { it.startsWith(args[3]) }.toMutableList() else mutableListOf()
                "prop", "property" -> when (args[1].lowercase()) {
                    "give" -> PropertyManager.propertyIds().filter { it.startsWith(args[3], true) }.toMutableList()
                    "invite", "kick" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[3], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "node" -> if (args[1].equals("link", true)) WaypointGraph.allIds().filter { it.startsWith(args[3], true) }.toMutableList() else mutableListOf()
                "npc" -> if (args[1].equals("create", true)) listOf("citizen", "cop").filter { it.startsWith(args[3], true) }.toMutableList() else mutableListOf()
                "trust" -> listOf("get", "add", "set").filter { it.startsWith(args[3], true) }.toMutableList()
                "moneyfx" -> listOf("+300", "-50", "+1500").filter { it.startsWith(args[3]) }.toMutableList()
                else -> mutableListOf()
            }
            5 -> if (args[0].lowercase() in listOf("prop", "property") && args[1].equals("create", true)) {
                PropertyManager.templateIds().filter { it.startsWith(args[4], true) }.toMutableList()
            } else mutableListOf()
            else -> mutableListOf()
        }
    }
}
