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
    const val UI_CHAT: Char = ''

    const val CMD_BLANK = 3210
    const val CMD_BACK = 3211
    const val CMD_CLOSE = 3212
    const val CMD_DECLINE = 3213
    const val CMD_ACCEPT = 3214
    const val CMD_MINUS = 3215
    const val CMD_PLUS = 3216
    const val CMD_APP_NETWORK = 3243

    private val ENTITY_HEAD_CMD: Map<String, Int> = mapOf(
        "dr_nadia" to 3220,
        "nurse_omar" to 3221,
        "mech_victor" to 3222,
        "chef_mateo" to 3223,
        "barista_chloe" to 3224,
        "banker_arthur" to 3225,
        "lawyer_sofia" to 3226,
        "courier_devon" to 3227,
        "janitor_hank" to 3228,
        "dj_zara" to 3229,
        "pawn_sal" to 3230,
        "foreman_elena" to 3231,
        "cop_dante" to 3232,
        "cop_claire" to 3233,
        "cop_raymond" to 3234,
        "albert" to 3235,
        "shirley" to 3236,
        "salvador" to 3237,
        "benji" to 3238,
        "molly" to 3239,
        "brad" to 3240,
        "jane" to 3241,
        "system" to 3242
    )

    fun headCmdFor(rawIdOrContact: String?): Int {
        if (rawIdOrContact.isNullOrBlank()) return 3242
        val clean = rawIdOrContact.trim().lowercase()
            .removePrefix("customer:")
            .removePrefix("supplier:")
            .removePrefix("dealer:")
            .removePrefix("cop:")
            .removePrefix("npc:")
        return ENTITY_HEAD_CMD[clean] ?: 3242
    }

    /** Creates an NPC's custom 2D Character Head Avatar item (using native 1.21.4 item_model). */
    fun characterHead(
        rawIdOrContact: String?,
        title: String,
        sub: String,
        subCol: TextColor,
        desc: String,
        footer: String? = null
    ): ItemStack {
        val cmd = headCmdFor(rawIdOrContact)
        return ItemStack(Material.PAPER, 1).apply {
            editMeta { m ->
                FarmingItems.applyPaperModel(m, cmd)
                FarmingItems.applySchedule1Tooltip(m, title, sub, subCol, desc, footer)
            }
        }
    }

    fun slot(row: Int, col: Int): Int = row * 9 + col

    val GRID_20_SLOTS: List<Int> = (0..3).flatMap { r -> (2..6).map { c -> slot(r, c) } }

    val GRID_15_SLOTS: List<Int> = (1..3).flatMap { r -> (2..6).map { c -> slot(r, c) } }

    fun buildTitle(uiGlyph: Char, headerLabel: String, headerColor: TextColor = NamedTextColor.WHITE): Component {
        val clipped = if (headerLabel.length > 15) headerLabel.take(14) + "." else headerLabel
        return Component.text()
            .append(FontMetrics.space(-8))
            .append(
                Component.text(uiGlyph.toString())
                    .font(HUD_FONT)
                    .color(NamedTextColor.WHITE)
                    .shadowColor(ShadowColor.none())
            )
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
