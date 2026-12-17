package com.northcity.dialog.admin

import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.compat.WorldGuardHook
import com.northcity.dialog.economy.BankManager
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.npc.NpcLifeManager
import com.northcity.dialog.npc.WaypointGraph
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.MapAppManager
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.phone.SupplierPaymentStashManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.property.PropertyManager
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.shop.ShopManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class AdminScreen {
    DASHBOARD,
    REGIONS,
    NODES,
    MEETUPS,
    STASHES,
    SHOPS,
    DEALERS,
    CUSTOMERS,
    LIFE_NPCS,
    INFRA,
    DIAGNOSTICS,
    SETTINGS
}

class AdminSetupHolder(
    val screen: AdminScreen,
    val page: Int = 0,
    val slotActionMap: MutableMap<Int, String> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object AdminSetupMenuManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val BLUE = TextColor.color(0x58C4F6)
    private val PURPLE = TextColor.color(0xC87DFF)
    private val RED = TextColor.color(0xFF5E5E)

    private val debugParticleViewers = ConcurrentHashMap.newKeySet<UUID>()
    private val clickDebounceMs = ConcurrentHashMap<UUID, Long>()
    private var debugTask: BukkitTask? = null
    private lateinit var plugin: Plugin

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        Bukkit.getPluginManager().registerEvents(this, plugin)

        debugTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            if (debugParticleViewers.isEmpty()) return@Runnable
            for (uid in debugParticleViewers.toList()) {
                val p = Bukkit.getPlayer(uid)
                if (p == null || !p.isOnline) {
                    debugParticleViewers.remove(uid)
                    continue
                }
                WaypointGraph.renderDebugParticles(p)
            }
        }, 10L, 10L)
    }

    fun shutdown() {
        debugTask?.cancel()
        debugTask = null
        debugParticleViewers.clear()
        clickDebounceMs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun toggleNodeDebugParticles(player: Player): Boolean {
        val uid = player.uniqueId
        val enabled = if (debugParticleViewers.remove(uid)) {
            false
        } else {
            debugParticleViewers.add(uid)
            true
        }
        player.sendMessage(
            Component.text("[Waypoints Debug] ", ACCENT, TextDecoration.BOLD)
                .append(
                    Component.text(
                        if (enabled) "ON — Showing green nodes, red isolated nodes & blue street links!" else "OFF — Hidden waypoint particles.",
                        if (enabled) GREEN else NamedTextColor.GRAY
                    ).decoration(TextDecoration.BOLD, false)
                )
        )
        return enabled
    }

    fun openDashboard(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.DASHBOARD)
        val inv = Bukkit.createInventory(holder, 54, Component.text("North City — Admin Setup Center", ACCENT))
        holder.inv = inv
        fillBorder(inv)

        val world = player.world
        val wgRegions = WorldGuardHook.listRegionsInWorld(world)
        val curRegion = WorldGuardHook.primaryRegionName(player.location)
        val graphRep = WaypointGraph.checkConnectivity(world.name)
        val meetupCount = SupplierManager.meetupSpotCount()
        val stashCount = SupplierManager.stashCount()
        val payStashCount = SupplierPaymentStashManager.allPayStashes().size
        val missingPaySups = SupplierManager.supplierIds().filter { !SupplierPaymentStashManager.hasPayStashFor(it) }
        val shopNpcs = ShopManager.npcCount()
        val dealerNpcs = DealerManager.npcCount()
        val custList = CustomerOrderManager.allCustomers()
        val lifeNpcs = NpcLifeManager.count()
        val propCount = PropertyManager.propertyCount()
        val atmCount = BankManager.allAtms().size
        val issues = computeHealthIssues(world)

        inv.setItem(
            4,
            card(
                Material.NETHER_STAR,
                "Setup Progress & Status",
                if (issues.isEmpty()) "✔ ALL SYSTEMS READY!" else "⚠ ${issues.size} Setup Item(s) Need Attention",
                if (issues.isEmpty()) GREEN else ACCENT,
                "Standing in WorldGuard Region: '$curRegion' (X:${player.location.blockX}, Y:${player.location.blockY}, Z:${player.location.blockZ}). Follow Steps 1 -> 10 in order!",
                "Click to open full Diagnostics Report"
            )
        )
        holder.slotActionMap[4] = "open:DIAGNOSTICS"

        inv.setItem(
            11,
            stepCard(
                Material.GRASS_BLOCK, 1, "WorldGuard Regions",
                if (WorldGuardHook.isAvailable() && wgRegions.isNotEmpty()) "${wgRegions.size} Region(s) Found" else "⚠ Define Regions First",
                WorldGuardHook.isAvailable() && wgRegions.isNotEmpty(),
                "Define city districts (/rg define hospital, motel_strip, downtown...) so NPCs live & pick random meetup spots inside their region!"
            )
        )
        holder.slotActionMap[11] = "open:REGIONS"

        val graphHealthy = graphRep.totalNodes >= 4 && graphRep.componentCount <= 1 && graphRep.isolatedNodeIds.isEmpty()
        inv.setItem(
            12,
            stepCard(
                Material.COMPASS, 2, "Street Waypoints (Walking)",
                "${graphRep.totalNodes} Nodes | ${graphRep.totalLinks} Links (${graphRep.componentCount} group)",
                graphHealthy,
                "Place street corner nodes & auto-link them so Customers, Hospital staff & Patrol Cops walk smoothly along roads!"
            )
        )
        holder.slotActionMap[12] = "open:NODES"

        inv.setItem(
            13,
            stepCard(
                Material.ENDER_PEARL, 3, "Meetup Spots (Per Region)",
                "$meetupCount Meetup Spot(s) Placed",
                meetupCount >= 3,
                "Place random deal meetup spots inside each WorldGuard district for scheduled walking meetups & >90% trust supplier meetings."
            )
        )
        holder.slotActionMap[13] = "open:MEETUPS"

        val stashesOk = stashCount >= 2 && missingPaySups.isEmpty()
        inv.setItem(
            14,
            stepCard(
                Material.IRON_TRAPDOOR, 4, "Wall Stashes & Pay Stashes",
                "$stashCount Dead-Drops | $payStashCount Pay Stashes",
                stashesOk,
                "Mount 3D unbreakable Wall Stashes for dead drops AND 1 dedicated Payment Stash for each supplier (Albert, Shirley, Salvador)."
            )
        )
        holder.slotActionMap[14] = "open:STASHES"

        inv.setItem(
            15,
            stepCard(
                Material.GOLD_INGOT, 5, "Shops (FancyNpcs)",
                "$shopNpcs Spawned Shopkeeper(s)",
                shopNpcs >= 2,
                "Spawn Dan's Hardware, Gas-Mart, Shred Shack, Stan's Shop & Oscar's Store as human FancyNpcs."
            )
        )
        holder.slotActionMap[15] = "open:SHOPS"

        inv.setItem(
            20,
            stepCard(
                Material.EMERALD, 6, "Dealers (FancyNpcs)",
                "$dealerNpcs Spawned Dealer(s)",
                dealerNpcs >= 1,
                "Place Benji Coleman, Molly Presley, Brad Crosby & Jane Lucero in their districts (5-slot stock, 10-customer cap)."
            )
        )
        holder.slotActionMap[20] = "open:DEALERS"

        inv.setItem(
            21,
            stepCard(
                Material.PLAYER_HEAD, 7, "Customers & Regions",
                "${custList.size} Customers Configured",
                custList.isNotEmpty(),
                "Spawn human FancyNpc customers, assign each customer to the WorldGuard region you stand in, and run live walking tests!"
            )
        )
        holder.slotActionMap[21] = "open:CUSTOMERS"

        inv.setItem(
            22,
            stepCard(
                Material.BELL, 8, "Life NPCs, Cops & Homeless",
                "$lifeNpcs Scheduled NPC Profile(s)",
                lifeNpcs >= 1,
                "Assign WorldGuard regions to Dr. Nadia (Hospital), Sewer Tech & Patrol Cops, or spawn Cops / Homeless NPCs at your location."
            )
        )
        holder.slotActionMap[22] = "open:LIFE_NPCS"

        inv.setItem(
            23,
            stepCard(
                Material.OAK_DOOR, 9, "Properties, ATMs & POIs",
                "$propCount Properties | $atmCount ATMs",
                propCount >= 1 && atmCount >= 1,
                "Register Motel / Warehouse doors, add Bank ATMs at looked-at blocks, and place Aerial Map Landmark POIs."
            )
        )
        holder.slotActionMap[23] = "open:INFRA"

        inv.setItem(
            24,
            stepCard(
                Material.REDSTONE_TORCH, 10, "Diagnostics & Live Tests",
                if (issues.isEmpty()) "✔ 0 Issues Found!" else "⚠ ${issues.size} Issue(s) Detected",
                issues.isEmpty(),
                "Full city health check: verifies regions, street graph connectivity, supplier stashes, and runs a 1-click Walking Meetup Test!"
            )
        )
        holder.slotActionMap[24] = "open:DIAGNOSTICS"

        val debugOn = player.uniqueId in debugParticleViewers
        inv.setItem(
            30,
            card(
                if (debugOn) Material.LIME_DYE else Material.GRAY_DYE,
                if (debugOn) "Waypoint Particles: ON" else "Waypoint Particles: OFF",
                "Visual Street Debugger",
                if (debugOn) GREEN else NamedTextColor.GRAY,
                "Shows glowing nodes & blue street links in 3D right around you (visible only to you!)."
            )
        )
        holder.slotActionMap[30] = "toggle:node_debug"

        inv.setItem(
            31,
            card(
                Material.CLOCK,
                "Quick Test: Walking Meetup",
                "Test Dr. Nadia / Customer Walk Now",
                BLUE,
                "Creates & schedules an instant order so you can watch the customer walk on foot from their job/home to a random meetup spot in their region!"
            )
        )
        holder.slotActionMap[31] = "action:walk_test_default"

        inv.setItem(
            32,
            card(
                Material.RECOVERY_COMPASS,
                "Set City Main Spawn",
                "Here (X:${player.location.blockX}, Z:${player.location.blockZ})",
                ACCENT,
                "Sets the world spawn location right where you stand (used for new players & /ncdialog reset)."
            )
        )
        holder.slotActionMap[32] = "action:set_spawn"

        inv.setItem(49, closeBtn())
        holder.slotActionMap[49] = "close"

        player.openInventory(inv)
        playClick(player, 1.2f)
    }

    private fun openRegionsScreen(player: Player, page: Int = 0) {
        val holder = AdminSetupHolder(AdminScreen.REGIONS, page)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 1: WorldGuard Regions", BLUE))
        holder.inv = inv
        fillBorder(inv)

        val world = player.world
        val curReg = WorldGuardHook.primaryRegionName(player.location)
        val wgRegions = WorldGuardHook.listRegionsInWorld(world)
        val allCustomers = CustomerOrderManager.allCustomers()

        inv.setItem(
            4,
            card(
                Material.GRASS_BLOCK,
                "Current Region: $curReg",
                if (WorldGuardHook.isAvailable()) "WorldGuard Connected (${wgRegions.size} regions)" else "⚠ WorldGuard Not Installed!",
                if (WorldGuardHook.isAvailable()) GREEN else RED,
                "Create districts with WorldEdit //wand + /rg define <name>. Click any region below to teleport to its center!"
            )
        )

        val grid = innerGridSlots()
        for ((idx, regId) in wgRegions.drop(page * grid.size).take(grid.size).withIndex()) {
            val slot = grid[idx]
            val spots = SupplierManager.allMeetupSpotsInRegion(world.name, regId).size
            val residents = allCustomers.count { it.effectiveRegionId().equals(regId, ignoreCase = true) }
            val col = if (spots > 0) GREEN else ACCENT
            inv.setItem(
                slot,
                card(
                    if (spots > 0) Material.LIME_CONCRETE else Material.LIGHT_BLUE_CONCRETE,
                    "Region: $regId",
                    "$residents Customer(s) | $spots Meetup Spot(s)",
                    col,
                    if (spots == 0) "Tip: Stand inside '$regId' and add 2-3 Meetup Spots in Step 3 (or safe random WG fallback will be used)." else "Ready for random regional walking meetups!",
                    "Click to Teleport to Region Center"
                )
            )
            holder.slotActionMap[slot] = "tp_region:$regId"
        }

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openNodesScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.NODES)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 2: Street Waypoint Graph", BLUE))
        holder.inv = inv
        fillBorder(inv)

        val rep = WaypointGraph.checkConnectivity(player.world.name)
        val nearest = WaypointGraph.nearestNode(player.location, 25.0)
        val debugOn = player.uniqueId in debugParticleViewers

        inv.setItem(
            4,
            card(
                Material.COMPASS,
                "Street Graph: ${rep.totalNodes} Nodes, ${rep.totalLinks} Links",
                "Connected Groups: ${rep.componentCount} | Isolated: ${rep.isolatedNodeIds.size}",
                if (rep.totalNodes >= 4 && rep.componentCount <= 1 && rep.isolatedNodeIds.isEmpty()) GREEN else ACCENT,
                "Walk along your roads clicking 'Place Street Node' every ~15-20 blocks, then click 'Auto-Link Nearby' to connect the whole city automatically!",
                if (nearest != null) "Nearest node: '${nearest.id}'" else "No node within 25 blocks"
            )
        )

        inv.setItem(19, card(Material.EMERALD_BLOCK, "+ Place Street Node Here", "Auto-Links to Nearest Node!", GREEN, "Places a new street node at your feet and automatically links it to all existing nodes within 24 blocks."))
        holder.slotActionMap[19] = "node:place_auto"

        inv.setItem(21, card(Material.CHAIN, "Auto-Link All Nearby Nodes (24m)", "Connect Street Grid", BLUE, "Scans all waypoint nodes in this world and links every pair within 24 blocks automatically."))
        holder.slotActionMap[21] = "node:autolink_24"

        inv.setItem(23, card(if (debugOn) Material.LIME_DYE else Material.GRAY_DYE, if (debugOn) "Hide 3D Street Particles" else "Show 3D Street Particles", "Admin Visual Overlay", if (debugOn) GREEN else ACCENT, "Green = Linked Node | Red = Isolated Node | Blue Line = Street Path."))
        holder.slotActionMap[23] = "toggle:node_debug"

        inv.setItem(25, card(Material.TNT, "Remove Nearest Node (6m)", if (nearest != null) "Nearest: ${nearest.id}" else "None Nearby", RED, "Deletes the closest waypoint node within 6 blocks and cleans its links."))
        holder.slotActionMap[25] = "node:remove_near"

        inv.setItem(31, card(Material.BOOK, "Run Connectivity Audit", "Check for Broken / Isolated Roads", ACCENT, "Prints a detailed list of any isolated nodes or disconnected districts in chat so NPCs never get stranded."))
        holder.slotActionMap[31] = "node:check"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openMeetupsScreen(player: Player, page: Int = 0) {
        val holder = AdminSetupHolder(AdminScreen.MEETUPS, page)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 3: Regional Meetup Spots", GREEN))
        holder.inv = inv
        fillBorder(inv)

        val curReg = WorldGuardHook.primaryRegionName(player.location)
        val spots = SupplierManager.allMeetupSpots()

        inv.setItem(4, card(Material.ENDER_PEARL, "+ Add Meetup Spot Right Here", "Auto-Region: $curReg", GREEN, "Click to add a Meetup Spot at your exact position & facing direction, tagged automatically to WorldGuard region '$curReg'!"))
        holder.slotActionMap[4] = "meetup:add_here"

        val grid = innerGridSlots()
        for ((idx, sp) in spots.drop(page * grid.size).take(grid.size).withIndex()) {
            val slot = grid[idx]
            val regLbl = sp.regionId.ifBlank { "Global/Any" }
            inv.setItem(
                slot,
                card(
                    Material.ENDER_EYE,
                    sp.label,
                    "Region: $regLbl | ID: ${sp.id}",
                    if (sp.regionId.isNotBlank()) GREEN else ACCENT,
                    "Coords: X:${sp.x.toInt()}, Y:${sp.y.toInt()}, Z:${sp.z.toInt()}",
                    "L-Click: Teleport | R-Click: Delete"
                )
            )
            holder.slotActionMap[slot] = "meetup_item:${sp.id}"
        }

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openStashesScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.STASHES)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 4: Dead-Drop & Payment Stashes", ACCENT))
        holder.inv = inv
        fillBorder(inv)

        inv.setItem(4, card(Material.IRON_TRAPDOOR, "Stash Coverage Overview", "Dead-Drops: ${SupplierManager.stashCount()} | Pay Stashes: ${SupplierPaymentStashManager.allPayStashes().size}", ACCENT, "Grab the 3D Wall Stash placers below and place them directly on alley walls. Players cannot break them; Admins use Shift+Left-Click to remove."))

        inv.setItem(20, card(Material.BARREL, "Get 3D Wall Dead-Drop Stash", "Current Placed: ${SupplierManager.stashCount()}", GREEN, "Gives you the unbreakable 3D Wall Dead-Drop Stash item (Amber/Green LED). Place 6-12 across alleys for supplier drops!"))
        holder.slotActionMap[20] = "stash:give_drop"

        val supSlots = listOf(22, 23, 24)
        for ((i, sup) in SupplierManager.allSuppliers().take(3).withIndex()) {
            val count = SupplierPaymentStashManager.getPayStashesFor(sup.id).size
            inv.setItem(
                supSlots[i],
                card(
                    Material.GOLD_BLOCK,
                    "Get ${sup.name} Pay Stash",
                    if (count > 0) "✔ $count Placed" else "⚠ 0 Placed (REQUIRED!)",
                    if (count > 0) GREEN else RED,
                    "Gives you the 3D Wall Payment Stash dedicated to ${sup.name}. Players must pay their supplier debt here!"
                )
            )
            holder.slotActionMap[supSlots[i]] = "stash:give_pay:${sup.id}"
        }

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openShopsScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.SHOPS)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 5: Spawn Shops (FancyNpcs)", ACCENT))
        holder.inv = inv
        fillBorder(inv)

        inv.setItem(4, card(Material.GOLD_INGOT, "North City Shops (${ShopManager.shopCount()})", "Currently Spawned: ${ShopManager.npcCount()}", ACCENT, "Stand behind your shop counter, face the customer area, and click any shop below to spawn its human FancyNpc clerk!"))

        val slots = listOf(19, 20, 21, 22, 23, 24)
        for ((i, sid) in ShopManager.shopIds().take(slots.size).withIndex()) {
            val def = ShopManager.getShop(sid) ?: continue
            val spawned = ShopManager.allSpawnedNpcs().count { it.shopId == sid }
            inv.setItem(
                slots[i],
                card(
                    Material.EMERALD,
                    def.title,
                    if (spawned > 0) "✔ Spawned ($spawned)" else "Not Placed Yet",
                    if (spawned > 0) GREEN else def.accentColor,
                    "${def.subtitle} (${def.items.size} rank-gated items). Opens Schedule 1 Shop Dialog on right-click!",
                    "Click to Spawn '${def.defaultNpcName}' Here"
                )
            )
            holder.slotActionMap[slots[i]] = "shop:spawn:$sid"
        }

        inv.setItem(31, card(Material.BARRIER, "Remove Nearest Shopkeeper (5m)", "Cleanup Tool", RED, "Removes the closest spawned shopkeeper FancyNpc within 5 blocks."))
        holder.slotActionMap[31] = "shop:remove_near"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openDealersScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.DEALERS)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 6: Spawn Dealers (FancyNpcs)", PURPLE))
        holder.inv = inv
        fillBorder(inv)

        inv.setItem(4, card(Material.EMERALD, "Hireable Street Dealers (${DealerManager.dealerCount()})", "Currently Spawned: ${DealerManager.npcCount()}", PURPLE, "Stand in each dealer's district and click below to spawn them with their 2-step hiring dialogue & 5-slot stock."))

        val slots = listOf(20, 21, 23, 24)
        for ((i, did) in DealerManager.dealerIds().take(slots.size).withIndex()) {
            val def = DealerManager.getDealer(did) ?: continue
            val spawned = DealerManager.allSpawnedNpcs().count { it.dealerId == did }
            inv.setItem(
                slots[i],
                card(
                    Material.PLAYER_HEAD,
                    def.name,
                    if (spawned > 0) "✔ Spawned ($spawned)" else "Not Placed Yet",
                    if (spawned > 0) GREEN else def.accentColor,
                    "${def.subtitle} | Fee: $${def.signingFee.toInt()} | Cut: ${(def.cutPercent * 100).toInt()}% | 5 Slots / 10 Customers.",
                    "Click to Spawn '${def.name}' Here"
                )
            )
            holder.slotActionMap[slots[i]] = "dealer:spawn:$did"
        }

        inv.setItem(31, card(Material.BARRIER, "Remove Nearest Dealer (5m)", "Cleanup Tool", RED, "Removes the closest spawned dealer FancyNpc within 5 blocks."))
        holder.slotActionMap[31] = "dealer:remove_near"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openCustomersScreen(player: Player, page: Int = 0) {
        val holder = AdminSetupHolder(AdminScreen.CUSTOMERS, page)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 7: Customers & Regions", GREEN))
        holder.inv = inv
        fillBorder(inv)

        val curReg = WorldGuardHook.primaryRegionName(player.location)
        val allCust = CustomerOrderManager.allCustomers()
        val world = player.world

        inv.setItem(4, card(Material.PLAYER_HEAD, "Customers (${allCust.size}) | Standing In: $curReg", "L-Click: Spawn | R-Click: Set Region | Shift: Walk Test", GREEN, "Right-click any customer to assign them to your current WorldGuard region ('$curReg'). Shift-click to immediately watch them walk to a meetup!"))

        val grid = innerGridSlots()
        for ((idx, cust) in allCust.drop(page * grid.size).take(grid.size).withIndex()) {
            val slot = grid[idx]
            val regId = cust.effectiveRegionId()
            val regOk = !WorldGuardHook.isAvailable() || WorldGuardHook.regionExists(world, regId)
            val spotsInReg = SupplierManager.allMeetupSpotsInRegion(world.name, regId).size
            val lifeNote = if (!cust.lifeNpcId.isNullOrBlank()) "Scheduled Life NPC (${cust.lifeNpcId})" else "Stationary Customer"
            inv.setItem(
                slot,
                card(
                    if (regOk) Material.PLAYER_HEAD else Material.ORANGE_CONCRETE,
                    cust.name,
                    "Region: $regId ${if (regOk) "(✔ $spotsInReg spots)" else "(⚠ Missing in WG!)"}",
                    if (regOk) cust.status.color else RED,
                    "$lifeNote | Tier: ${cust.status.displayName} (Max $${cust.maxBudget.toInt()}). Likes: ${cust.favoriteStrain.displayName}.",
                    "L: Spawn Here | R: Bind '$curReg' | Shift: Walk Test"
                )
            )
            holder.slotActionMap[slot] = "cust:${cust.id}"
        }

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openLifeNpcsScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.LIFE_NPCS)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 8: Life NPCs, Cops & Homeless", BLUE))
        holder.inv = inv
        fillBorder(inv)

        val curReg = WorldGuardHook.primaryRegionName(player.location)
        inv.setItem(4, card(Material.BELL, "Scheduled NPCs (${NpcLifeManager.count()}) | Region: $curReg", "Click NPC Below to Bind Region / Force Respawn", BLUE, "Left-Click a scheduled NPC to bind them to your current WG region ('$curReg'). Right-Click to force-respawn them. Use bottom row to quick-spawn Citizen/Cop/Homeless!"))

        val grid = innerGridSlots()
        val profiles = NpcLifeManager.allProfiles()
        for ((idx, prof) in profiles.take(14).withIndex()) {
            val slot = grid[idx]
            val st = NpcLifeManager.getState(prof.id)
            val act = st?.currentActivity ?: "idle"
            val reg = prof.regionId.ifBlank { "none" }
            inv.setItem(
                slot,
                card(
                    if (prof.role.name == "COP") Material.SHIELD else Material.NAME_TAG,
                    prof.name,
                    "Job: ${prof.jobId} | Region: $reg",
                    if (prof.role.name == "COP") BLUE else ACCENT,
                    "Home Node: ${prof.homeNodeId} | Activity: $act | Schedule Slots: ${prof.schedule.size}.",
                    "L-Click: Bind '$curReg' | R-Click: Force Respawn"
                )
            )
            holder.slotActionMap[slot] = "life:${prof.id}"
        }

        inv.setItem(30, card(Material.IRON_CHESTPLATE, "+ Spawn Patrol Cop Here", "FancyNpc Cop", BLUE, "Spawns an armed FancyNpc Police Officer right here."))
        holder.slotActionMap[30] = "quick_npc:cop"

        inv.setItem(31, card(Material.BOWL, "+ Spawn Homeless Here", "15% Beg Chance / 15m CD", ACCENT, "Spawns a Homeless FancyNpc who occasionally asks nearby players for $1-$15."))
        holder.slotActionMap[31] = "quick_npc:homeless"

        inv.setItem(32, card(Material.LEATHER_CHESTPLATE, "+ Spawn Street Citizen Here", "Stealable + Street Deals", GREEN, "Spawns a stealable FancyNpc Street Citizen right here."))
        holder.slotActionMap[32] = "quick_npc:citizen"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun openInfraScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.INFRA)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 9: Properties, ATMs & Map POIs", ACCENT))
        holder.inv = inv
        fillBorder(inv)

        inv.setItem(4, card(Material.OAK_DOOR, "City Infrastructure", "Properties: ${PropertyManager.propertyCount()} | ATMs: ${BankManager.allAtms().size} | POIs: ${MapAppManager.allCustomPois().size}", ACCENT, "Look at any door or ATM block before clicking to register it immediately!"))

        inv.setItem(20, card(Material.EMERALD_BLOCK, "+ Register ATM at Looked Block", "ATMs Placed: ${BankManager.allAtms().size}", BLUE, "Look directly at your ATM block (within 5 blocks) and click to turn it into a working North City Bank ATM!"))
        holder.slotActionMap[20] = "infra:add_atm"

        inv.setItem(21, card(Material.OAK_DOOR, "+ Create Motel Room Door ($500)", "Template: motel_room", GREEN, "Look directly at a door block and click to turn it into an instanced $500 Motel Room property!"))
        holder.slotActionMap[21] = "infra:prop_motel"

        inv.setItem(23, card(Material.IRON_DOOR, "+ Create Warehouse Door ($5,000)", "Template: warehouse", ACCENT, "Look directly at a door block and click to turn it into an instanced $5,000 Warehouse property!"))
        holder.slotActionMap[23] = "infra:prop_warehouse"

        inv.setItem(24, card(Material.BEACON, "+ Add Map Landmark POI Here", "Region: ${WorldGuardHook.primaryRegionName(player.location)}", PURPLE, "Adds a visible landmark pin on the Aerial Satellite Map & GPS Map right at your position."))
        holder.slotActionMap[24] = "infra:add_poi"

        inv.setItem(31, card(Material.PLAYER_HEAD, "+ Spawn Apartment Landlord NPC", "Unlocks Player Clock on Purchase", GREEN, "Spawns the Apartment Landlord FancyNpc right here! New players buy their first apartment from him to start their 07:00 AM clock."))
        holder.slotActionMap[31] = "infra:spawn_landlord"

        inv.setItem(30, card(Material.WOODEN_AXE, "Property Template: Set Pos1", "Custom Interior Corner 1", ACCENT, "Sets Corner 1 of a custom property interior."))
        holder.slotActionMap[30] = "infra:pos1"

        inv.setItem(32, card(Material.STONE_AXE, "Property Template: Set Pos2", "Custom Interior Corner 2", ACCENT, "Sets Corner 2 of a custom property interior. Then run /ncdialog prop save <name>."))
        holder.slotActionMap[32] = "infra:pos2"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    fun computeHealthIssues(world: org.bukkit.World): List<Pair<String, String>> {
        val issues = mutableListOf<Pair<String, String>>()

        if (!FancyNpcsHook.isAvailable()) {
            issues.add("FancyNpcs Missing" to "Install FancyNpcs so all North City NPCs can spawn with human skins!")
        }
        if (!MoneyHook.isVaultConnected()) {
            issues.add("Vault Economy Missing" to "Install Vault + EssentialsX (or Economy plugin) for real Cash transactions.")
        }
        if (!WorldGuardHook.isAvailable()) {
            issues.add("WorldGuard Missing" to "Install WorldGuard to define districts for regional customer meetups & region quests.")
        } else {
            val wgRegions = WorldGuardHook.listRegionsInWorld(world).toSet()
            if (wgRegions.isEmpty()) {
                issues.add("No WorldGuard Regions" to "No WG regions exist in '${world.name}'. Define districts like motel_strip, hospital, downtown.")
            } else {
                val missingCustRegs = CustomerOrderManager.allCustomers()
                    .map { it.effectiveRegionId() }
                    .filter { it.isNotBlank() && it !in wgRegions }
                    .distinct()
                if (missingCustRegs.isNotEmpty()) {
                    issues.add("Unmapped Customer Regions" to "Customers point to missing WG region(s): ${missingCustRegs.take(5).joinToString(", ")}. Rebind them in Step 7!")
                }
            }
        }

        val rep = WaypointGraph.checkConnectivity(world.name)
        if (rep.totalNodes < 4) {
            issues.add("Too Few Street Nodes (${rep.totalNodes})" to "Add street waypoint nodes in Step 2 so customers walk along roads instead of straight lines.")
        } else if (rep.isolatedNodeIds.isNotEmpty()) {
            issues.add("Isolated Waypoint Nodes (${rep.isolatedNodeIds.size})" to "Orphan nodes: ${rep.isolatedNodeIds.take(4).joinToString(", ")}. Click Auto-Link Nearby in Step 2!")
        } else if (rep.componentCount > 1) {
            issues.add("Disconnected Street Islands (${rep.componentCount})" to "Your street graph is split into ${rep.componentCount} disconnected pieces. Link bridges between districts!")
        }

        if (SupplierManager.meetupSpotCount() == 0) {
            issues.add("No Meetup Spots Placed" to "Add regional Meetup Spots in Step 3 so customers & >90% trust suppliers have curated spots.")
        }
        if (SupplierManager.stashCount() == 0) {
            issues.add("No Dead-Drop Stashes" to "Mount at least 2 Wall Dead-Drop Stashes in Step 4 (otherwise suppliers refuse dead-drop orders!).")
        }
        val missingPay = SupplierManager.supplierIds().filter { !SupplierPaymentStashManager.hasPayStashFor(it) }
        if (missingPay.isNotEmpty()) {
            issues.add("Missing Supplier Pay Stash" to "Suppliers without a Payment Stash: ${missingPay.joinToString(", ")}. Place them in Step 4!")
        }
        if (ShopManager.npcCount() == 0) {
            issues.add("No Shopkeepers Spawned" to "Spawn Dan's Hardware & Gas-Mart in Step 5.")
        }
        if (DealerManager.npcCount() == 0) {
            issues.add("No Dealers Spawned" to "Spawn at least Benji Coleman in Step 6.")
        }
        if (PropertyManager.propertyCount() == 0) {
            issues.add("No Property Doors Registered" to "Create a Motel Room door in Step 9 so players can grow inside private interiors.")
        }
        if (BankManager.allAtms().isEmpty()) {
            issues.add("No ATMs Registered" to "Register at least 1 Bank ATM in Step 9.")
        }
        return issues
    }

    fun openDiagnosticsScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.DIAGNOSTICS)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Step 10: City Health Diagnostics", RED))
        holder.inv = inv
        fillBorder(inv)

        val issues = computeHealthIssues(player.world)
        inv.setItem(
            4,
            card(
                if (issues.isEmpty()) Material.EMERALD_BLOCK else Material.REDSTONE_BLOCK,
                if (issues.isEmpty()) "✔ CITY 100% LAUNCH READY!" else "⚠ ${issues.size} Setup Issue(s) Detected",
                "Automated Pre-Flight Check",
                if (issues.isEmpty()) GREEN else RED,
                if (issues.isEmpty()) "Every region, street graph, stash, shop, dealer, property & ATM passed verification!" else "Resolve the items below so players never hit blocked orders or broken walks."
            )
        )

        val grid = innerGridSlots()
        if (issues.isEmpty()) {
            inv.setItem(22, card(Material.NETHER_STAR, "All Systems Green!", "Zero Errors", GREEN, "Your North City world is fully configured and ready for players."))
        } else {
            for ((idx, pair) in issues.take(grid.size).withIndex()) {
                val (title, desc) = pair
                inv.setItem(grid[idx], card(Material.PAPER, title, "Action Needed", RED, desc))
            }
        }

        inv.setItem(47, card(Material.CHAIN, "Quick Fix: Auto-Link Nodes (24m)", "Connect Nearby Streets", BLUE, "Connects all waypoint nodes within 24 blocks."))
        holder.slotActionMap[47] = "node:autolink_24"

        inv.setItem(51, card(Material.CLOCK, "Run Live Walking Meetup Test", "Watch Customer Walk Now", GREEN, "Triggers an instant order with Dr. Nadia (or first customer) to verify street walking live!"))
        holder.slotActionMap[51] = "action:walk_test_default"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onAdminMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? AdminSetupHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val now = System.currentTimeMillis()
        val last = clickDebounceMs[player.uniqueId] ?: 0L
        if (now - last < 180L) return
        clickDebounceMs[player.uniqueId] = now

        val action = holder.slotActionMap[event.slot] ?: return
        when {
            action == "close" -> player.closeInventory()
            action == "back" -> openDashboard(player)
            action == "open:REGIONS" -> openRegionsScreen(player, 0)
            action == "open:NODES" -> openNodesScreen(player)
            action == "open:MEETUPS" -> openMeetupsScreen(player, 0)
            action == "open:STASHES" -> openStashesScreen(player)
            action == "open:SHOPS" -> openShopsScreen(player)
            action == "open:DEALERS" -> openDealersScreen(player)
            action == "open:CUSTOMERS" -> openCustomersScreen(player, 0)
            action == "open:LIFE_NPCS" -> openLifeNpcsScreen(player)
            action == "open:INFRA" -> openInfraScreen(player)
            action == "open:DIAGNOSTICS" -> openDiagnosticsScreen(player)
            action == "open:SETTINGS" -> openSettingsScreen(player)
            action.startsWith("cfg_toggle:") -> {
                val keyPath = action.removePrefix("cfg_toggle:")
                val cfgFile = java.io.File(plugin.dataFolder, "config.yml")
                val yml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(cfgFile)
                val cur = yml.getBoolean(keyPath, true)
                yml.set(keyPath, !cur)
                runCatching { yml.save(cfgFile) }
                com.northcity.dialog.config.DialogConfig.load(plugin)
                for (p in Bukkit.getOnlinePlayers()) com.northcity.dialog.gameplay.InventoryLockManager.enforce(p)
                playClick(player, if (!cur) 1.4f else 0.9f)
                player.sendMessage(Component.text("[Settings] Set '$keyPath' = ${!cur}!", GREEN))
                openSettingsScreen(player)
            }
            action == "cfg:reload_all" -> {
                com.northcity.dialog.config.DialogConfig.load(plugin)
                com.northcity.dialog.shop.ShopManager.reload(plugin)
                com.northcity.dialog.sales.DealerManager.reload(plugin)
                com.northcity.dialog.npc.NpcLifeManager.reload(plugin)
                com.northcity.dialog.dialogue.DialogueRegistry.loadAll(plugin)
                playClick(player, 1.45f)
                player.sendMessage(Component.text("[NorthCity] Reloaded config, shops, dealers, NPCs & dialogues!", GREEN))
                openSettingsScreen(player)
            }

            action == "toggle:node_debug" -> {
                toggleNodeDebugParticles(player)
                if (holder.screen == AdminScreen.NODES) openNodesScreen(player) else openDashboard(player)
            }
            action == "action:set_spawn" -> {
                player.world.setSpawnLocation(player.location)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[Admin Setup] World spawn set to X:${player.location.blockX}, Y:${player.location.blockY}, Z:${player.location.blockZ}!", GREEN))
                openDashboard(player)
            }
            action == "action:walk_test_default" -> {
                player.closeInventory()
                val ord = CustomerOrderManager.forceTestWalkingOrder(player, null)
                if (ord != null) {
                    player.sendMessage(Component.text("[Walk Test] Started live walking meetup for ${ord.customerName} -> '${ord.meetupLabel}'!", GREEN))
                } else {
                    player.sendMessage(Component.text("[Walk Test] Could not start test order (check customers & meetup spots).", RED))
                }
            }
            action.startsWith("tp_region:") -> {
                val regId = action.removePrefix("tp_region:")
                val center = WorldGuardHook.getRegionBounds(player.world, regId)?.centerLocation()
                if (center != null) {
                    player.closeInventory()
                    player.teleport(center)
                    player.sendMessage(Component.text("[Setup] Teleported to center of WorldGuard region '$regId'.", GREEN))
                }
            }
            action == "node:place_auto" -> {
                val id = "street_${WaypointGraph.count() + 1}"
                val node = WaypointGraph.addNode(id, player.location)
                val linked = WaypointGraph.autoLinkNearby(player.world.name, 24.0)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[Waypoints] Placed '${node.id}' at (${node.x.toInt()}, ${node.z.toInt()}) & auto-linked $linked edge(s)!", GREEN))
                openNodesScreen(player)
            }
            action == "node:autolink_24" -> {
                val added = WaypointGraph.autoLinkNearby(player.world.name, 24.0)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[Waypoints] Auto-linked $added new street connection(s) within 24 blocks!", GREEN))
                if (holder.screen == AdminScreen.DIAGNOSTICS) openDiagnosticsScreen(player) else openNodesScreen(player)
            }
            action == "node:remove_near" -> {
                val removed = WaypointGraph.removeNearestNode(player.location, 6.0)
                if (removed != null) {
                    player.sendMessage(Component.text("[Waypoints] Removed node '${removed.id}'.", ACCENT))
                } else {
                    player.sendMessage(Component.text("[Waypoints] No node found within 6 blocks.", RED))
                }
                openNodesScreen(player)
            }
            action == "node:check" -> {
                val rep = WaypointGraph.checkConnectivity(player.world.name)
                player.sendMessage(Component.text("[Waypoints Audit] Nodes: ${rep.totalNodes} | Links: ${rep.totalLinks} | Connected Groups: ${rep.componentCount} | Largest: ${rep.largestComponentSize}", BLUE))
                if (rep.isolatedNodeIds.isNotEmpty()) {
                    player.sendMessage(Component.text("Isolated Nodes: ${rep.isolatedNodeIds.joinToString(", ")}", RED))
                } else if (rep.componentCount == 1) {
                    player.sendMessage(Component.text("✔ Entire street graph is 100% connected!", GREEN))
                }
            }
            action == "meetup:add_here" -> {
                val reg = WorldGuardHook.primaryRegionName(player.location).lowercase().takeIf { it != "wilderness" } ?: ""
                val autoId = "spot_${if (reg.isNotBlank()) reg else "city"}_${SupplierManager.meetupSpotCount() + 1}"
                val label = if (reg.isNotBlank()) "${reg.replace("_", " ").replaceFirstChar { it.uppercase() }} Spot #${SupplierManager.allMeetupSpotsInRegion(player.world.name, reg).size + 1}" else "City Spot #${SupplierManager.meetupSpotCount() + 1}"
                val rec = SupplierManager.addMeetupSpot(autoId, label, player.location, reg)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[Meetup] Added '${rec.label}' (${rec.id}) in region '${rec.regionId.ifBlank { "Global" }}'!", GREEN))
                openMeetupsScreen(player, holder.page)
            }
            action.startsWith("meetup_item:") -> {
                val spId = action.removePrefix("meetup_item:")
                if (event.click == ClickType.RIGHT) {
                    SupplierManager.removeMeetupSpot(spId)
                    player.sendMessage(Component.text("[Meetup] Deleted spot '$spId'.", ACCENT))
                    openMeetupsScreen(player, holder.page)
                } else {
                    SupplierManager.getMeetupSpot(spId)?.toLocation()?.let { loc ->
                        player.closeInventory()
                        player.teleport(loc)
                        player.sendMessage(Component.text("[Meetup] Teleported to '$spId'.", BLUE))
                    }
                }
            }
            action == "stash:give_drop" -> {
                player.inventory.addItem(SupplierManager.createWallStashPlacerItem(1))
                playClick(player, 1.35f)
                player.sendMessage(Component.text("[Stash] Received 3D Wall Dead-Drop Stash! Place it on any wall.", GREEN))
            }
            action.startsWith("stash:give_pay:") -> {
                val supId = action.removePrefix("stash:give_pay:")
                SupplierPaymentStashManager.createPayStashPlacerItem(supId)?.let { item ->
                    player.inventory.addItem(item)
                    playClick(player, 1.35f)
                    player.sendMessage(Component.text("[Pay Stash] Received 3D Payment Stash for '$supId'! Place it on any wall.", GREEN))
                }
            }
            action.startsWith("shop:spawn:") -> {
                val sid = action.removePrefix("shop:spawn:")
                val rec = ShopManager.spawnShopNpc(player.location, sid)
                if (rec != null) {
                    playClick(player, 1.4f)
                    player.sendMessage(Component.text("[Shop] Spawned FancyNpc shopkeeper '${rec.displayName}' ($sid) here!", GREEN))
                }
                openShopsScreen(player)
            }
            action == "shop:remove_near" -> {
                val rem = ShopManager.removeNearestShopNpc(player.location, 5.0)
                player.sendMessage(if (rem != null) Component.text("[Shop] Removed '${rem.displayName}'.", ACCENT) else Component.text("No shopkeeper within 5 blocks.", RED))
                openShopsScreen(player)
            }
            action.startsWith("dealer:spawn:") -> {
                val did = action.removePrefix("dealer:spawn:")
                val rec = DealerManager.spawnDealerNpc(player.location, did)
                if (rec != null) {
                    playClick(player, 1.4f)
                    player.sendMessage(Component.text("[Dealer] Spawned FancyNpc dealer '${rec.displayName}' ($did) here!", GREEN))
                }
                openDealersScreen(player)
            }
            action == "dealer:remove_near" -> {
                val rem = DealerManager.removeNearestDealerNpc(player.location, 5.0)
                player.sendMessage(if (rem != null) Component.text("[Dealer] Removed '${rem.displayName}'.", ACCENT) else Component.text("No dealer within 5 blocks.", RED))
                openDealersScreen(player)
            }
            action.startsWith("cust:") -> {
                val cid = action.removePrefix("cust:")
                when {
                    event.isShiftClick -> {
                        player.closeInventory()
                        val ord = CustomerOrderManager.forceTestWalkingOrder(player, cid)
                        if (ord != null) {
                            player.sendMessage(Component.text("[Walk Test] ${ord.customerName} is now walking to '${ord.meetupLabel}'!", GREEN))
                        }
                    }
                    event.click == ClickType.RIGHT -> {
                        val curReg = WorldGuardHook.primaryRegionName(player.location).lowercase()
                        if (curReg == "wilderness") {
                            player.sendMessage(Component.text("[Setup] Stand inside a WorldGuard region first before right-clicking to bind!", RED))
                        } else {
                            CustomerOrderManager.setCustomerRegion(cid, curReg)
                            playClick(player, 1.4f)
                            player.sendMessage(Component.text("[Customer] Bound '$cid' to WorldGuard region '$curReg'!", GREEN))
                            openCustomersScreen(player, holder.page)
                        }
                    }
                    else -> {
                        val rec = CustomerOrderManager.spawnCustomerNpc(player.location, cid)
                        if (rec != null) {
                            playClick(player, 1.4f)
                            player.sendMessage(Component.text("[Customer] Spawned FancyNpc customer '$cid' at your location!", GREEN))
                        }
                        openCustomersScreen(player, holder.page)
                    }
                }
            }
            action.startsWith("life:") -> {
                val pid = action.removePrefix("life:")
                if (event.click == ClickType.RIGHT) {
                    NpcLifeManager.forceRespawn(pid)
                    player.sendMessage(Component.text("[Life NPC] Forced respawn for '$pid'.", GREEN))
                } else {
                    val curReg = WorldGuardHook.primaryRegionName(player.location).lowercase()
                    if (curReg == "wilderness") {
                        player.sendMessage(Component.text("[Setup] Stand inside a WorldGuard region first!", RED))
                    } else {
                        NpcLifeManager.setProfileRegion(pid, curReg)
                        playClick(player, 1.4f)
                        player.sendMessage(Component.text("[Life NPC] Bound '$pid' to WorldGuard region '$curReg'!", GREEN))
                    }
                }
                openLifeNpcsScreen(player)
            }
            action == "quick_npc:cop" -> {
                PoliceWantedManager.spawnTestCop(player.location, "Sgt. Dante Morales", "nc_cop_dante.png")
                playClick(player, 1.35f)
                player.sendMessage(Component.text("[Setup] Spawned FancyNpc Patrol Cop here!", BLUE))
            }
            action == "quick_npc:homeless" -> {
                StealManager.spawnTestCitizen(player.location, "Old Eddie", jobId = "homeless")
                playClick(player, 1.35f)
                player.sendMessage(Component.text("[Setup] Spawned Homeless FancyNpc here!", ACCENT))
            }
            action == "quick_npc:citizen" -> {
                StealManager.spawnTestCitizen(player.location, "North City Citizen", jobId = "citizen")
                playClick(player, 1.35f)
                player.sendMessage(Component.text("[Setup] Spawned Street Citizen FancyNpc here!", GREEN))
            }
            action == "infra:add_atm" -> {
                val loc = player.getTargetBlockExact(5)?.location ?: player.location
                val id = "atm_${BankManager.allAtms().size + 1}"
                val rec = BankManager.addAtm(id, loc)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[ATM] Registered '${rec.id}' at (${rec.x}, ${rec.y}, ${rec.z})!", GREEN))
                openInfraScreen(player)
            }
            action == "infra:prop_motel" -> {
                player.closeInventory()
                val id = "motel_${PropertyManager.propertyCount() + 1}"
                player.performCommand("ncdialog prop create $id 500 motel_room North City Motel #${PropertyManager.propertyCount() + 1}")
            }
            action == "infra:prop_warehouse" -> {
                player.closeInventory()
                val id = "warehouse_${PropertyManager.propertyCount() + 1}"
                player.performCommand("ncdialog prop create $id 5000 warehouse Docks Warehouse #${PropertyManager.propertyCount() + 1}")
            }
            action == "infra:add_poi" -> {
                val reg = WorldGuardHook.primaryRegionName(player.location)
                val id = "poi_${MapAppManager.allCustomPois().size + 1}"
                val label = if (reg != "Wilderness") reg.replace("_", " ").replaceFirstChar { it.uppercase() } else "City Landmark #${MapAppManager.allCustomPois().size + 1}"
                val poi = MapAppManager.addPoi(id, "landmark", label, player.location)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[Map POI] Added '${poi.label}' at (${poi.x.toInt()}, ${poi.z.toInt()})!", GREEN))
                openInfraScreen(player)
            }
            action == "infra:spawn_landlord" -> {
                PropertyManager.spawnLandlordNpc(player.location)
                playClick(player, 1.4f)
                player.sendMessage(Component.text("[Setup] Spawned Apartment Landlord FancyNpc here!", GREEN))
                openInfraScreen(player)
            }
            action == "infra:pos1" -> {
                PropertyManager.setPos1(player)
                playClick(player, 1.25f)
            }
            action == "infra:pos2" -> {
                PropertyManager.setPos2(player)
                playClick(player, 1.25f)
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onAdminMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is AdminSetupHolder) event.isCancelled = true
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uid = event.player.uniqueId
        debugParticleViewers.remove(uid)
        clickDebounceMs.remove(uid)
    }

    fun openSettingsScreen(player: Player) {
        val holder = AdminSetupHolder(AdminScreen.SETTINGS)
        val inv = Bukkit.createInventory(holder, 54, Component.text("Live Game Settings (OP / Admin)", PURPLE))
        holder.inv = inv
        fillBorder(inv)

        val eco = com.northcity.dialog.config.DialogConfig.economy
        val pol = com.northcity.dialog.config.DialogConfig.police
        val stl = com.northcity.dialog.config.DialogConfig.steal

        inv.setItem(4, card(Material.COMPARATOR, "Live Server Settings", "Saves Straight to config.yml", PURPLE, "Click any toggle below to change server gameplay rules immediately without restarting!"))

        val toggles = listOf(
            Triple(19, "economy.lock-main-inventory", "Lock Main Inventory (Hotbar Only)" to eco.lockMainInventory),
            Triple(20, "economy.hide-inventory-in-phone", "Hide Inventory In Phone" to eco.hideInventoryInPhone),
            Triple(21, "economy.enforce-item-ranks", "Enforce Item Rank Requirements" to eco.enforceItemRanks),
            Triple(22, "economy.supplier-require-zero-debt", "Suppliers Require $0 Debt" to eco.supplierRequireZeroDebt),
            Triple(23, "police.enabled", "Police Wanted System" to pol.enabled),
            Triple(24, "steal.enabled", "Pickpocketing (Steal) System" to stl.enabled),
            Triple(25, "economy.auto-trigger-intro-on-join", "Auto-Trigger New Player Intro" to eco.autoTriggerIntroOnJoin)
        )
        for ((slot, cfgPath, pair) in toggles) {
            val (label, on) = pair
            inv.setItem(
                slot,
                card(
                    if (on) Material.LIME_CONCRETE else Material.RED_CONCRETE,
                    label,
                    if (on) "STATUS: ON" else "STATUS: OFF",
                    if (on) GREEN else RED,
                    "Config key: $cfgPath",
                    "Click to Toggle"
                )
            )
            holder.slotActionMap[slot] = "cfg_toggle:$cfgPath"
        }

        inv.setItem(31, card(Material.RECOVERY_COMPASS, "Reload All Configs & YAML Files", "Hot Reload", ACCENT, "Reloads config.yml, shops.yml, dealers.yml, npcs/*.yml and dialogues/*.yml immediately."))
        holder.slotActionMap[31] = "cfg:reload_all"

        addNavFooter(inv, holder)
        player.openInventory(inv)
    }

    private fun innerGridSlots(): List<Int> =
        (1..4).flatMap { r -> (1..7).map { c -> r * 9 + c } }

    private fun fillBorder(inv: Inventory) {
        val pane = ItemStack(Material.BLACK_STAINED_GLASS_PANE, 1).apply {
            editMeta { it.displayName(Component.text(" ")) }
        }
        for (i in 0 until 54) {
            val r = i / 9
            val c = i % 9
            if (r == 0 || r == 5 || c == 0 || c == 8) inv.setItem(i, pane)
        }
    }

    private fun addNavFooter(inv: Inventory, holder: AdminSetupHolder) {
        inv.setItem(45, ItemStack(Material.ARROW, 1).apply {
            editMeta { it.displayName(Component.text("<- Setup Dashboard", ACCENT, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        })
        holder.slotActionMap[45] = "back"
        inv.setItem(49, closeBtn())
        holder.slotActionMap[49] = "close"
    }

    private fun closeBtn(): ItemStack = ItemStack(Material.BARRIER, 1).apply {
        editMeta { it.displayName(Component.text("Close", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
    }

    private fun stepCard(mat: Material, stepNum: Int, title: String, status: String, ok: Boolean, desc: String): ItemStack =
        card(mat, "Step $stepNum: $title", status, if (ok) GREEN else ACCENT, desc, "Click to Open Step $stepNum")

    private fun card(mat: Material, title: String, sub: String, subCol: TextColor, desc: String, footer: String? = null): ItemStack =
        ItemStack(mat, 1).apply {
            editMeta { m -> FarmingItems.applySchedule1Tooltip(m, title, sub, subCol, desc, footer) }
        }

    private fun playClick(player: Player, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.55f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}

class AdminSetupCommand : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!com.northcity.dialog.util.AdminPermissions.isAdmin(sender, com.northcity.dialog.util.AdminPermissions.SETUP)) {
            sender.sendMessage(Component.text("You need OP or northcity.admin.setup permission.", NamedTextColor.RED))
            return true
        }
        val player = sender as? Player ?: run {
            sender.sendMessage("This command can only be used in-game.")
            return true
        }
        when (args.firstOrNull()?.lowercase()) {
            "diag", "diagnostics" -> AdminSetupMenuManager.openDiagnosticsScreen(player)
            "settings", "config" -> AdminSetupMenuManager.openSettingsScreen(player)
            else -> AdminSetupMenuManager.openDashboard(player)
        }
        return true
    }
}
