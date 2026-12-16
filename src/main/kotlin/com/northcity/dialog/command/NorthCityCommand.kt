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
        if (!sender.hasPermission("northcity.dialog.admin") && !sender.isOp) {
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

            "time" -> {
                val world = (sender as? Player)?.world ?: NpcLifeManager.getPrimaryWorld()
                if (world == null) {
                    sender.sendMessage(Component.text("No loaded world found.", NamedTextColor.RED))
                    return true
                }
                val day = NpcLifeManager.currentInGameDay(world)
                val clock = NpcLifeManager.formatInGameClock(world.time)
                sender.sendMessage(
                    Component.text("[NorthCity Clock] ", accent, TextDecoration.BOLD)
                        .append(Component.text("Day $day — $clock (${world.time} ticks)", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
            }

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
                    Component.text("[NorthCityDialog v2.9.0] ", accent)
                        .append(Component.text("Day $day | NPCs: ${NpcLifeManager.count()} | Nodes: ${WaypointGraph.count()} | Vault: ${MoneyHook.isVaultConnected()}$extra", NamedTextColor.GRAY))
                )
            }

            else -> {
                sender.sendMessage(
                    Component.text("Usage: ", accent)
                        .append(Component.text("/ncdialog <test|start|say|catalog|item|plant|quest|farm|machine|job|prop|node|npc|trust|time|police|moneyfx|close|list|reload|status>", NamedTextColor.WHITE))
                )
            }
        }
        return true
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
            "clear" -> {
                val target = if (args.size >= 3) Bukkit.getPlayerExact(args[2]) else (sender as? Player)
                if (target == null) { sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED)); return }
                ObjectiveManager.clearQuest(target)
                sender.sendMessage(Component.text("[Quest] Cleared objectives HUD for ${target.name}.", NamedTextColor.YELLOW))
            }
            else -> sender.sendMessage(Component.text("Usage: /ncdialog quest <demo|set|addobj|progress|complete|clear>", NamedTextColor.YELLOW))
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
            1 -> listOf("test", "start", "say", "catalog", "item", "plant", "quest", "farm", "machine", "job", "prop", "node", "npc", "trust", "time", "police", "moneyfx", "close", "list", "reload", "status")
                .filter { it.startsWith(args[0], ignoreCase = true) }
                .toMutableList()
            2 -> when (args[0].lowercase()) {
                "start", "say", "close", "trust" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[1], true) }.toMutableList()
                "police" -> listOf("investigating", "arrest", "dead", "clear").filter { it.startsWith(args[1], true) }.toMutableList()
                "npc" -> listOf("spawn", "create", "list", "info", "respawn").filter { it.startsWith(args[1], true) }.toMutableList()
                "catalog", "items", "shopitems" -> Schedule1Category.entries.map { it.id }.filter { it.startsWith(args[1], true) }.toMutableList()
                "item" -> listOf("give", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "plant", "plants" -> listOf("list", "give").filter { it.startsWith(args[1], true) }.toMutableList()
                "quest", "obj" -> listOf("set", "addobj", "progress", "complete", "clear", "demo").filter { it.startsWith(args[1], true) }.toMutableList()
                "farm" -> listOf("give", "kit", "kit_pro").filter { it.startsWith(args[1], true) }.toMutableList()
                "machine" -> listOf("give").filter { it.startsWith(args[1], true) }.toMutableList()
                "job" -> listOf("list", "info").filter { it.startsWith(args[1], true) }.toMutableList()
                "prop", "property" -> listOf("create", "delete", "list", "pos1", "pos2", "save", "give", "invite", "kick", "exit").filter { it.startsWith(args[1], true) }.toMutableList()
                "node" -> listOf("add", "link", "remove", "list").filter { it.startsWith(args[1], true) }.toMutableList()
                "moneyfx" -> (listOf("cash", "bank") + Bukkit.getOnlinePlayers().map { it.name }).filter { it.startsWith(args[1], true) }.toMutableList()
                else -> mutableListOf()
            }
            3 -> when (args[0].lowercase()) {
                "start" -> DialogueRegistry.ids().filter { it.startsWith(args[2], true) }.toMutableList()
                "police" -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList()
                "npc" -> when (args[1].lowercase()) {
                    "spawn" -> listOf("citizen", "cop").filter { it.startsWith(args[2], true) }.toMutableList()
                    "info", "respawn" -> NpcLifeManager.allProfiles().map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "item" -> when (args[1].lowercase()) {
                    "give" -> (Schedule1Catalog.allIds() + Bukkit.getOnlinePlayers().map { it.name }).filter { it.startsWith(args[2], true) }.toMutableList()
                    "list" -> Schedule1Category.entries.map { it.id }.filter { it.startsWith(args[2], true) }.toMutableList()
                    else -> mutableListOf()
                }
                "plant", "plants" -> if (args[1].equals("give", true)) (listOf("all") + PlantDecoType.entries.map { it.id }).filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "quest", "obj" -> if (args[1].lowercase() != "demo") Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[2], true) }.toMutableList() else mutableListOf()
                "farm" -> if (args[1].equals("give", true)) {
                    (listOf("pot", "grow_tent", "soil", "long_soil", "extra_soil", "fertilizer", "pgr", "speed_grow", "water", "cutter", "electric_trimmers", "sprinkler", "big_sprinkler", "soil_pourer", "baggie", "jar", "cuke", "energy_drink", "coca_leaf", "crystal", "powder", "seed_og_kush", "seed_sour_diesel", "seed_green_crack", "seed_granddaddy_purple", "bud_og_kush", "bud_sour_diesel", "bud_green_crack", "bud_granddaddy_purple", "jar_og_kush", "jar_sour_diesel", "jar_green_crack", "jar_granddaddy_purple") + Bukkit.getOnlinePlayers().map { it.name })
                        .filter { it.startsWith(args[2], true) }.toMutableList()
                } else mutableListOf()
                "machine" -> if (args[1].equals("give", true)) {
                    listOf("packaging", "mixing", "drying").filter { it.startsWith(args[2], true) }.toMutableList()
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
