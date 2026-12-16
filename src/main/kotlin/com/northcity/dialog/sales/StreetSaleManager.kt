package com.northcity.dialog.sales

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.NpcVoiceManager
import com.northcity.dialog.npc.NpcVoiceType
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.MoneyEffectManager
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
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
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
    val npcUuid: UUID,
    val npcProfileId: String?,
    val npcName: String,
    val isJar: Boolean,
    val strain: StrainType,
    val rarity: ProductRarity,
    val mixed: Boolean,
    val suggestedUnitPrice: Double,
    var askingUnitPrice: Double,
    val nightBonusActive: Boolean,
    val npcTrust: Int,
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

    // Key: "day:playerUuid:npcUuid" -> already dealt today
    private val dailyDealCooldown = ConcurrentHashMap.newKeySet<String>()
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

    private fun isEligibleCustomer(entity: LivingEntity): Boolean {
        if (entity is Player || entity.isDead) return false
        if (ShopManager.isShopNpc(entity)) return false
        if (DealerManager.isDealerNpc(entity)) return false
        if (StealManager.isNpcBusy(entity.uniqueId)) return false
        if (NpcLifeManager.getProfileId(entity) != null) return true
        if (entity.persistentDataContainer.has(StealManager.stealableKey, org.bukkit.persistence.PersistentDataType.BYTE)) return true
        if (entity.hasMetadata("NPC")) return true
        return entity is Villager
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onRightClickCustomerWithProduct(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (!DialogConfig.sales.enabled) return
        val player = event.player
        // Shift+Right-Click is reserved for pickpocketing!
        if (player.isSneaking || StealManager.isStealing(player.uniqueId) || DialogManager.get(player.uniqueId) != null) return

        val mainHand = player.inventory.itemInMainHand
        val holdingPackaged = FarmingItems.isPackagedProduct(mainHand)
        val holdingSample = CustomerOrderManager.isSampleItem(mainHand)
        if (!holdingPackaged && !holdingSample) return

        val npc = event.rightClicked as? LivingEntity ?: return
        if (ShopManager.isShopNpc(npc) || DealerManager.isDealerNpc(npc)) return

        // Schedule 1 Realism: Trying to sell packaged contraband directly to a Police Officer triggers UNDER ARREST!
        if (PoliceWantedManager.isCop(npc)) {
            event.isCancelled = true
            val copName = npc.customName()?.let { PlainTextComponentSerializer.plainText().serialize(it) } ?: "Officer"
            NpcVoiceManager.speak(player, NpcVoiceType.COP, copName, npc.location)
            player.sendMessage(
                Component.text("[$copName] ", BLUE, TextDecoration.BOLD)
                    .append(Component.text("Did you just try to sell contraband to a police officer?! You're under arrest!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.8f)
            PoliceWantedManager.setPhase(player, WantedPhase.UNDER_ARREST, announce = true)
            return
        }

        if (!isEligibleCustomer(npc)) return
        val linkedCustId = CustomerOrderManager.getCustomerIdOf(npc)
        if (linkedCustId != null && !CustomerOrderManager.isCustomerUnlocked(player.uniqueId, linkedCustId)) {
            val custProf = CustomerOrderManager.getCustomer(linkedCustId)
            if (custProf != null) {
                event.isCancelled = true
                CustomerOrderManager.openFreeSampleGui(player, custProf, npc, mainHand)
                return
            }
        }
        if (!holdingPackaged) return
        event.isCancelled = true
        val voiceJob = NpcLifeManager.getJobId(npc)
        NpcVoiceManager.speakForJob(player, voiceJob, npc.customName()?.let { PlainTextComponentSerializer.plainText().serialize(it) } ?: npc.uniqueId.toString(), npc.location)

        val day = player.world.fullTime / 24_000L
        if (dailyDealCooldown.size > 3000) clearStaleDays(day)
        val cdKey = "$day:${player.uniqueId}:${npc.uniqueId}"
        val npcName = npc.customName()?.let { PlainTextComponentSerializer.plainText().serialize(it) } ?: "Citizen"

        if (cdKey in dailyDealCooldown) {
            player.sendMessage(
                Component.text("[$npcName] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("I'm good for today, catch me tomorrow.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 1.05f)
            return
        }

        val kind = FarmingItems.getKind(mainHand) ?: return
        val strain = FarmingItems.getStrain(mainHand) ?: return
        val rarity = FarmingItems.getRarity(mainHand)
        val mixed = FarmingItems.isMixed(mainHand)
        val isJar = (kind == CustomItemKind.JAR)

        val profileId = NpcLifeManager.getProfileId(npc)
        val trust = if (profileId != null) NpcLifeManager.getTrust(player.uniqueId, profileId) else 0
        val nightActive = isNightTime(player.world.time)
        val nightMult = if (nightActive) DialogConfig.sales.nightBonusMultiplier else 1.0
        val trustMult = 1.0 + (trust.coerceIn(-20, 100) * 0.002)

        val baseVal = FarmingItems.calculatePackagedUnitValue(isJar, strain, rarity, mixed)
        val suggested = kotlin.math.round(baseVal * nightMult * trustMult).coerceAtLeast(10.0)

        val holder = StreetDealHolder(
            playerUuid = player.uniqueId,
            npcUuid = npc.uniqueId,
            npcProfileId = profileId,
            npcName = npcName,
            isJar = isJar,
            strain = strain,
            rarity = rarity,
            mixed = mixed,
            suggestedUnitPrice = suggested,
            askingUnitPrice = suggested,
            nightBonusActive = nightActive,
            npcTrust = trust,
            dayKey = day
        )
        openDealMenu(player, holder)
    }

    private fun computeAcceptanceChance(holder: StreetDealHolder): Int {
        val ratio = holder.askingUnitPrice / holder.suggestedUnitPrice.coerceAtLeast(1.0)
        // Base 85% at suggested price; smoothly scales up to 99% when discounted, drops steeply above 1.25x
        var chance = when {
            ratio <= 0.85 -> 99.0
            ratio <= 1.0 -> 86.0 + (1.0 - ratio) * 85.0
            ratio <= 1.25 -> 86.0 - (ratio - 1.0) * 140.0
            ratio <= 1.50 -> 51.0 - (ratio - 1.25) * 160.0
            else -> 11.0 - (ratio - 1.50) * 35.0
        }
        // Addictiveness & Trust bonuses
        chance += (holder.strain.addictivenessPct * 0.25)
        chance += (holder.npcTrust.coerceIn(-40, 100) * 0.12)
        return chance.roundToInt().coerceIn(5, 99)
    }

    private fun countMatchingInInventory(player: Player, holder: StreetDealHolder): Int {
        val reqKind = if (holder.isJar) CustomItemKind.JAR else CustomItemKind.BAGGIE
        var total = 0
        for (item in player.inventory.contents) {
            if (item == null || item.type == Material.AIR) continue
            if (FarmingItems.getKind(item) != reqKind) continue
            if (FarmingItems.getStrain(item) != holder.strain) continue
            if (FarmingItems.getRarity(item) != holder.rarity) continue
            if (FarmingItems.isMixed(item) != holder.mixed) continue
            total += item.amount
        }
        return total
    }

    private fun consumeMatchingFromInventory(player: Player, holder: StreetDealHolder, needed: Int): Boolean {
        if (countMatchingInInventory(player, holder) < needed) return false
        val reqKind = if (holder.isJar) CustomItemKind.JAR else CustomItemKind.BAGGIE
        var rem = needed
        val contents = player.inventory.contents
        for (slot in contents.indices) {
            val item = contents[slot] ?: continue
            if (FarmingItems.getKind(item) != reqKind) continue
            if (FarmingItems.getStrain(item) != holder.strain) continue
            if (FarmingItems.getRarity(item) != holder.rarity) continue
            if (FarmingItems.isMixed(item) != holder.mixed) continue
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
        val bulkQty = available.coerceIn(1, if (holder.isJar) 2 else 5)
        val stepSmall = if (holder.isJar) 15.0 else 5.0
        val stepLarge = if (holder.isJar) 40.0 else 15.0

        // Center Slot 4: Product Preview & Live Deal Odds
        val prodPreview = if (holder.isJar) {
            FarmingItems.createJar(holder.strain, holder.rarity, 1, holder.mixed)
        } else {
            FarmingItems.createBaggie(holder.strain, holder.rarity, 1, holder.mixed)
        }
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

        // Price Haggling Buttons (Row 2)
        inv.setItem(10, priceButton("- ${sym}${stepLarge.toInt()}", RED, "Lower asking price to boost acceptance odds."))
        inv.setItem(11, priceButton("- ${sym}${stepSmall.toInt()}", TextColor.color(0xF87171), "Slightly lower asking price."))

        // Slot 13: Cash Preview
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

        // Action Buttons (Row 3)
        val offer1 = ItemStack(Material.LIME_CONCRETE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Offer 1x ($askStr)",
                    subtitleText = "Chance: $chance%",
                    subtitleColor = chanceCol,
                    description = "Pitch 1 packaged unit to ${holder.npcName} right now."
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

        val stepSmall = if (holder.isJar) 15.0 else 5.0
        val stepLarge = if (holder.isJar) 40.0 else 15.0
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
                val available = countMatchingInInventory(player, holder)
                val bulkQty = available.coerceIn(1, if (holder.isJar) 2 else 5)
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
        val npc = Bukkit.getEntity(holder.npcUuid) as? LivingEntity
        if (npc == null || npc.isDead || npc.world != player.world || npc.location.distanceSquared(player.location) > 10.0 * 10.0) {
            player.sendMessage(Component.text("[Deal] Customer walked away before you finished the offer.", RED))
            return
        }

        val cdKey = "${holder.dayKey}:${player.uniqueId}:${holder.npcUuid}"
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
                MoneyEffectManager.triggerEffect(player, com.northcity.dialog.session.MoneySlot.CASH, totalPayout)
                DialogManager.refreshPlayerNow(player)
            }

            holder.npcProfileId?.let { pid ->
                NpcLifeManager.addTrust(player.uniqueId, pid, 8)
            }

            playSound(player, "minecraft:entity.experience_orb.pickup", 1.4f)
            npc.world.spawnParticle(Particle.HAPPY_VILLAGER, npc.eyeLocation.add(0.0, 0.25, 0.0), 10, 0.25, 0.2, 0.25)

            val nightNote = if (holder.nightBonusActive) " (Night Bonus!)" else ""
            val unitLabel = if (holder.isJar) "Jar" else "Baggie"
            player.sendMessage(
                Component.text("[${holder.npcName}] ", GREEN, TextDecoration.BOLD)
                    .append(Component.text("Pleasure doing business! Sold ${qty}x ${holder.strain.displayName} $unitLabel for ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                    .append(Component.text("$payStr$nightNote", GREEN, TextDecoration.BOLD))
            )

            // Check if any Police Officer witnessed the street deal in line of sight!
            com.northcity.dialog.progression.RankManager.addXp(player, 25 * qty, "Street Deal")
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

            // Greedy rejection risk: if player pushed odds below 45%, citizen may tip off police!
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

        for (ent in player.getNearbyEntities(range, 8.0, range)) {
            val cop = ent as? LivingEntity ?: continue
            if (cop.isDead || !PoliceWantedManager.isCop(cop)) continue
            if (cop.location.distanceSquared(player.location) <= rangeSq && cop.hasLineOfSight(player)) {
                val copName = cop.customName()?.let { PlainTextComponentSerializer.plainText().serialize(it) } ?: "Officer"
                player.sendMessage(
                    Component.text("[$copName] ", BLUE, TextDecoration.BOLD)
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
