package com.northcity.dialog.phone

import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.render.FontMetrics
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

object PhoneUiHelper {
    private val HUD_FONT = Key.key("luxtw", "hud")
    private val DEFAULT_FONT = Key.key("minecraft", "default")

    const val UI_HOME: Char = ''
    const val UI_MESSAGES: Char = ''
    const val UI_SCHEDULE: Char = ''
    const val UI_PRODUCTS: Char = ''
    const val UI_DEALERS: Char = ''
    const val UI_SUPPLIERS: Char = ''
    const val UI_BANK: Char = ''
    const val UI_MAP: Char = ''

    const val CMD_BLANK = 3210
    const val CMD_BACK = 3211
    const val CMD_CLOSE = 3212
    const val CMD_DECLINE = 3213
    const val CMD_ACCEPT = 3214
    const val CMD_MINUS = 3215
    const val CMD_PLUS = 3216

    /** Converts a vertical phone screen coordinate (row 0..5, col 2..6) to a 54-slot inventory index. */
    fun slot(row: Int, col: Int): Int = row * 9 + col

    /** All 20 content slots inside the vertical 5-column phone body (rows 0..3, cols 2..6). */
    val GRID_20_SLOTS: List<Int> = (0..3).flatMap { r -> (2..6).map { c -> slot(r, c) } }

    /** 15 content slots below a 1-row top banner inside the vertical phone (rows 1..3, cols 2..6). */
    val GRID_15_SLOTS: List<Int> = (1..3).flatMap { r -> (2..6).map { c -> slot(r, c) } }

    /**
     * Composes the inventory title Component that overlays the custom 176x148 Vertical Portrait Smartphone PNG
     * cleanly over a 54-slot inventory AND prints a short live header label right inside the phone's top bar!
     */
    fun buildTitle(uiGlyph: Char, headerLabel: String, headerColor: TextColor = NamedTextColor.WHITE): Component {
        val clipped = if (headerLabel.length > 15) headerLabel.take(14) + "." else headerLabel
        return Component.text()
            // Shift from title origin x=8 to x=0 so 176x148 overlay aligns pixel-perfect with generic_54
            .append(FontMetrics.space(-8))
            .append(
                Component.text(uiGlyph.toString())
                    .font(HUD_FONT)
                    .color(NamedTextColor.WHITE)
                    .shadowColor(ShadowColor.none())
            )
            // Glyph advances 177px (x=0 -> x=177); jump back -132px to x=45 inside the phone header bar!
            .append(FontMetrics.space(-132))
            .append(
                Component.text(clipped)
                    .font(DEFAULT_FONT)
                    .color(headerColor)
                    .shadowColor(ShadowColor.none())
            )
            .build()
    }

    @Suppress("DEPRECATION")
    fun uiButton(cmd: Int, title: String, sub: String, subCol: TextColor, desc: String, footer: String? = null): ItemStack {
        return ItemStack(Material.PAPER, 1).apply {
            editMeta { m ->
                FarmingItems.applyPaperModel(m, cmd)
                FarmingItems.applySchedule1Tooltip(m, title, sub, subCol, desc, footer)
            }
        }
    }

    @Suppress("DEPRECATION")
    fun backButton(label: String = "Back"): ItemStack = ItemStack(Material.PAPER, 1).apply {
        editMeta { m ->
            FarmingItems.applyPaperModel(m, CMD_BACK)
            m.displayName(Component.text("<- $label", TextColor.color(0xFCC860), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
        }
    }

    @Suppress("DEPRECATION")
    fun closeButton(label: String = "Close Phone"): ItemStack = ItemStack(Material.PAPER, 1).apply {
        editMeta { m ->
            FarmingItems.applyPaperModel(m, CMD_CLOSE)
            m.displayName(Component.text(label, TextColor.color(0xFF5E5E), TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false))
        }
    }

    fun declineButton(title: String, desc: String): ItemStack =
        uiButton(CMD_DECLINE, title, "Reject Request", TextColor.color(0xFF5E5E), desc)

    fun acceptButton(title: String, sub: String, desc: String): ItemStack =
        uiButton(CMD_ACCEPT, title, sub, TextColor.color(0x5BFF82), desc)

    fun minusButton(label: String, desc: String): ItemStack =
        uiButton(CMD_MINUS, label, "Lower Price", TextColor.color(0xF87171), desc)

    fun plusButton(label: String, desc: String): ItemStack =
        uiButton(CMD_PLUS, label, "Raise Price", TextColor.color(0x5BFF82), desc)
}
