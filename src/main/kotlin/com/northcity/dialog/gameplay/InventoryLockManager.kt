package com.northcity.dialog.gameplay

import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.phone.PhoneInventoryHider
import com.northcity.dialog.phone.PhoneManager
import com.northcity.dialog.util.SafeStorage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object InventoryLockManager : Listener {
    private val LOCK_COLOR = TextColor.color(0x94A3B8)
    private val ACCENT = TextColor.color(0xFCC860)

    const val CMD_LOCKED_SLOT = 3218

    private val unlockedExtraSlots = ConcurrentHashMap<UUID, Int>()
    private val manualBypassAdmins = ConcurrentHashMap.newKeySet<UUID>()
    private val fullNoticeCooldownMs = ConcurrentHashMap<UUID, Long>()

    private lateinit var plugin: Plugin
    private lateinit var saveFile: File
    lateinit var lockedSlotKey: NamespacedKey
        private set

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin
        this.saveFile = File(plugin.dataFolder, "player_inv_locks.yml")
        this.lockedSlotKey = NamespacedKey(plugin, "nc_locked_inv_slot")
        load()
        Bukkit.getPluginManager().registerEvents(this, plugin)

        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            for (p in Bukkit.getOnlinePlayers()) {
                enforce(p)
            }
        }, 5L)
    }

    fun shutdown() {
        save()
        fullNoticeCooldownMs.clear()
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    fun getUnlockedExtraSlots(uuid: UUID): Int =
        (unlockedExtraSlots[uuid] ?: 0).coerceIn(0, 27)

    fun setUnlockedExtraSlots(player: Player, slots: Int) {
        val clamped = slots.coerceIn(0, 27)
        if (clamped == 0) unlockedExtraSlots.remove(player.uniqueId) else unlockedExtraSlots[player.uniqueId] = clamped
        save()
        if (!PhoneInventoryHider.isHidden(player.uniqueId)) {
            enforce(player)
        }
    }

    fun resetPlayer(uuid: UUID) {
        unlockedExtraSlots.remove(uuid)
        save()
    }

    fun toggleAdminBypass(player: Player): Boolean {
        val uid = player.uniqueId
        val nowOn = if (manualBypassAdmins.remove(uid)) false else {
            manualBypassAdmins.add(uid)
            true
        }
        if (!PhoneInventoryHider.isHidden(uid)) enforce(player)
        return nowOn
    }

    fun shouldEnforceLock(player: Player): Boolean {
        if (!DialogConfig.economy.lockMainInventory) return false
        val isAdmin = com.northcity.dialog.util.AdminPermissions.isAdmin(player, com.northcity.dialog.util.AdminPermissions.BYPASS)
        if (isAdmin && player.uniqueId in manualBypassAdmins) return false
        if (DialogConfig.economy.adminBypassInventoryLock && player.gameMode == GameMode.CREATIVE && isAdmin) {
            return false
        }
        return true
    }

    fun isSlotLocked(player: Player, slotIndex: Int): Boolean {
        if (!shouldEnforceLock(player)) return false
        if (slotIndex !in 9..35) return false
        val firstLocked = 9 + getUnlockedExtraSlots(player.uniqueId)
        return slotIndex >= firstLocked
    }

    @Suppress("DEPRECATION")
    fun createLockedSlotItem(): ItemStack = ItemStack(Material.PAPER, 1).apply {
        editMeta { m ->
            FarmingItems.applyPaperModel(m, CMD_LOCKED_SLOT)
            m.setMaxStackSize(1)
            FarmingItems.applySchedule1Tooltip(
                meta = m,
                title = "Locked Slot",
                subtitleText = "Backpack Required",
                subtitleColor = LOCK_COLOR,
                description = "Only your Hotbar is available right now. Main inventory slots will unlock once Backpacks are added!",
                footer = "Hotbar Capacity Only"
            )
            m.persistentDataContainer.set(lockedSlotKey, PersistentDataType.BYTE, 1.toByte())
        }
    }

    fun isLockedSlotItem(stack: ItemStack?): Boolean =
        stack?.itemMeta?.persistentDataContainer?.get(lockedSlotKey, PersistentDataType.BYTE) == 1.toByte()

    fun enforce(player: Player) {
        if (PhoneInventoryHider.isHidden(player.uniqueId)) return
        val inv = player.inventory

        for (i in 0..8) {
            if (isLockedSlotItem(inv.getItem(i))) inv.setItem(i, null)
        }
        if (isLockedSlotItem(inv.itemInOffHand)) inv.setItemInOffHand(null)

        if (!shouldEnforceLock(player)) {
            for (i in 9..35) {
                if (isLockedSlotItem(inv.getItem(i))) inv.setItem(i, null)
            }
            return
        }

        val firstLocked = 9 + getUnlockedExtraSlots(player.uniqueId)
        for (i in 9 until firstLocked) {
            if (isLockedSlotItem(inv.getItem(i))) inv.setItem(i, null)
        }

        val displaced = mutableListOf<ItemStack>()
        for (i in firstLocked..35) {
            val existing = inv.getItem(i)
            if (isLockedSlotItem(existing)) continue
            if (existing != null && !existing.type.isAir && !PhoneManager.isPhoneItem(existing)) {
                displaced.add(existing.clone())
            }
            inv.setItem(i, createLockedSlotItem())
        }

        for (realItem in displaced) {
            val rem = tryPlaceInUnlockedSlots(player, realItem)
            if (rem != null && !rem.type.isAir && rem.amount > 0) {
                player.world.dropItemNaturally(player.location, rem)
            }
        }
    }

    private fun tryPlaceInUnlockedSlots(player: Player, stack: ItemStack): ItemStack? {
        val inv = player.inventory
        val limit = 9 + getUnlockedExtraSlots(player.uniqueId)
        var remaining = stack.amount
        val maxStack = stack.maxStackSize

        for (i in 0 until limit) {
            if (i == PhoneManager.PHONE_SLOT) continue
            val ex = inv.getItem(i) ?: continue
            if (ex.type.isAir || isLockedSlotItem(ex)) continue
            if (ex.isSimilar(stack) && ex.amount < maxStack) {
                val add = minOf(remaining, maxStack - ex.amount)
                ex.amount += add
                remaining -= add
                if (remaining <= 0) return null
            }
        }
        for (i in 0 until limit) {
            if (i == PhoneManager.PHONE_SLOT) continue
            val ex = inv.getItem(i)
            if (ex == null || ex.type.isAir) {
                val place = minOf(remaining, maxStack)
                inv.setItem(i, stack.clone().apply { amount = place })
                remaining -= place
                if (remaining <= 0) return null
            }
        }
        return stack.clone().apply { amount = remaining }
    }

    private fun hasRoomInUnlockedSlots(player: Player, item: ItemStack): Boolean {
        val inv = player.inventory
        val limit = 9 + getUnlockedExtraSlots(player.uniqueId)
        val maxStack = item.maxStackSize
        for (i in 0 until limit) {
            if (i == PhoneManager.PHONE_SLOT) continue
            val ex = inv.getItem(i)
            if (ex == null || ex.type.isAir) return true
            if (!isLockedSlotItem(ex) && ex.isSimilar(item) && ex.amount < maxStack) return true
        }
        return false
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        if (PhoneInventoryHider.isHidden(player.uniqueId)) return
        if (!shouldEnforceLock(player)) return

        if (isLockedSlotItem(event.currentItem) || isLockedSlotItem(event.cursor)) {
            event.isCancelled = true
            return
        }
        if (event.clickedInventory == player.inventory && isSlotLocked(player, event.slot)) {
            event.isCancelled = true
            return
        }
        if (event.action == InventoryAction.COLLECT_TO_CURSOR && isLockedSlotItem(event.cursor)) {
            event.isCancelled = true
            return
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        if (PhoneInventoryHider.isHidden(player.uniqueId)) return
        if (!shouldEnforceLock(player)) return

        if (isLockedSlotItem(event.oldCursor)) {
            event.isCancelled = true
            return
        }
        val topSize = event.view.topInventory.size
        for (rawSlot in event.rawSlots) {
            if (rawSlot >= topSize) {
                val pSlot = event.view.convertSlot(rawSlot)
                if (isSlotLocked(player, pSlot)) {
                    event.isCancelled = true
                    return
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPickupItem(event: EntityPickupItemEvent) {
        val player = event.entity as? Player ?: return
        if (PhoneInventoryHider.isHidden(player.uniqueId)) {
            event.isCancelled = true
            return
        }
        if (!shouldEnforceLock(player)) return

        val picked = event.item.itemStack
        if (!hasRoomInUnlockedSlots(player, picked)) {
            event.isCancelled = true
            val now = System.currentTimeMillis()
            val last = fullNoticeCooldownMs[player.uniqueId] ?: 0L
            if (now - last >= 3000L) {
                fullNoticeCooldownMs[player.uniqueId] = now
                player.sendMessage(
                    Component.text("[Inventory] ", ACCENT, TextDecoration.BOLD)
                        .append(Component.text("Hotbar full! Main inventory is locked until Backpacks are unlocked.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                )
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onDropLockedItem(event: PlayerDropItemEvent) {
        if (isLockedSlotItem(event.itemDrop.itemStack)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onSwapLockedItem(event: PlayerSwapHandItemsEvent) {
        if (isLockedSlotItem(event.mainHandItem) || isLockedSlotItem(event.offHandItem)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDeathStripLocked(event: PlayerDeathEvent) {
        event.drops.removeIf { isLockedSlotItem(it) }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (event.player.isOnline) enforce(event.player)
        }, 6L)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onRespawn(event: PlayerRespawnEvent) {
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (event.player.isOnline) enforce(event.player)
        }, 6L)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (event.player.isOnline) enforce(event.player)
        }, 2L)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        fullNoticeCooldownMs.remove(event.player.uniqueId)
    }

    private fun load() {
        unlockedExtraSlots.clear()
        val yaml = SafeStorage.loadYaml(saveFile)
        val sec = yaml.getConfigurationSection("players") ?: return
        for (uidStr in sec.getKeys(false)) {
            val uid = runCatching { UUID.fromString(uidStr) }.getOrNull() ?: continue
            val count = sec.getInt(uidStr, 0).coerceIn(0, 27)
            if (count > 0) unlockedExtraSlots[uid] = count
        }
    }

    private fun save() {
        if (!::saveFile.isInitialized) return
        val yaml = YamlConfiguration()
        for ((uid, count) in unlockedExtraSlots) {
            if (count > 0) yaml.set("players.$uid", count)
        }
        SafeStorage.saveYamlAsync(saveFile, yaml)
    }
}
