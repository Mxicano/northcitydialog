package com.northcity.dialog.catalog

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
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin

class CatalogMenuHolder(
    val category: Schedule1Category?, // null = main categories overview
    val page: Int = 0,
    val slotItemIds: MutableMap<Int, String> = mutableMapOf(),
    val slotCategories: MutableMap<Int, Schedule1Category> = mutableMapOf()
) : InventoryHolder {
    lateinit var inv: Inventory
    override fun getInventory(): Inventory = inv
}

object CatalogMenuManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private const val ITEMS_PER_PAGE = 45

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Schedule1Catalog.init(plugin)
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    @Suppress("DEPRECATION")
    fun openCategoriesMenu(player: Player) {
        val holder = CatalogMenuHolder(category = null, page = 0)
        val inv = Bukkit.createInventory(
            holder,
            27,
            Component.text("Schedule 1 Catalog (${Schedule1Catalog.count()} Items)", ACCENT)
        )
        holder.inv = inv

        val slots = listOf(10, 11, 12, 13, 14, 15, 16, 22)
        for ((idx, cat) in Schedule1Category.entries.withIndex()) {
            val slot = slots.getOrElse(idx) { continue }
            val count = Schedule1Catalog.byCategory(cat).size
            val icon = ItemStack(cat.iconMaterial, 1).apply {
                editMeta { m ->
                    m.setCustomModelData(cat.iconCmd)
                    m.displayName(Component.text(cat.displayName, cat.color, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
                    m.lore(
                        listOf(
                            Component.text("$count synced items", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                            Component.empty(),
                            Component.text("Click to browse category", TextColor.color(0x5BFF82)).decoration(TextDecoration.ITALIC, false)
                        )
                    )
                }
            }
            inv.setItem(slot, icon)
            holder.slotCategories[slot] = cat
        }
        player.openInventory(inv)
    }

    fun openCategory(player: Player, category: Schedule1Category, page: Int = 0) {
        val items = Schedule1Catalog.byCategory(category)
        val totalPages = ((items.size - 1) / ITEMS_PER_PAGE + 1).coerceAtLeast(1)
        val safePage = page.coerceIn(0, totalPages - 1)

        val holder = CatalogMenuHolder(category = category, page = safePage)
        val inv = Bukkit.createInventory(
            holder,
            54,
            Component.text("${category.displayName} (${safePage + 1}/$totalPages)", category.color)
        )
        holder.inv = inv

        val start = safePage * ITEMS_PER_PAGE
        val slice = items.drop(start).take(ITEMS_PER_PAGE)
        for ((slotIdx, def) in slice.withIndex()) {
            val display = Schedule1Catalog.createItem(def.id, 1) ?: continue
            display.editMeta { m ->
                val curLore = m.lore()?.toMutableList() ?: mutableListOf()
                curLore.add(Component.empty())
                curLore.add(Component.text("L-Click: 1x | R-Click: 5x | Shift: 16x", ACCENT).decoration(TextDecoration.ITALIC, false))
                m.lore(curLore)
            }
            inv.setItem(slotIdx, display)
            holder.slotItemIds[slotIdx] = def.id
        }

        // Bottom navigation bar (slots 45..53)
        val backBtn = ItemStack(Material.ARROW, 1).apply {
            editMeta { m ->
                m.displayName(Component.text("<- All Categories", ACCENT, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
            }
        }
        inv.setItem(45, backBtn)

        if (safePage > 0) {
            val prevBtn = ItemStack(Material.SPECTRAL_ARROW, 1).apply {
                editMeta { m -> m.displayName(Component.text("Previous Page", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false)) }
            }
            inv.setItem(48, prevBtn)
        }
        if (safePage < totalPages - 1) {
            val nextBtn = ItemStack(Material.SPECTRAL_ARROW, 1).apply {
                editMeta { m -> m.displayName(Component.text("Next Page", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false)) }
            }
            inv.setItem(50, nextBtn)
        }

        val closeBtn = ItemStack(Material.BARRIER, 1).apply {
            editMeta { m -> m.displayName(Component.text("Close", TextColor.color(0xFF5E5E), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false)) }
        }
        inv.setItem(53, closeBtn)

        player.openInventory(inv)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? CatalogMenuHolder ?: return
        val player = event.whoClicked as? Player ?: return
        event.isCancelled = true
        if (event.clickedInventory != event.view.topInventory) return

        val slot = event.slot
        if (holder.category == null) {
            val cat = holder.slotCategories[slot] ?: return
            openCategory(player, cat, 0)
            playClick(player, 1.2f)
            return
        }

        when (slot) {
            45 -> {
                openCategoriesMenu(player)
                playClick(player, 1.0f)
                return
            }
            48 -> {
                if (holder.page > 0) {
                    openCategory(player, holder.category, holder.page - 1)
                    playClick(player, 1.1f)
                }
                return
            }
            50 -> {
                openCategory(player, holder.category, holder.page + 1)
                playClick(player, 1.1f)
                return
            }
            53 -> {
                player.closeInventory()
                return
            }
        }

        val itemId = holder.slotItemIds[slot] ?: return
        val qty = when {
            event.isShiftClick -> 16
            event.click == ClickType.RIGHT -> 5
            else -> 1
        }
        val stack = Schedule1Catalog.createItem(itemId, qty) ?: return
        val leftovers = player.inventory.addItem(stack)
        for (extra in leftovers.values) {
            player.world.dropItemNaturally(player.location, extra)
        }
        playClick(player, 1.5f)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is CatalogMenuHolder) {
            event.isCancelled = true
        }
    }

    private fun playClick(player: Player, pitch: Float) {
        runCatching {
            val s = Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.55f, pitch)
            player.playSound(s, Sound.Emitter.self())
        }
    }
}
