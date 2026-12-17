package com.northcity.dialog.render

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.session.MoneyFloatEffect
import com.northcity.dialog.session.MoneySlot
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.entity.Player

object MoneyHudRenderer {
    private val HUD_FONT = Key.key("luxtw", "hud")
    private val MONEY_TEXT_FONT = Key.key("luxtw", "money_text")
    private val FX_FONTS = (0 until MoneyFloatEffect.TOTAL_FRAMES).map {
        Key.key("luxtw", "money_fx_$it")
    }

    private const val CASH_BOX_GLYPH = '\uE060'
    private const val BANK_BOX_GLYPH = '\uE061'
    private const val BOX_VISUAL_W = 24
    private const val BOX_ADVANCE_W = 25

    private val CASH_TEXT_COLOR = TextColor.color(0xD8FFE0)
    private val BANK_TEXT_COLOR = TextColor.color(0xD8F2FF)

    fun composeFor(player: Player): Component {
        val cfg = DialogConfig.moneyHud
        val inDialogue = com.northcity.dialog.session.DialogManager.get(player.uniqueId) != null
        if (!cfg.enabled || (!cfg.cashEnabled && !cfg.bankEnabled)) {
            val b = Component.text().append(ObjectiveHudRenderer.composeFor(player, inDialogue = inDialogue))
            if (!inDialogue) b.append(com.northcity.dialog.phone.AerialMapManager.composeGpsHudOverlay(player))
            return b.build()
        }

        val builder = Component.text()
        var currentX = cfg.offsetX
        var cashBoxX: Int? = null
        var bankBoxX: Int? = null

        if (cfg.cashEnabled) {
            cashBoxX = currentX
            val cashText = MoneyHook.getFormattedBalance(
                player = player,
                placeholder = cfg.cashPlaceholder,
                useVaultFallback = cfg.cashUseVaultFallback,
                currencySymbol = cfg.currencySymbol,
                compact = cfg.compactFormat
            )
            builder.append(drawMoneyBox(currentX, CASH_BOX_GLYPH, cashText, CASH_TEXT_COLOR))
            currentX += BOX_VISUAL_W + cfg.gapPx
        }

        if (cfg.bankEnabled) {
            bankBoxX = currentX
            val bankNum = com.northcity.dialog.economy.BankManager.getBankBalance(player.uniqueId)
            val bankText = MoneyHook.formatCurrency(bankNum, cfg.currencySymbol, cfg.compactFormat)
            builder.append(drawMoneyBox(currentX, BANK_BOX_GLYPH, bankText, BANK_TEXT_COLOR))
        }

        // Render active Schedule 1 rising & fading delta popups (+$300 / -$50) above Cash/Bank boxes
        if (cfg.effectsEnabled) {
            val effects = MoneyEffectManager.getEffects(player.uniqueId)
            val tpf = cfg.ticksPerFrame.coerceAtLeast(1)
            for (fx in effects) {
                val frame = fx.currentFrame(tpf)
                if (frame !in FX_FONTS.indices) continue
                val boxX = when (fx.slot) {
                    MoneySlot.CASH -> cashBoxX
                    MoneySlot.BANK -> bankBoxX
                } ?: continue

                val safeDelta = sanitizeFx(fx.formattedText)
                val fxAdvance = fxStringWidth(safeDelta)
                // Center floating delta cleanly over the 24px wide Cash/Bank box
                val visualW = (fxAdvance - 1).coerceAtLeast(0)
                val fxX = boxX + ((BOX_VISUAL_W - visualW) / 2)
                val fxColor = if (fx.isGain) cfg.gainColor else cfg.lossColor

                val fxComp = Component.text(safeDelta)
                    .font(FX_FONTS[frame])
                    .color(fxColor)
                    .shadowColor(ShadowColor.none())
                builder.append(drawAt(fxX, fxAdvance, fxComp))
            }
        }

        builder.append(ObjectiveHudRenderer.composeFor(player, inDialogue = inDialogue))
        if (!inDialogue) {
            builder.append(com.northcity.dialog.phone.AerialMapManager.composeGpsHudOverlay(player))
        }
        return builder.build()
    }

    private fun drawMoneyBox(boxX: Int, boxGlyph: Char, rawAmount: String, textColor: TextColor): Component {
        val builder = Component.text()

        val boxComp = Component.text(boxGlyph.toString())
            .font(HUD_FONT)
            .color(NamedTextColor.WHITE)
            .shadowColor(ShadowColor.none())
        builder.append(drawAt(boxX, BOX_ADVANCE_W, boxComp))

        val safeText = sanitizeAndFit(rawAmount, maxWidthPx = 22)
        val textW = miniStringWidth(safeText)
        val textX = boxX + ((BOX_VISUAL_W - (textW - 1).coerceAtLeast(0)) / 2)
        val textComp = Component.text(safeText)
            .font(MONEY_TEXT_FONT)
            .color(textColor)
            .shadowColor(ShadowColor.none())
        builder.append(drawAt(textX, textW, textComp))

        return builder.build()
    }

    private fun sanitizeAndFit(raw: String, maxWidthPx: Int): String {
        val sb = StringBuilder()
        var w = 0
        for (ch in raw) {
            val cw = miniCharWidth(ch)
            if (cw <= 0) continue
            if (w + cw > maxWidthPx) break
            sb.append(ch)
            w += cw
        }
        return if (sb.isEmpty()) "$0" else sb.toString()
    }

    private fun sanitizeFx(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw) {
            if (fxCharWidth(ch) > 0) sb.append(ch)
        }
        return sb.toString()
    }

    private fun miniCharWidth(c: Char): Int = when (c) {
        ' ' -> 2
        '.', ',' -> 2
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
        '$', '-', '+', 'K', 'M', 'B', 'T', 'k', 'm', 'b', 't' -> 4
        else -> 0
    }

    private fun miniStringWidth(text: String): Int {
        var total = 0
        for (c in text) total += miniCharWidth(c)
        return total
    }

    private fun fxCharWidth(c: Char): Int = when (c) {
        ' ' -> 2
        '.', ',' -> 3
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
        '$', '-', '+', 'K', 'M', 'B', 'T', 'k', 'm', 'b', 't' -> 5
        else -> 0
    }

    private fun fxStringWidth(text: String): Int {
        var total = 0
        for (c in text) total += fxCharWidth(c)
        return total
    }

    private fun drawAt(offsetX: Int, advanceWidth: Int, content: Component): Component {
        return Component.text()
            .append(FontMetrics.space(offsetX))
            .append(content)
            .append(FontMetrics.space(-(offsetX + advanceWidth)))
            .build()
    }
}
