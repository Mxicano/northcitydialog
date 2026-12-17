package com.northcity.dialog.sales

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.CustomerProfile
import com.northcity.dialog.phone.LivingStatus
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneySlot
import com.northcity.dialog.shop.ShopManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import com.northcity.dialog.compat.FancyNpcsHook
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class StreetDealHolder(
    val playerUuid: UUID,
    val npcUuid: UUID?,
    val cooldownKeyId: String,
    val dealLocation: Location,
    val npcProfileId: String?,
    val npcName: String,
    val productKind: CustomItemKind,
    val strain: StrainType?,
    val rarity: ProductRarity,
    val mixed: Boolean,
    val previewStack: ItemStack,
    val productDisplayTitle: String,
    val suggestedUnitPrice: Double,
    var askingUnitPrice: Double,
    val nightBonusActive: Boolean,
    val npcTrust: Int,
    val customerStatus: LivingStatus?,
    val dayKey: Long
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object StreetSaleManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val BLUE = TextColor.color(0x58C4F6)
    private val RED = TextColor.color(0xFF5E5E)

    private val dailyDealCooldown = ConcurrentHashMap.newKeySet<String>()
    private val interactDebounceMs = ConcurrentHashMap<UUID, Long>()
    private val rng = Random()

    private lateinit var plugin: Plugin

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        dailyDealCooldown.clear()
        interactDebounceMs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun clearStaleDays(currentDay: Long) {
        dailyDealCooldown.removeIf { !it.startsWith("$currentDay:") }
    }

    private fun isNightTime(worldTime: Long): Boolean {
        val t = ((worldTime % 24_000L) + 24_000L) % 24_000L
        return t in 13_000L..23_000L
    }



    fun openStreetDealForCustomer(player: Player, customer: CustomerProfile, npcLocation: Location = player.location): Boolean {
        return openStreetDealInternal(
            player = player,
            npcEntity = null,
            cooldownKeyId = "cust:${customer.id}",
            dealLocation = npcLocation,
            npcProfileId = customer.id,
            npcName = customer.name,
            customerStatus = customer.status,
            playVoice = false
        )
    }

    fun openStreetDealForExternalNpc(
        player: Player,
        npcKey: String,
        npcDisplayName: String,
        npcLocation: Location = player.location
    ): Boolean {
        return openStreetDealInternal(
            player = player,
            npcEntity = null,
            cooldownKeyId = npcKey.trim().lowercase(),
            dealLocation = npcLocation,
            npcProfileId = null,
            npcName = npcDisplayName,
            customerStatus = null,
            playVoice = true
        )
    }



    fun openCitizenDealDialog(
        player: Player,
        npcEntity: LivingEntity?,
        cooldownKeyId: String,
        dealLocation: Location,
        npcProfileId: String?,
        npcName: String,
        customerStatus: LivingStatus? = null
    ) {
        if (DialogManager.get(player.uniqueId) != null) return
        val voiceType = if (customerStatus == LivingStatus.LUXURY) {
            NpcVoiceType.VIP
        } else {
            val job = npcEntity?.let { NpcLifeManager.getJobId(it) } ?: "citizen"
            NpcVoiceManager.voiceForJob(job, npcName)
        }
        NpcVoiceManager.speak(player, voiceType, npcName, dealLocation)
        val hasPackaged = FarmingItems.isPackagedProduct(player.inventory.itemInMainHand)
        val theme = DialogConfig.themeForSpeaker(npcName)
        val opts = if (hasPackaged) {
            listOf("Offer a Deal (Sell Product)", "Leave (Nevermind)")
        } else {
            listOf("Leave (Nevermind)")
        }
        val text = if (hasPackaged) {
            "Hey... keep it quiet. You trying to sell me what's in your hand?"
        } else {
            "Just walking around North City. Got something to show me, or just saying hello?"
        }
        val session = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = npcName,
            rawText = text,
            rawOptions = opts,
            origin = player.location.clone(),
            onSelectOption = { idx ->
                if (hasPackaged && idx == 0) {
                    openStreetDealInternal(
                        player = player,
                        npcEntity = npcEntity,
                        cooldownKeyId = cooldownKeyId,
                        dealLocation = dealLocation,
                        npcProfileId = npcProfileId,
                        npcName = npcName,
                        customerStatus = customerStatus,
                        playVoice = false
                    )
                }
            },
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
    }

    private fun openStreetDealInternal(
        player: Player,
        npcEntity: LivingEntity?,
        cooldownKeyId: String,
        dealLocation: Location,
        npcProfileId: String?,
        npcName: String,
        customerStatus: LivingStatus?,
        playVoice: Boolean
    ): Boolean {
        if (!DialogConfig.sales.enabled) return false
        val uuid = player.uniqueId
        val now = System.currentTimeMillis()
        val last = interactDebounceMs[uuid] ?: 0L
        if (now - last < 240L) return false
        interactDebounceMs[uuid] = now

        val mainHand = player.inventory.itemInMainHand
        if (!FarmingItems.isPackagedProduct(mainHand)) {
            player.sendMessage(
                Component.text("[$npcName] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("Hold a packaged Baggie, 5x Jar, or 20x Brick in your hand to make an offer.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            return false
        }

        if (playVoice) {
            val voiceType = if (customerStatus == LivingStatus.LUXURY) {
                NpcVoiceType.VIP
            } else {
                val voiceJob = npcEntity?.let { NpcLifeManager.getJobId(it) } ?: "citizen"
                NpcVoiceManager.voiceForJob(voiceJob, npcName)
            }
            NpcVoiceManager.speak(player, voiceType, npcName, dealLocation)
        }

        val day = player.world.fullTime / 24_000L
        if (dailyDealCooldown.size > 3000) clearStaleDays(day)
        val cdKey = "$day:$uuid:$cooldownKeyId"

        if (cdKey in dailyDealCooldown) {
            player.sendMessage(
                Component.text("[$npcName] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("I'm good for today, catch me tomorrow.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 1.05f)
            return false
        }

        val kind = FarmingItems.getKind(mainHand) ?: return false
        val strain = FarmingItems.getStrain(mainHand)
        if (kind != CustomItemKind.BRICK && strain == null) return false
        val rarity = FarmingItems.getRarity(mainHand)
        val mixed = FarmingItems.isMixed(mainHand)

        val trust = if (npcProfileId != null) NpcLifeManager.getTrust(uuid, npcProfileId) else 0
        val nightActive = isNightTime(player.world.time)
        val nightMult = if (nightActive) DialogConfig.sales.nightBonusMultiplier else 1.0
        val trustMult = 1.0 + (trust.coerceIn(-20, 100) * 0.002)
        val statusMult = 1.0 + ((customerStatus?.ordinal ?: 1) * 0.05)

        val baseVal = FarmingItems.calculatePackagedUnitValue(mainHand)
        val suggested = kotlin.math.round(baseVal * nightMult * trustMult * statusMult).coerceAtLeast(10.0)
        val displayTitle = mainHand.itemMeta?.displayName()
            ?.let { PlainTextComponentSerializer.plainText().serialize(it) }
            ?: (strain?.displayName ?: "Product")

        val holder = StreetDealHolder(
            playerUuid = uuid,
            npcUuid = npcEntity?.uniqueId,
            cooldownKeyId = cooldownKeyId,
            dealLocation = dealLocation.clone(),
            npcProfileId = npcProfileId,
            npcName = npcName,
            productKind = kind,
            strain = strain,
            rarity = rarity,
            mixed = mixed,
            previewStack = mainHand.clone().apply { amount = 1 },
            productDisplayTitle = displayTitle,
            suggestedUnitPrice = suggested,
            askingUnitPrice = suggested,
            nightBonusActive = nightActive,
            npcTrust = trust,
            customerStatus = customerStatus,
            dayKey = day
        )
        openDealMenu(player, holder)
        return true
    }

    private fun computeAcceptanceChance(holder: StreetDealHolder): Int {
        val ratio = holder.askingUnitPrice / holder.suggestedUnitPrice.coerceAtLeast(1.0)
        var chance = when {
            ratio <= 0.85 -> 99.0
            ratio <= 1.0 -> 86.0 + (1.0 - ratio) * 85.0
            ratio <= 1.25 -> 86.0 - (ratio - 1.0) * 140.0
            ratio <= 1.50 -> 51.0 - (ratio - 1.25) * 160.0
            else -> 11.0 - (ratio - 1.50) * 35.0
        }
        chance += ((holder.strain?.addictivenessPct ?: 25) * 0.25)
        chance += (holder.npcTrust.coerceIn(-40, 100) * 0.12)
        chance += ((holder.customerStatus?.ordinal ?: 0) * 2.5)
        return chance.roundToInt().coerceIn(5, 99)
    }

    private fun matchesHolderItem(item: ItemStack?, holder: StreetDealHolder): Boolean {
        if (item == null || item.type == Material.AIR) return false
        if (FarmingItems.getKind(item) != holder.productKind) return false
        if (FarmingItems.getStrain(item) != holder.strain) return false
        if (FarmingItems.getRarity(item) != holder.rarity) return false
        if (FarmingItems.isMixed(item) != holder.mixed) return false
        return true
    }

    private fun countMatchingInInventory(player: Player, holder: StreetDealHolder): Int {
        var total = 0
        for (item in player.inventory.contents) {
            if (matchesHolderItem(item, holder)) total += item!!.amount
        }
        return total
    }

    private fun consumeMatchingFromInventory(player: Player, holder: StreetDealHolder, needed: Int): Boolean {
        if (countMatchingInInventory(player, holder) < needed) return false
        var rem = needed
        val contents = player.inventory.contents
        for (slot in contents.indices) {
            val item = contents[slot] ?: continue
            if (!matchesHolderItem(item, holder)) continue
            if (item.amount <= rem) {
                rem -= item.amount
                player.inventory.setItem(slot, null)
            } else {
                item.amount -= rem
                rem = 0
            }
            if (rem <= 0) break
        }
        return true
    }

    private fun priceStepsFor(kind: CustomItemKind): Pair<Double, Double> = when (kind) {
        CustomItemKind.BRICK -> 50.0 to 150.0
        CustomItemKind.JAR -> 15.0 to 40.0
        else -> 5.0 to 15.0
    }

    private fun openDealMenu(player: Player, holder: StreetDealHolder) {
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Deal: ${holder.npcName}", ACCENT)
        )
        holder.inv = inv

        val sym = DialogConfig.moneyHud.currencySymbol
        val chance = computeAcceptanceChance(holder)
        val chanceCol = when {
            chance >= 75 -> GREEN
            chance >= 45 -> ACCENT
            else -> RED
        }
        val available = countMatchingInInventory(player, holder)
        val maxBulk = when (holder.productKind) {
            CustomItemKind.BRICK -> 1
            CustomItemKind.JAR -> 2
            else -> 5
        }
        val bulkQty = available.coerceIn(1, maxBulk)
        val (stepSmall, stepLarge) = priceStepsFor(holder.productKind)

        val prodPreview = holder.previewStack.clone()
        val nightLine = if (holder.nightBonusActive) "Night Curfew Bonus: +${((DialogConfig.sales.nightBonusMultiplier - 1.0) * 100).roundToInt()}% active!" else "Daytime Deal (Sell at night for bonus!)"
        val askStr = MoneyHook.formatCurrency(holder.askingUnitPrice, sym, false)
        val sugStr = MoneyHook.formatCurrency(holder.suggestedUnitPrice, sym, false)

        prodPreview.editMeta { m ->
            val lore = m.lore()?.toMutableList() ?: mutableListOf()
            lore.add(Component.empty())
            lore.add(Component.text("Suggested: $sugStr | Your Ask: $askStr", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false))
            lore.add(Component.text("Acceptance Chance: $chance%", chanceCol, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            lore.add(Component.text(nightLine, if (holder.nightBonusActive) BLUE else NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
            m.lore(lore)
        }
        inv.setItem(4, prodPreview)

        inv.setItem(10, priceButton("- ${sym}${stepLarge.toInt()}", RED, "Lower asking price to boost acceptance odds."))
        inv.setItem(11, priceButton("- ${sym}${stepSmall.toInt()}", TextColor.color(0xF87171), "Slightly lower asking price."))

        val cashCenter = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        cashCenter.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Asking: $askStr / unit",
                subtitleText = "Deal Chance: $chance%",
                subtitleColor = chanceCol,
                description = "Use the - / + buttons to haggle your price. Higher prices reduce acceptance odds and risk police alerts.",
                footer = "Customer Trust: ${holder.npcTrust} | In Bag: ${available}x"
            )
        }
        inv.setItem(13, cashCenter)

        inv.setItem(15, priceButton("+ ${sym}${stepSmall.toInt()}", ACCENT, "Push for a slightly higher profit."))
        inv.setItem(16, priceButton("+ ${sym}${stepLarge.toInt()}", GREEN, "Push for a bigger profit (riskier!)."))

        val offer1 = ItemStack(Material.LIME_CONCRETE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Offer 1x ($askStr)",
                    subtitleText = "Chance: $chance%",
                    subtitleColor = chanceCol,
                    description = "Pitch 1x ${holder.productDisplayTitle} to ${holder.npcName} right now."
                )
            }
        }
        inv.setItem(20, offer1)

        if (bulkQty > 1) {
            val bulkTotal = MoneyHook.formatCurrency(holder.askingUnitPrice * bulkQty, sym, false)
            val offerBulk = ItemStack(Material.EMERALD_BLOCK, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "Offer ${bulkQty}x ($bulkTotal)",
                        subtitleText = "Chance: $chance%",
                        subtitleColor = chanceCol,
                        description = "Pitch ${bulkQty}x packaged units in a single bulk street deal."
                    )
                }
            }
            inv.setItem(22, offerBulk)
        }

        val cancel = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m ->
                m.displayName(Component.text("Walk Away", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            }
        }
        inv.setItem(24, cancel)

        player.openInventory(inv)
    }

    private fun priceButton(label: String, color: TextColor, desc: String): ItemStack {
        val mat = if (label.startsWith("+")) Material.GREEN_STAINED_GLASS_PANE else Material.RED_STAINED_GLASS_PANE
        return ItemStack(mat, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(m, label, "Haggle Price", color, desc)
                m.addItemFlags(ItemFlag.HIDE_ATTRIBUTES)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDealMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? StreetDealHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val (stepSmall, stepLarge) = priceStepsFor(holder.productKind)
        val minPrice = (holder.suggestedUnitPrice * 0.5).coerceAtLeast(5.0)
        val maxPrice = (holder.suggestedUnitPrice * 2.2).coerceAtLeast(minPrice + 20.0)

        when (event.slot) {
            10 -> {
                holder.askingUnitPrice = (holder.askingUnitPrice - stepLarge).coerceIn(minPrice, maxPrice)
                playSound(player, "minecraft:ui.button.click", 0.9f)
                openDealMenu(player, holder)
            }
            11 -> {
                holder.askingUnitPrice = (holder.askingUnitPrice - stepSmall).coerceIn(minPrice, maxPrice)
                playSound(player, "minecraft:ui.button.click", 1.0f)
                openDealMenu(player, holder)
            }
            15 -> {
                holder.askingUnitPrice = (holder.askingUnitPrice + stepSmall).coerceIn(minPrice, maxPrice)
                playSound(player, "minecraft:ui.button.click", 1.15f)
                openDealMenu(player, holder)
            }
            16 -> {
                holder.askingUnitPrice = (holder.askingUnitPrice + stepLarge).coerceIn(minPrice, maxPrice)
                playSound(player, "minecraft:ui.button.click", 1.25f)
                openDealMenu(player, holder)
            }
            20 -> {
                player.closeInventory()
                executeOffer(player, holder, 1)
            }
            22 -> {
                val maxBulk = when (holder.productKind) {
                    CustomItemKind.BRICK -> 1
                    CustomItemKind.JAR -> 2
                    else -> 5
                }
                val available = countMatchingInInventory(player, holder)
                val bulkQty = available.coerceIn(1, maxBulk)
                if (bulkQty > 1) {
                    player.closeInventory()
                    executeOffer(player, holder, bulkQty)
                }
            }
            24 -> player.closeInventory()
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDealMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is StreetDealHolder) {
            event.isCancelled = true
        }
    }

    private fun executeOffer(player: Player, holder: StreetDealHolder, qty: Int) {
        val npc: LivingEntity? = holder.npcUuid?.let { Bukkit.getEntity(it) as? LivingEntity }
        val anchorLoc: Location = if (holder.npcUuid != null) {
            if (npc == null || npc.isDead || npc.world != player.world || npc.location.distanceSquared(player.location) > 10.0 * 10.0) {
                player.sendMessage(Component.text("[Deal] Customer walked away before you finished the offer.", RED))
                return
            }
            npc.eyeLocation.add(0.0, 0.25, 0.0)
        } else {
            if (holder.dealLocation.world != player.world || holder.dealLocation.distanceSquared(player.location) > 10.0 * 10.0) {
                player.sendMessage(Component.text("[Deal] You walked too far away from ${holder.npcName}!", RED))
                return
            }
            holder.dealLocation.clone().add(0.0, 1.85, 0.0)
        }

        val cdKey = "${holder.dayKey}:${player.uniqueId}:${holder.cooldownKeyId}"
        if (cdKey in dailyDealCooldown) {
            player.sendMessage(Component.text("[Deal] You already offered to ${holder.npcName} today.", NamedTextColor.GRAY))
            return
        }

        if (countMatchingInInventory(player, holder) < qty) {
            player.sendMessage(Component.text("[Deal] You no longer have ${qty}x packaged product in your inventory.", RED))
            return
        }

        val chance = computeAcceptanceChance(holder)
        val accepted = (rng.nextInt(100) < chance)
        dailyDealCooldown.add(cdKey)

        if (accepted) {
            if (!consumeMatchingFromInventory(player, holder, qty)) return
            val totalPayout = kotlin.math.round(holder.askingUnitPrice * qty)
            val sym = DialogConfig.moneyHud.currencySymbol
            val payStr = MoneyHook.formatCurrency(totalPayout, sym, false)

            if (MoneyHook.isVaultConnected()) {
                MoneyEffectManager.depositCashWithEffect(player, totalPayout)
                DialogManager.refreshPlayerNow(player)
            } else {
                MoneyEffectManager.triggerEffect(player, MoneySlot.CASH, totalPayout)
                DialogManager.refreshPlayerNow(player)
            }

            com.northcity.dialog.phone.NpcNetworkManager.recordCompletedDeal(player.uniqueId)
            holder.npcProfileId?.let { pid ->
                NpcLifeManager.addTrust(player.uniqueId, pid, 8)
                com.northcity.dialog.phone.NpcNetworkManager.checkAndTriggerInPersonReferral(
                    player = player,
                    speakerNpcId = pid,
                    speakerName = holder.npcName,
                    npcLocation = holder.dealLocation
                )
            }

            playSound(player, "minecraft:entity.experience_orb.pickup", 1.4f)
            anchorLoc.world?.spawnParticle(Particle.HAPPY_VILLAGER, anchorLoc, 10, 0.25, 0.2, 0.25)

            val nightNote = if (holder.nightBonusActive) " (Night Bonus!)" else ""
            player.sendMessage(
                Component.text("[${holder.npcName}] ", GREEN, TextDecoration.BOLD)
                    .append(Component.text("Pleasure doing business! Sold ${qty}x ${holder.productDisplayTitle} for ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    .append(Component.text("$payStr$nightNote", GREEN, TextDecoration.BOLD))
            )

            val xpPerUnit = when (holder.productKind) {
                CustomItemKind.BRICK -> 65
                CustomItemKind.JAR -> 40
                else -> 25
            }
            RankManager.addXp(player, xpPerUnit * qty, "Street Deal")
            checkPoliceWitness(player)
        } else {
            holder.npcProfileId?.let { pid ->
                NpcLifeManager.addTrust(player.uniqueId, pid, -6)
            }
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            player.sendMessage(
                Component.text("[${holder.npcName}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Way too expensive! Forget it, get lost!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )

            if (chance < 45 && rng.nextDouble() < DialogConfig.sales.greedyRejectPoliceChance) {
                player.sendMessage(
                    Component.text("[Police Alert] ", ACCENT, TextDecoration.BOLD)
                        .append(Component.text("${holder.npcName} tipped off the police about your street offer!", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                )
                PoliceWantedManager.triggerInvestigating(player)
            }
        }
    }

    private fun checkPoliceWitness(player: Player) {
        val range = DialogConfig.sales.policeWitnessRange
        if (range <= 0.0 || !DialogConfig.police.enabled) return
        val rangeSq = range * range

        for (cop in FancyNpcsHook.allManagedNpcs()) {
            if (!cop.isCopRole() || cop.location.world != player.world) continue
            if (cop.location.distanceSquared(player.location) <= rangeSq && FancyNpcsHook.hasLineOfSight(cop.location, player)) {
                NpcVoiceManager.speak(player, NpcVoiceType.COP, cop.displayName, cop.location)
                player.sendMessage(
                    Component.text("[${cop.displayName}] ", BLUE, TextDecoration.BOLD)
                        .append(Component.text("Freeze! I just watched you make a street deal — you're under arrest!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                )
                PoliceWantedManager.setPhase(player, WantedPhase.UNDER_ARREST, announce = true)
                return
            }
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.7f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}
