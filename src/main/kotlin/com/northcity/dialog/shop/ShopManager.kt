package com.northcity.dialog.shop

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.progression.RankManager
import com.northcity.dialog.progression.StreetRank
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.steal.StealManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Display
import com.northcity.dialog.compat.FancyNpcsHook
import com.northcity.dialog.compat.ManagedNpcRole
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import java.util.Locale
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener

import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent


import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.ItemStack

import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ShopMenuHolder(
    val shopId: String,
    val page: Int = 0,
    val slotEntries: MutableMap<Int, ShopItemEntry> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object ShopManager : Listener {
    private const val ITEMS_PER_PAGE = 45
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)
    private val RED = TextColor.color(0xFF5E5E)

    private val shops = ConcurrentHashMap<String, ShopDefinition>()
    private val spawnedNpcs = ConcurrentHashMap<UUID, SpawnedShopNpc>()
    private val clickCooldownMs = ConcurrentHashMap<UUID, Long>()

    private lateinit var plugin: Plugin
    lateinit var shopNpcKey: NamespacedKey
        private set

    private lateinit var shopsFile: File
    private lateinit var npcsFile: File
    private var holoTask: BukkitTask? = null

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.shopNpcKey = NamespacedKey(plugin, "nc_shop_id")
        this.shopsFile = File(plugin.dataFolder, "shops.yml")
        this.npcsFile = File(plugin.dataFolder, "shop_npcs.yml")

        loadShops()
        loadSpawnedNpcs()
        FancyNpcsHook.onReady { materializeAllPersistedShops() }
        Bukkit.getPluginManager().registerEvents(this, plugin)

        holoTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            ensureShopHolograms()
        }, 20L, 60L)
    }

    fun reload(plugin: Plugin) {
        saveSpawnedNpcs()
        loadShops()
        ensureShopHolograms()
    }

    fun shutdown() {
        holoTask?.cancel()
        holoTask = null
        saveSpawnedNpcs()
        for (npc in spawnedNpcs.values) {
            FancyNpcsHook.removeManagedNpc(npc.fancyKey)
            npc.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
            npc.holoUuid = null
        }
        shops.clear()
        spawnedNpcs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun shopCount(): Int = shops.size
    fun npcCount(): Int = spawnedNpcs.size
    fun shopIds(): List<String> = shops.keys.sorted()
    fun allSpawnedNpcs(): List<SpawnedShopNpc> = spawnedNpcs.values.toList()
    fun getShop(id: String?): ShopDefinition? = if (id.isNullOrBlank()) null else shops[id.trim().lowercase()]

    fun isShopNpc(entity: LivingEntity): Boolean = false

    fun getShopIdOf(entity: LivingEntity): String? = null

    // ==========================================================
    // 1. Spawning & Removing Persistent FancyNpcs Shopkeepers (Zero Villagers!)
    // ==========================================================
    fun spawnShopNpc(location: Location, shopId: String, customName: String? = null, customSkin: String? = null): SpawnedShopNpc? {
        val def = getShop(shopId) ?: return null
        val name = customName?.takeIf { it.isNotBlank() } ?: def.defaultNpcName
        val skin = customSkin?.takeIf { it.isNotBlank() } ?: def.skin
        val fKey = "nc_shop_${def.id}_${location.blockX}_${location.blockZ}".replace("-", "n")
        val uid = FancyNpcsHook.deterministicUuid(fKey)

        val record = SpawnedShopNpc(
            entityUuid = uid,
            fancyKey = fKey,
            shopId = def.id,
            displayName = name,
            skin = skin,
            worldName = location.world.name,
            x = location.x,
            y = location.y,
            z = location.z,
            yaw = location.yaw
        )
        materializeShopRecord(record, def)
        spawnedNpcs[record.entityUuid] = record
        spawnHologramFor(record, def)
        saveSpawnedNpcs()
        return record
    }

    private fun materializeAllPersistedShops() {
        for (rec in spawnedNpcs.values) {
            val def = shops[rec.shopId] ?: continue
            materializeShopRecord(rec, def)
            spawnHologramFor(rec, def)
        }
    }

    private fun materializeShopRecord(rec: SpawnedShopNpc, def: ShopDefinition) {
        val loc = rec.toLocation() ?: return
        val hex = String.format(Locale.US, "#%06X", def.accentColor.value())
        FancyNpcsHook.spawnManagedNpc(
            key = rec.fancyKey,
            role = ManagedNpcRole.SHOP,
            refId = def.id,
            displayName = rec.displayName,
            miniMessageName = "<$hex><bold>${rec.displayName}",
            jobId = "shopkeeper",
            location = loc,
            skin = rec.skin.ifBlank { def.skin },
            stealable = false,
            turnToPlayer = true,
            fixedUuid = rec.entityUuid
        )
    }

    fun removeNearestShopNpc(origin: Location, maxRadius: Double = 5.0): SpawnedShopNpc? {
        val maxSq = maxRadius * maxRadius
        var best: SpawnedShopNpc? = null
        var bestSq = maxSq
        for (rec in spawnedNpcs.values) {
            val loc = rec.toLocation() ?: continue
            if (loc.world != origin.world) continue
            val dSq = loc.distanceSquared(origin)
            if (dSq <= bestSq) {
                bestSq = dSq
                best = rec
            }
        }
        val target = best ?: return null
        spawnedNpcs.remove(target.entityUuid)
        FancyNpcsHook.removeManagedNpc(target.fancyKey)
        target.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        saveSpawnedNpcs()
        return target
    }

    private fun ensureShopHolograms() {
        for (rec in spawnedNpcs.values) {
            val def = shops[rec.shopId] ?: continue
            val loc = rec.toLocation() ?: continue
            if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) continue
            if (FancyNpcsHook.getManagedByKey(rec.fancyKey) == null) continue

            val existingHolo = rec.holoUuid?.let { Bukkit.getEntity(it) as? TextDisplay }
            if (existingHolo == null || !existingHolo.isValid) {
                spawnHologramFor(rec, def)
            }
        }
    }

    private fun spawnHologramFor(rec: SpawnedShopNpc, def: ShopDefinition) {
        rec.holoUuid?.let { Bukkit.getEntity(it)?.remove() }
        val loc = rec.toLocation() ?: return
        if (!loc.world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) return

        val holoLoc = loc.clone().add(0.0, 2.35, 0.0)
        val disp = loc.world.spawn(holoLoc, TextDisplay::class.java) { td ->
            SafeStorage.tagManagedDisplay(td)
            td.billboard = Display.Billboard.CENTER
            td.isShadowed = true
            td.backgroundColor = Color.fromARGB(185, 16, 18, 24)
            td.text(
                Component.text(def.title, def.accentColor, TextDecoration.BOLD)
                    .append(Component.newline())
                    .append(Component.text(def.subtitle, NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    .append(Component.newline())
                    .append(Component.text("[Right-Click to Shop]", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
        }
        rec.holoUuid = disp.uniqueId
    }

    // ==========================================================
    // 2. Opening & Rendering Schedule 1 Shop GUI
    // ==========================================================
    fun openShop(player: Player, shopId: String, page: Int = 0, playOpenSound: Boolean = true): Boolean {
        if (!DialogConfig.shops.enabled) return false
        val def = getShop(shopId) ?: return false

        val useCompact = def.items.size <= 14
        val perPage = if (useCompact) 14 else ITEMS_PER_PAGE
        val totalPages = ((def.items.size - 1) / perPage + 1).coerceAtLeast(1)
        val safePage = page.coerceIn(0, totalPages - 1)
        val invSize = if (useCompact) 27 else 54

        val titleSuffix = if (totalPages > 1) " (${safePage + 1}/$totalPages)" else ""
        val holder = ShopMenuHolder(def.id, safePage)
        val inv = Bukkit.createInventory(
            holder,
            invSize,
            Component.text("${def.title}$titleSuffix", def.accentColor)
        )
        holder.inv = inv

        val vaultOn = MoneyHook.isVaultConnected()
        val playerBal = if (vaultOn) {
            MoneyHook.resolveNumericBalance(player, DialogConfig.moneyHud.cashPlaceholder, true)
        } else 0.0

        val start = safePage * perPage
        val slice = def.items.drop(start).take(perPage)

        if (useCompact) {
            val compactSlots = when {
                slice.size <= 4 -> listOf(11, 12, 14, 15).take(slice.size)
                slice.size <= 7 -> (10 until 10 + slice.size).toList()
                else -> (1..7).toList() + (10..16).toList()
            }
            for ((i, entry) in slice.withIndex()) {
                val slot = compactSlots.getOrNull(i) ?: continue
                inv.setItem(slot, buildShopDisplayItem(player, entry, playerBal, vaultOn))
                holder.slotEntries[slot] = entry
            }
            populateBottomBar(inv, def, playerBal, vaultOn, safePage, totalPages, rowOffset = 18)
        } else {
            for ((slotIdx, entry) in slice.withIndex()) {
                inv.setItem(slotIdx, buildShopDisplayItem(player, entry, playerBal, vaultOn))
                holder.slotEntries[slotIdx] = entry
            }
            populateBottomBar(inv, def, playerBal, vaultOn, safePage, totalPages, rowOffset = 45)
        }

        player.openInventory(inv)
        if (playOpenSound) {
            playSound(player, DialogConfig.shops.openSound, 1.15f)
        }
        return true
    }

    private fun buildShopDisplayItem(player: Player, entry: ShopItemEntry, playerBal: Double, vaultOn: Boolean): ItemStack {
        val reqRank = entry.requiredRank ?: RankManager.requiredRankForItem(entry.catalogId)
        val unlocked = RankManager.canPlayerUseItem(player, entry.catalogId, entry.requiredRank)
        val base = Schedule1Catalog.createItem(entry.catalogId, 1)
            ?: ItemStack(Material.BARRIER, 1)
        val canAfford = !vaultOn || playerBal + 0.0001 >= entry.price
        val priceColor = if (canAfford) GREEN else RED
        val priceStr = MoneyHook.formatCurrency(entry.price, DialogConfig.moneyHud.currencySymbol, compact = false)
        val maxBulk = DialogConfig.shops.maxBulkBuy

        base.editMeta { m ->
            val lore = m.lore()?.toMutableList() ?: mutableListOf()
            if (lore.isNotEmpty()) {
                val lastPlain = PlainTextComponentSerializer.plainText().serialize(lore.last())
                if (lastPlain.startsWith("Value: ") || lastPlain.contains("| Value: ")) {
                    lore.removeAt(lore.lastIndex)
                }
            }
            lore.add(Component.empty())
            if (!unlocked) {
                lore.add(Component.text("🔒 LOCKED — Requires ${reqRank.displayName}", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                lore.add(Component.text("Price: $priceStr (Earn XP to unlock)", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
            } else {
                val priceLabel = if (!vaultOn && DialogConfig.shops.allowFreeIfNoVault) "$priceStr (Dev Free Mode)" else priceStr
                lore.add(
                    Component.text("Price: ", NamedTextColor.WHITE)
                        .append(Component.text(priceLabel, priceColor, TextDecoration.BOLD))
                        .decoration(TextDecoration.ITALIC, false)
                )
                val controls = if (entry.stackable && base.maxStackSize > 1) {
                    "L-Click: 1x | R-Click: 5x | Shift: ${maxBulk}x"
                } else {
                    "Click to purchase (1x)"
                }
                lore.add(Component.text(controls, ACCENT).decoration(TextDecoration.ITALIC, false))
            }
            m.lore(lore)
            m.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP, ItemFlag.HIDE_UNBREAKABLE)
        }
        return base
    }

    private fun populateBottomBar(
        inv: Inventory,
        def: ShopDefinition,
        playerBal: Double,
        vaultOn: Boolean,
        safePage: Int,
        totalPages: Int,
        rowOffset: Int
    ) {
        val cashIcon = Schedule1Catalog.createItem("cash_bundle", 1) ?: ItemStack(Material.EMERALD, 1)
        val balText = if (vaultOn) {
            MoneyHook.formatCurrency(playerBal, DialogConfig.moneyHud.currencySymbol, compact = false)
        } else if (DialogConfig.shops.allowFreeIfNoVault) {
            "Dev Free Mode (No Vault)"
        } else {
            "Vault Disconnected"
        }
        cashIcon.editMeta { m ->
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Your Cash",
                subtitleText = balText,
                subtitleColor = if (vaultOn) GREEN else ACCENT,
                description = "All purchases at ${def.title} are deducted directly from your Vault cash balance."
            )
        }
        inv.setItem(rowOffset + 0, cashIcon)

        if (safePage > 0) {
            val prev = ItemStack(Material.SPECTRAL_ARROW, 1).apply {
                editMeta { m ->
                    m.displayName(Component.text("<- Previous Page", NamedTextColor.WHITE, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                }
            }
            inv.setItem(rowOffset + 3, prev)
        }

        if (safePage < totalPages - 1) {
            val next = ItemStack(Material.SPECTRAL_ARROW, 1).apply {
                editMeta { m ->
                    m.displayName(Component.text("Next Page ->", NamedTextColor.WHITE, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                }
            }
            inv.setItem(rowOffset + 5, next)
        }

        val close = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m ->
                m.displayName(Component.text("Close", RED, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            }
        }
        inv.setItem(rowOffset + 8, close)
    }

    // ==========================================================
    // 3. Events: Right-Click Shop NPC, Purchase Checkout & Protection
    // ==========================================================
    fun openShopDialog(player: Player, shopId: String, originLoc: Location = player.location): Boolean {
        if (!DialogConfig.shops.enabled) return false
        val def = getShop(shopId) ?: return false
        if (StealManager.isStealing(player.uniqueId) || DialogManager.get(player.uniqueId) != null) return false

        com.northcity.dialog.npc.NpcVoiceManager.speak(player, com.northcity.dialog.npc.NpcVoiceType.SHOPKEEPER, shopId, originLoc)
        val greeting = when (def.id) {
            "hardware" -> "Welcome to Dan's Hardware! Need pots, grow tents, soil, trimmers, or sprinklers? Got the best gear in North City."
            "gasmart" -> "Hey there, welcome to Gas-Mart! Stocked up on Cuke, Energy Drinks, snacks, and every mixer ingredient you need."
            "shredshack" -> "Sup rider! Welcome to Shred Shack — looking for a faster board to cruise the streets?"
            "stans" -> "Keep your voice down... You looking for protection? Everything at Stan's is strictly off the books."
            "oscar" -> "Welcome to the Warehouse. High-grade lab equipment and precursors — only for serious operators."
            else -> "Welcome to ${def.title}! Take a look at what we've got in stock today."
        }
        val theme = DialogConfig.themeForSpeaker(def.defaultNpcName)
        val session = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = def.defaultNpcName,
            rawText = greeting,
            rawOptions = listOf(
                "Browse ${def.title}",
                "Leave (Nevermind)"
            ),
            origin = player.location.clone(),
            onSelectOption = { idx ->
                if (idx == 0) openShop(player, def.id, 0, playOpenSound = true)
            },
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
        return true
    }



    @EventHandler(priority = EventPriority.HIGHEST)
    fun onShopMenuClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? ShopMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val def = getShop(holder.shopId) ?: run {
            player.closeInventory()
            return
        }

        val rowOffset = event.view.topInventory.size - 9
        val slot = event.slot
        when (slot) {
            rowOffset + 3 -> {
                if (holder.page > 0) openShop(player, def.id, holder.page - 1, playOpenSound = false)
                return
            }
            rowOffset + 5 -> {
                openShop(player, def.id, holder.page + 1, playOpenSound = false)
                return
            }
            rowOffset + 8 -> {
                player.closeInventory()
                return
            }
        }

        val entry = holder.slotEntries[slot] ?: return
        val now = System.currentTimeMillis()
        val lastClick = clickCooldownMs[player.uniqueId] ?: 0L
        if (now - lastClick < 220L) return
        clickCooldownMs[player.uniqueId] = now

        val reqRank = entry.requiredRank ?: RankManager.requiredRankForItem(entry.catalogId)
        if (!RankManager.canPlayerUseItem(player, entry.catalogId, entry.requiredRank)) {
            player.sendMessage(
                Component.text("[${def.title}] ", RED, TextDecoration.BOLD)
                    .append(Component.text("Locked! You must reach Rank ${reqRank.displayName} to purchase this item.", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
            )
            playSound(player, "minecraft:entity.villager.no", 0.9f)
            return
        }
        val probe = Schedule1Catalog.createItem(entry.catalogId, 1) ?: return
        val canStack = entry.stackable && probe.maxStackSize > 1
        val qty = if (!canStack) 1 else when {
            event.isShiftClick -> DialogConfig.shops.maxBulkBuy
            event.click == ClickType.RIGHT -> 5
            else -> 1
        }

        val totalCost = entry.price * qty
        val vaultOn = MoneyHook.isVaultConnected()

        if (totalCost > 0.0) {
            if (vaultOn) {
                if (!MoneyHook.hasEnough(player, totalCost)) {
                    val needStr = MoneyHook.formatCurrency(totalCost, DialogConfig.moneyHud.currencySymbol, compact = false)
                    player.sendMessage(
                        Component.text("[${def.title}] ", RED, TextDecoration.BOLD)
                            .append(Component.text("Not enough cash! You need $needStr for ${qty}x.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                    playSound(player, "minecraft:entity.villager.no", 0.9f)
                    return
                }
                val paid = MoneyEffectManager.withdrawCashWithEffect(player, totalCost)
                if (!paid) {
                    player.sendMessage(Component.text("[${def.title}] Payment failed. Please try again.", RED))
                    return
                }
                DialogManager.refreshPlayerNow(player)
            } else if (!DialogConfig.shops.allowFreeIfNoVault) {
                player.sendMessage(Component.text("[${def.title}] Vault economy is not connected on this server.", RED))
                playSound(player, "minecraft:entity.villager.no", 0.9f)
                return
            }
        }

        val purchased = Schedule1Catalog.createItem(entry.catalogId, qty) ?: return
        val leftovers = player.inventory.addItem(purchased)
        for (extra in leftovers.values) {
            player.world.dropItemNaturally(player.location, extra)
        }

        playSound(player, DialogConfig.shops.buySound, 1.45f)
        val itemLabel = Schedule1Catalog.get(entry.catalogId)?.displayName ?: entry.catalogId
        val costDisplay = if (vaultOn) MoneyHook.formatCurrency(totalCost, DialogConfig.moneyHud.currencySymbol, compact = false) else "FREE (No Vault)"
        player.sendMessage(
            Component.text("[${def.title}] ", def.accentColor, TextDecoration.BOLD)
                .append(Component.text("Bought ${qty}x $itemLabel for ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                .append(Component.text(costDisplay, GREEN, TextDecoration.BOLD))
        )

        openShop(player, def.id, holder.page, playOpenSound = false)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onShopMenuDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is ShopMenuHolder) {
            event.isCancelled = true
        }
    }

    private fun playSound(player: Player, id: String, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key(id), Sound.Source.MASTER, 0.65f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }

    // ==========================================================
    // 4. YAML Loading & Persistence (shops.yml + shop_npcs.yml)
    // ==========================================================
    private fun loadShops() {
        shops.clear()
        if (!shopsFile.exists()) {
            shopsFile.parentFile?.mkdirs()
            shopsFile.writeText(DEFAULT_SHOPS_YML, Charsets.UTF_8)
        }

        val yaml = YamlConfiguration.loadConfiguration(shopsFile)
        val root = yaml.getConfigurationSection("shops") ?: return
        for (shopKey in root.getKeys(false)) {
            val sec = root.getConfigurationSection(shopKey) ?: continue
            val id = shopKey.lowercase()
            val title = sec.getString("title") ?: id
            val npcName = sec.getString("npc-name") ?: title
            val subtitle = sec.getString("subtitle") ?: "North City Shop"
            val accent = DialogConfig.parseHex(sec.getString("accent-color"), 0xFCC860)
            val skin = sec.getString("skin") ?: ""

            val itemList = mutableListOf<ShopItemEntry>()
            for (rawMap in sec.getMapList("items")) {
                val cid = rawMap["id"]?.toString()?.trim()?.lowercase() ?: continue
                val catDef = Schedule1Catalog.get(cid) ?: continue
                val price = (rawMap["price"] as? Number)?.toDouble() ?: catDef.price
                val stackable = (rawMap["stackable"] as? Boolean) ?: true
                val note = rawMap["note"]?.toString()
                val explicitRank = StreetRank.parse(rawMap["min-rank"]?.toString())
                itemList.add(ShopItemEntry(cid, price.coerceAtLeast(0.0), stackable, note, explicitRank))
            }

            shops[id] = ShopDefinition(id, title, npcName, subtitle, accent, skin, itemList)
        }
    }

    private fun loadSpawnedNpcs() {
        spawnedNpcs.clear()
        val yaml = SafeStorage.loadYaml(npcsFile)
        val sec = yaml.getConfigurationSection("npcs") ?: return
        for (uidStr in sec.getKeys(false)) {
            val uid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val s = sec.getConfigurationSection(uidStr) ?: continue
            val shopId = s.getString("shop-id")?.lowercase() ?: continue
            val worldName = s.getString("world") ?: continue
            val fKey = s.getString("fancy-key") ?: "nc_shop_${shopId}_${s.getDouble("x").toInt()}_${s.getDouble("z").toInt()}".replace("-", "n")
            spawnedNpcs[uid] = SpawnedShopNpc(
                entityUuid = uid,
                fancyKey = fKey,
                shopId = shopId,
                displayName = s.getString("name") ?: shopId,
                skin = s.getString("skin") ?: "",
                worldName = worldName,
                x = s.getDouble("x"),
                y = s.getDouble("y"),
                z = s.getDouble("z"),
                yaw = s.getDouble("yaw", 0.0).toFloat()
            )
        }
    }

    private fun saveSpawnedNpcs() {
        val yaml = YamlConfiguration()
        for ((uid, rec) in spawnedNpcs) {
            val p = "npcs.$uid"
            yaml.set("$p.fancy-key", rec.fancyKey)
            yaml.set("$p.shop-id", rec.shopId)
            yaml.set("$p.name", rec.displayName)
            yaml.set("$p.skin", rec.skin)
            yaml.set("$p.world", rec.worldName)
            yaml.set("$p.x", rec.x)
            yaml.set("$p.y", rec.y)
            yaml.set("$p.z", rec.z)
            yaml.set("$p.yaw", rec.yaw.toDouble())
        }
        SafeStorage.saveYamlAsync(npcsFile, yaml)
    }

    private val DEFAULT_SHOPS_YML = """
        # ====================================================================
        # North City Schedule 1 NPC Shops (shops.yml)
        # Connected to Vault Economy & Schedule1Catalog (144 Synced Items)
        # Reload live in-game via: /ncdialog reload
        # Spawn a Shopkeeper NPC: /ncdialog shop spawn <shop_id> [Name...]
        # Open via Typewriter/Console: /ncdialog shop open <shop_id> <player>
        # ====================================================================
        shops:
          hardware:
            title: "Dan's Hardware"
            npc-name: "Dan"
            subtitle: "Hardware & Agriculture"
            accent-color: "#FCC860"
            profession: "TOOLSMITH"
            items:
              - id: "plastic_pot"
                price: 20
              - id: "moisture_preserving_pot"
                price: 50
              - id: "air_pot"
                price: 120
              - id: "grow_tent"
                price: 100
              - id: "soil"
                price: 10
              - id: "long_life_soil"
                price: 30
              - id: "extra_long_life_soil"
                price: 60
              - id: "fertilizer"
                price: 30
              - id: "pgr"
                price: 30
              - id: "speed_grow"
                price: 30
              - id: "watering_can"
                price: 15
                stackable: false
              - id: "plant_trimmers"
                price: 10
                stackable: false
              - id: "electric_plant_trimmers"
                price: 50
                stackable: false
              - id: "baggie"
                price: 1
              - id: "jar"
                price: 3
              - id: "packaging_station"
                price: 100
              - id: "packaging_station_mk2"
                price: 750
              - id: "mixing_station"
                price: 500
              - id: "mixing_station_mk2"
                price: 2000
              - id: "drying_rack"
                price: 250
              - id: "pot_sprinkler"
                price: 200
              - id: "big_sprinkler"
                price: 1000
              - id: "soil_pourer"
                price: 300
              - id: "halogen_grow_light"
                price: 40
              - id: "led_grow_light"
                price: 80
              - id: "full_spectrum_grow_light"
                price: 200
              - id: "suspension_rack"
                price: 40
              - id: "brick_press"
                price: 800
              - id: "flashlight"
                price: 15
                stackable: false
              - id: "trash_bag"
                price: 1
              - id: "trash_grabber"
                price: 20
                stackable: false
              - id: "small_storage_rack"
                price: 30
              - id: "medium_storage_rack"
                price: 45
              - id: "large_storage_rack"
                price: 60
              - id: "bed"
                price: 150
              - id: "coffee_table"
                price: 120
              - id: "wooden_square_table"
                price: 50
              - id: "metal_square_table"
                price: 60
              - id: "floor_lamp"
                price: 25
              - id: "tv"
                price: 300
              - id: "display_cabinet"
                price: 250
              - id: "trash_can"
                price: 25

          gasmart:
            title: "Gas-Mart"
            npc-name: "Gas-Mart Clerk"
            subtitle: "Mixers & Essentials"
            accent-color: "#58C4F6"
            profession: "CLERIC"
            items:
              - id: "cuke"
                price: 2
              - id: "banana"
                price: 2
              - id: "paracetamol"
                price: 3
              - id: "donut"
                price: 3
              - id: "viagra"
                price: 4
              - id: "mouthwash"
                price: 4
              - id: "flu_medicine"
                price: 5
              - id: "gasoline"
                price: 5
              - id: "energy_drink"
                price: 6
              - id: "motor_oil"
                price: 6
              - id: "mega_bean"
                price: 7
              - id: "chili"
                price: 7
              - id: "battery"
                price: 8
              - id: "iodine"
                price: 8
              - id: "addy"
                price: 9
              - id: "horse_semen"
                price: 9
              - id: "baggie"
                price: 1
              - id: "jar"
                price: 3
              - id: "trash_bag"
                price: 1
              - id: "flashlight"
                price: 15
                stackable: false
              - id: "old_man_jimmys"
                price: 100

          albert:
            title: "Albert Hoover"
            npc-name: "Albert Hoover"
            subtitle: "Botanical Seed Supplier"
            accent-color: "#7CD676"
            profession: "FARMER"
            items:
              - id: "og_kush_seed"
                price: 30
              - id: "sour_diesel_seed"
                price: 35
              - id: "green_crack_seed"
                price: 40
              - id: "granddaddy_purple_seed"
                price: 45

          shredshack:
            title: "Shred Shack"
            npc-name: "Shred Shack Clerk"
            subtitle: "Skateboards & Cruisers"
            accent-color: "#FACC15"
            profession: "CARTOGRAPHER"
            items:
              - id: "cheap_skateboard"
                price: 75
                stackable: false
              - id: "skateboard"
                price: 250
                stackable: false
              - id: "lightweight_skateboard"
                price: 500
                stackable: false
              - id: "cruiser"
                price: 500
                stackable: false
              - id: "golden_skateboard"
                price: 1500
                stackable: false

          stans:
            title: "Stan's Shop"
            npc-name: "Stan"
            subtitle: "Arms & Protection"
            accent-color: "#FF5E5E"
            profession: "WEAPONSMITH"
            items:
              - id: "baseball_bat"
                price: 50
                stackable: false
              - id: "frying_pan"
                price: 100
                stackable: false
              - id: "machete"
                price: 250
                stackable: false
              - id: "revolver"
                price: 1000
                stackable: false
              - id: "revolver_cylinder"
                price: 10
              - id: "m1911"
                price: 2500
                stackable: false
              - id: "m1911_magazine"
                price: 20

          oscar:
            title: "Oscar's Store"
            npc-name: "Oscar"
            subtitle: "Warehouse Lab & Precursors"
            accent-color: "#C87DFF"
            profession: "LIBRARIAN"
            items:
              - id: "chemistry_station"
                price: 1000
              - id: "lab_oven"
                price: 1000
              - id: "cauldron"
                price: 3000
              - id: "acid"
                price: 40
              - id: "phosphorus"
                price: 40
              - id: "low_quality_pseudo"
                price: 60
              - id: "pseudo"
                price: 80
              - id: "high_quality_pseudo"
                price: 110
              - id: "coca_seed"
                price: 150
    """.trimIndent() + "\n"
}
