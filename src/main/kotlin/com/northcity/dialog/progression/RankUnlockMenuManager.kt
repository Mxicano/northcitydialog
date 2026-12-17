package com.northcity.dialog.progression

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.economy.LaunderingBusiness
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.gameplay.IntroManager
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class RankUnlockMenuHolder(
    val ranksShown: List<StreetRank>
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object RankUnlockMenuManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val BLUE = TextColor.color(0x58C4F6)
    private val PURPLE = TextColor.color(0xC87DFF)

    private const val STABILITY_GRACE_MS = 1500L

    private val lastBusyAtMs = ConcurrentHashMap<UUID, Long>()
    private val deferredNoticeSent = ConcurrentHashMap.newKeySet<UUID>()

    private lateinit var plugin: Plugin
    private var watcherTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        Bukkit.getPluginManager().registerEvents(this, plugin)

        watcherTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickPendingUnlockPopups()
        }, 20L, 20L)
    }

    fun shutdown() {
        watcherTask?.cancel()
        watcherTask = null
        lastBusyAtMs.clear()
        deferredNoticeSent.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    /**
     * Checks whether the player is in a 100% calm, safe state to open the Rank Unlocks Showcase GUI:
     * - Online & alive
     * - NOT in a Dialog
     * - NOT pursued / investigated / wanted by Police
     * - NOT inside ANY open menu / chest / shop / phone / ATM
     * - NOT pickpocketing, in Aerial Map, or in Intro cutscene
     */
    fun isPlayerStable(player: Player): Boolean {
        val uuid = player.uniqueId
        if (!player.isOnline || player.isDead) return false
        if (DialogManager.get(uuid) != null) return false
        if (PoliceWantedManager.getPhase(uuid) != WantedPhase.NONE) return false
        if (StealManager.isStealing(uuid)) return false
        if (AerialMapManager.isInAerialMap(uuid)) return false
        if (IntroManager.isInIntro(uuid)) return false

        val topType = player.openInventory.topInventory.type
        if (topType != InventoryType.CRAFTING && topType != InventoryType.PLAYER) return false
        return true
    }

    fun onNewRanksQueued(player: Player) {
        val uuid = player.uniqueId
        deferredNoticeSent.remove(uuid)
        if (!isPlayerStable(player)) {
            lastBusyAtMs[uuid] = System.currentTimeMillis()
            deferredNoticeSent.add(uuid)
            player.sendMessage(
                Component.text("[Rank Unlocks] ", ACCENT, TextDecoration.BOLD)
                    .append(Component.text("New unlocks queued — your showcase menu will open automatically once you're clear!", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
            )
            return
        }
        // Small 15-tick delay so any triggering click/event finishes cleanly before opening the Showcase GUI
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (!player.isOnline) return@Runnable
            if (isPlayerStable(player)) {
                flushAndOpenPending(player)
            } else {
                lastBusyAtMs[uuid] = System.currentTimeMillis()
            }
        }, 15L)
    }

    private fun tickPendingUnlockPopups() {
        val now = System.currentTimeMillis()
        for (player in Bukkit.getOnlinePlayers()) {
            val uuid = player.uniqueId
            if (!RankManager.hasPendingUnlockPopups(uuid)) continue

            if (!isPlayerStable(player)) {
                lastBusyAtMs[uuid] = now
                if (deferredNoticeSent.add(uuid)) {
                    player.sendMessage(
                        Component.text("[Rank Unlocks] ", ACCENT, TextDecoration.BOLD)
                            .append(Component.text("New rank rewards waiting! They will appear once you finish your current activity.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                }
                continue
            }

            val lastBusy = lastBusyAtMs[uuid] ?: 0L
            if (now - lastBusy < STABILITY_GRACE_MS) continue

            flushAndOpenPending(player)
        }
    }

    private fun flushAndOpenPending(player: Player) {
        val ranks = RankManager.popPendingUnlockRanks(player.uniqueId)
        if (ranks.isEmpty()) return
        deferredNoticeSent.remove(player.uniqueId)
        openUnlocksGui(player, ranks, isLiveRankUp = true)
    }

    /**
     * Opens the Rank Unlocks Showcase GUI for a specific rank or list of newly reached ranks.
     */
    @Suppress("DEPRECATION")
    fun openUnlocksGui(player: Player, ranks: List<StreetRank>, isLiveRankUp: Boolean = false) {
        if (ranks.isEmpty()) return
        val topRank = ranks.last()
        val holder = RankUnlockMenuHolder(ranks)
        val titleText = if (isLiveRankUp) {
            "★ Unlocked: ${topRank.displayName}!"
        } else {
            "★ Rank Unlocks: ${topRank.displayName}"
        }
        val inv = Bukkit.createInventory(holder, 45, Component.text(titleText, topRank.color))
        holder.inv = inv

        // Subtle dark border framing slots (top & bottom rows)
        val framePane = ItemStack(Material.BLACK_STAINED_GLASS_PANE, 1).apply {
            editMeta { it.displayName(Component.text(" ")) }
        }
        for (s in listOf(0, 1, 2, 3, 5, 6, 7, 8, 36, 37, 38, 39, 41, 42, 43, 44)) {
            inv.setItem(s, framePane)
        }

        // Slot 4: Rank Trophy Crest (uses custom app_rank CMD 3208!)
        val xp = RankManager.getXp(player.uniqueId)
        val pct = RankManager.getProgressPercent(player.uniqueId)
        val nextRank = topRank.next()
        val nextNote = if (nextRank != null) "Next: ${nextRank.displayName} (${RankManager.getXpToNext(player.uniqueId)} XP left)" else "MAX RANK REACHED!"
        val trophy = ItemStack(Material.PAPER, 1).apply {
            editMeta { m ->
                FarmingItems.applyPaperModel(m, 3208)
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = topRank.displayName,
                    subtitleText = if (isLiveRankUp) "★ NEW RANK ACHIEVED!" else "$xp XP ($pct%)",
                    subtitleColor = topRank.color,
                    description = topRank.unlocksSummary,
                    footer = nextNote
                )
            }
        }
        inv.setItem(4, trophy)

        // Gather ALL newly unlocked items, dealers, laundering businesses & suppliers for these ranks!
        val cards = mutableListOf<ItemStack>()
        for (r in ranks) {
            // 1. Unlocked Dealers
            dealerUnlockFor(r)?.let { (dName, dDesc) ->
                val head = ItemStack(Material.PLAYER_HEAD, 1).apply {
                    editMeta { m ->
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "Dealer: $dName",
                            subtitleText = "★ NEW DEALER UNLOCKED (${r.displayName})",
                            subtitleColor = PURPLE,
                            description = dDesc,
                            footer = "Meet face-to-face to hire!"
                        )
                    }
                }
                cards.add(head)
            }

            // 2. Unlocked Laundering Businesses
            for (biz in LaunderingBusiness.entries) {
                if (biz.minRank == r) {
                    val bCard = ItemStack(biz.iconMaterial, 1).apply {
                        editMeta { m ->
                            FarmingItems.applySchedule1Tooltip(
                                meta = m,
                                title = "Business: ${biz.displayName}",
                                subtitleText = "★ LAUNDERING UNLOCKED (${r.displayName})",
                                subtitleColor = biz.accentColor,
                                description = "Purchase via Bank App ($${biz.purchasePrice.toInt()} Bank) to wash up to $${biz.launderCap.toInt()} Cash per cycle!",
                                footer = "Open Phone -> Bank App"
                            )
                        }
                    }
                    cards.add(bCard)
                }
            }

            // 3. Unlocked Underground Suppliers
            supplierUnlockFor(r)?.let { (sName, sDesc) ->
                val sCard = ItemStack(Material.ENDER_PEARL, 1).apply {
                    editMeta { m ->
                        FarmingItems.applySchedule1Tooltip(
                            meta = m,
                            title = "Supplier: $sName",
                            subtitleText = "★ NEW SUPPLIER ACCESS (${r.displayName})",
                            subtitleColor = BLUE,
                            description = sDesc,
                            footer = "Order via Phone -> Suppliers App"
                        )
                    }
                }
                cards.add(sCard)
            }

            // 4. All Schedule 1 Items & Tools unlocked at this exact rank (with their REAL custom icons!)
            for (cid in RankManager.itemsUnlockedAt(r)) {
                val item = Schedule1Catalog.createItem(cid, 1) ?: continue
                item.editMeta { m ->
                    val lore = m.lore()?.toMutableList() ?: mutableListOf()
                    lore.add(Component.empty())
                    lore.add(Component.text("✔ UNLOCKED AT ${r.displayName.uppercase()}", GREEN, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    m.lore(lore)
                }
                cards.add(item)
            }
        }

        // If a prestige rank has no specific items (e.g. Baron/Kingpin), display a prestige milestone emblem!
        if (cards.isEmpty()) {
            val milestone = ItemStack(Material.NETHER_STAR, 1).apply {
                editMeta { m ->
                    FarmingItems.applySchedule1Tooltip(
                        meta = m,
                        title = "${topRank.displayName} Prestige",
                        subtitleText = "★ STREET REPUTATION MILESTONE",
                        subtitleColor = topRank.color,
                        description = topRank.unlocksSummary
                    )
                }
            }
            cards.add(milestone)
        }

        // Clean inner 7x3 showcase grid (slots 10..16, 19..25, 28..34)
        val gridSlots = (10..16).toList() + (19..25).toList() + (28..34).toList()
        for ((idx, card) in cards.take(gridSlots.size).withIndex()) {
            inv.setItem(gridSlots[idx], card)
        }

        // Slot 40: Acknowledge & Close Button
        val closeBtn = ItemStack(Material.LIME_CONCRETE, 1).apply {
            editMeta { m ->
                FarmingItems.applySchedule1Tooltip(
                    meta = m,
                    title = "Awesome! Continue",
                    subtitleText = "Click to Close",
                    subtitleColor = GREEN,
                    description = "All unlocked items are now available in North City Shops & Suppliers!"
                )
            }
        }
        inv.setItem(40, closeBtn)

        player.openInventory(inv)
        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.player.levelup"), Sound.Source.MASTER, 0.7f, 1.35f)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    private fun dealerUnlockFor(rank: StreetRank): Pair<String, String>? = when (rank) {
        StreetRank.STREET_RAT_2 -> "Benji Coleman" to "Motel District Dealer ($500 fee, 5 slots, 10 unlocked customers)."
        StreetRank.HOODLUM_1 -> "Molly Presley" to "Westville Street Dealer ($1,000 fee, faster sales, 5 slots)."
        StreetRank.HUSTLER_1 -> "Brad Crosby" to "Downtown Volume Dealer ($2,000 fee, high-speed sales, 5 slots)."
        StreetRank.BAGMAN_1 -> "Jane Lucero" to "Docks High-Speed Dealer ($3,000 fee, fastest sales, 5 slots)."
        else -> null
    }

    private fun supplierUnlockFor(rank: StreetRank): Pair<String, String>? = when (rank) {
        StreetRank.HOODLUM_1 -> "Shirley Watts" to "Chemical Precursor Supplier — Low-Quality Pseudo dead drops unlocked!"
        StreetRank.ENFORCER_1 -> "Salvador Moreno" to "Exotic Botanical Supplier — Coca Seeds & Cauldron workflow unlocked!"
        else -> null
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onUnlockMenuClick(event: InventoryClickEvent) {
        if (event.view.topInventory.holder !is RankUnlockMenuHolder) return
        event.isCancelled = true
        val player = event.whoClicked as? Player ?: return
        if (event.clickedInventory == event.view.topInventory && event.slot == 40) {
            player.closeInventory()
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onUnlockMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is RankUnlockMenuHolder) event.isCancelled = true
    }

    @EventHandler
    fun onAnyInventoryClose(event: InventoryCloseEvent) {
        // Record close time so navigating between Phone screens doesn't trigger a premature popup
        lastBusyAtMs[event.player.uniqueId] = System.currentTimeMillis()
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uid = event.player.uniqueId
        lastBusyAtMs.remove(uid)
        deferredNoticeSent.remove(uid)
    }
}
