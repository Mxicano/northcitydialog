package com.northcity.dialog.render

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.CustomerOrder
import com.northcity.dialog.phone.CustomerOrderManager
import com.northcity.dialog.phone.DayPeriod
import com.northcity.dialog.phone.MeetupWalkPhase
import com.northcity.dialog.phone.SmartGpsRouter
import com.northcity.dialog.quest.ObjectiveManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Location
import org.bukkit.entity.Player
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

object ObjectiveHudRenderer {
    private val HUD_FONT = Key.key("luxtw", "hud")
    private val TITLE_FONT = Key.key("luxtw", "quest_title")
    private val OBJ_FONTS = listOf(
        Key.key("luxtw", "quest_obj_1"),
        Key.key("luxtw", "quest_obj_2"),
        Key.key("luxtw", "quest_obj_3")
    )

    private const val QUEST_FRAME_GLYPH = ''
    private const val FRAME_WIDTH = 144

    private data class OrderSlotSpec(
        val topAscent: Int,
        val activeGlyph: Char,
        val normalGlyph: Char
    ) {
        val line0Font: Key = Key.key("luxtw", "order_y${topAscent}_l0")
        val line1Font: Key = Key.key("luxtw", "order_y${topAscent}_l1")
        val line2Font: Key = Key.key("luxtw", "order_y${topAscent}_l2")
    }

    // Mode A: Main Quest pinned at top=216 (52px tall) -> Orders stack cleanly below at 160, 116, 72
    private val SLOTS_BELOW_MAIN = listOf(
        OrderSlotSpec(160, '', ''),
        OrderSlotSpec(116, '', ''),
        OrderSlotSpec(72,  '', '')
    )
    private const val OVERFLOW_GLYPH_WITH_MAIN = ''
    private val OVERFLOW_FONT_WITH_MAIN = Key.key("luxtw", "order_ov_28")

    // Mode B: No Main Quest -> NPC Order #1 rises right to the top at 216, then 172, 128, 84!
    private val SLOTS_NO_MAIN = listOf(
        OrderSlotSpec(216, '', ''),
        OrderSlotSpec(172, '', ''),
        OrderSlotSpec(128, '', ''),
        OrderSlotSpec(84,  '', '')
    )
    private const val OVERFLOW_GLYPH_NO_MAIN = ''
    private val OVERFLOW_FONT_NO_MAIN = Key.key("luxtw", "order_ov_40")

    private val TITLE_COLOR = TextColor.color(0xFCC860)
    private val ACTIVE_OBJ_COLOR = TextColor.color(0xE8EEF5)
    private val DONE_OBJ_COLOR = TextColor.color(0x5BFF82)
    private val ORDER_PRIMARY_COLOR = TextColor.color(0x58C4F6)
    private val ORDER_SECONDARY_COLOR = TextColor.color(0x4ADE80)
    private val ORDER_SUB_COLOR = TextColor.color(0xA8B5C8)
    private val URGENT_COLOR = TextColor.color(0xFF5E5E)

    fun composeFor(player: Player, inDialogue: Boolean = false): Component {
        val cfg = DialogConfig.objectivesHud
        if (!cfg.enabled) return Component.empty()
        if (inDialogue && cfg.hideDuringDialogue) return Component.empty()

        val mainQuest = ObjectiveManager.getQuest(player.uniqueId)
        val orders = if (cfg.showNpcOrders) {
            CustomerOrderManager.getScheduledOrdersSorted(player.uniqueId)
        } else {
            emptyList()
        }

        if (mainQuest == null && orders.isEmpty()) return Component.empty()

        val builder = Component.text()
        val boxX = cfg.offsetX
        val maxCards = cfg.maxVisibleCards.coerceIn(1, 4)

        // 1. MAIN QUEST (Always prioritized at top Slot 0 when available!)
        if (mainQuest != null) {
            val frameComp = Component.text(QUEST_FRAME_GLYPH.toString())
                .font(HUD_FONT)
                .color(NamedTextColor.WHITE)
                .shadowColor(ShadowColor.none())
            builder.append(drawAt(boxX, FRAME_WIDTH + 1, frameComp))

            val titleChars = FontMetrics.truncateStyled(
                FontMetrics.parseStyled(PlatformHooks.resolvePlaceholders(player, mainQuest.title), defaultColor = TITLE_COLOR, defaultBold = true),
                maxWidthPx = 116
            )
            if (titleChars.isNotEmpty()) {
                builder.append(drawAt(boxX + 19, FontMetrics.styledWidth(titleChars), FontMetrics.toComponent(titleChars, TITLE_FONT)))
            }

            for (i in mainQuest.objectives.indices.take(3)) {
                val obj = mainQuest.objectives[i]
                val col = if (obj.completed) DONE_OBJ_COLOR else ACTIVE_OBJ_COLOR
                val lineChars = FontMetrics.truncateStyled(
                    FontMetrics.parseStyled(PlatformHooks.resolvePlaceholders(player, obj.displayLine()), defaultColor = col),
                    maxWidthPx = 128
                )
                if (lineChars.isNotEmpty()) {
                    builder.append(drawAt(boxX + 9, FontMetrics.styledWidth(lineChars), FontMetrics.toComponent(lineChars, OBJ_FONTS[i])))
                }
            }
        }

        // 2. STACKED NPC ORDERS (Shift up automatically into Slot 0 if no Main Quest, or when Order #1 finishes!)
        if (orders.isNotEmpty()) {
            val slotPool = if (mainQuest != null) SLOTS_BELOW_MAIN else SLOTS_NO_MAIN
            val orderCapacity = if (mainQuest != null) (maxCards - 1).coerceAtMost(slotPool.size) else maxCards.coerceAtMost(slotPool.size)
            val visibleOrders = orders.take(orderCapacity.coerceAtLeast(0))

            for ((idx, ord) in visibleOrders.withIndex()) {
                val spec = slotPool[idx]
                val isPrimaryOrder = (idx == 0)
                builder.append(renderOrderCard(player, boxX, spec, ord, orderRank = idx + 1, isPrimary = isPrimaryOrder))
            }

            // 3. OVERFLOW QUEUE PILL (Hides extra orders off-screen until active ones finish!)
            val hiddenCount = orders.size - visibleOrders.size
            if (hiddenCount > 0) {
                val ovGlyph = if (mainQuest != null) OVERFLOW_GLYPH_WITH_MAIN else OVERFLOW_GLYPH_NO_MAIN
                val ovFont = if (mainQuest != null) OVERFLOW_FONT_WITH_MAIN else OVERFLOW_FONT_NO_MAIN
                val ovBg = Component.text(ovGlyph.toString())
                    .font(HUD_FONT)
                    .color(NamedTextColor.WHITE)
                    .shadowColor(ShadowColor.none())
                builder.append(drawAt(boxX, FRAME_WIDTH + 1, ovBg))

                val plural = if (hiddenCount == 1) "order" else "orders"
                val ovChars = FontMetrics.truncateStyled(
                    FontMetrics.parseStyled("+$hiddenCount more $plural queued...", defaultColor = TITLE_COLOR),
                    maxWidthPx = 126
                )
                if (ovChars.isNotEmpty()) {
                    builder.append(drawAt(boxX + 10, FontMetrics.styledWidth(ovChars), FontMetrics.toComponent(ovChars, ovFont)))
                }
            }
        }

        return builder.build()
    }

    private fun renderOrderCard(
        player: Player,
        boxX: Int,
        spec: OrderSlotSpec,
        ord: CustomerOrder,
        orderRank: Int,
        isPrimary: Boolean
    ): Component {
        val builder = Component.text()

        val frameGlyph = if (isPrimary) spec.activeGlyph else spec.normalGlyph
        val frameComp = Component.text(frameGlyph.toString())
            .font(HUD_FONT)
            .color(NamedTextColor.WHITE)
            .shadowColor(ShadowColor.none())
        builder.append(drawAt(boxX, FRAME_WIDTH + 1, frameComp))

        val (timerText, urgent) = CustomerOrderManager.formatOrderTimeRemaining(player.uniqueId, ord)
        val timerCol = when {
            urgent -> URGENT_COLOR
            isPrimary -> TITLE_COLOR
            else -> ORDER_SUB_COLOR
        }
        val timerChars = FontMetrics.parseStyled(timerText, defaultColor = timerCol, defaultBold = urgent)
        val timerW = FontMetrics.styledWidth(timerChars)
        val timerX = boxX + FRAME_WIDTH - 6 - timerW

        val maxNameW = (FRAME_WIDTH - 24 - timerW - 6).coerceAtLeast(42)
        val nameCol = if (isPrimary) ORDER_PRIMARY_COLOR else ORDER_SECONDARY_COLOR
        val headerChars = FontMetrics.truncateStyled(
            FontMetrics.parseStyled("#$orderRank ${ord.customerName}", defaultColor = nameCol, defaultBold = true),
            maxWidthPx = maxNameW
        )
        if (headerChars.isNotEmpty()) {
            builder.append(drawAt(boxX + 18, FontMetrics.styledWidth(headerChars), FontMetrics.toComponent(headerChars, spec.line0Font)))
        }
        if (timerChars.isNotEmpty()) {
            builder.append(drawAt(timerX, timerW, FontMetrics.toComponent(timerChars, spec.line0Font)))
        }

        val unitLbl = if (ord.isJar) "Jar" else "Bag"
        val cashStr = MoneyHook.formatCurrency(ord.askingPrice, DialogConfig.moneyHud.currencySymbol, false)
        val prodRaw = "${ord.quantity}x ${ord.productName} $unitLbl ($cashStr)"
        val prodChars = FontMetrics.truncateStyled(
            FontMetrics.parseStyled(prodRaw, defaultColor = ACTIVE_OBJ_COLOR),
            maxWidthPx = 128
        )
        if (prodChars.isNotEmpty()) {
            builder.append(drawAt(boxX + 8, FontMetrics.styledWidth(prodChars), FontMetrics.toComponent(prodChars, spec.line1Font)))
        }

        val spotShort = ord.meetupLabel.ifBlank { "Meetup" }
        val (line2Text, line2Col) = if (isPrimary) {
            buildPrimaryGpsLine(player, ord, spotShort)
        } else {
            when (ord.walkPhase) {
                MeetupWalkPhase.ARRIVED -> "Waiting @ $spotShort" to DONE_OBJ_COLOR
                MeetupWalkPhase.WALKING_TO_MEETUP -> "Walking -> $spotShort" to ORDER_PRIMARY_COLOR
                else -> {
                    val tStr = if (ord.targetMeetupTick >= 0L) DayPeriod.formatClock12(ord.targetMeetupTick) else (ord.scheduledPeriod?.displayName ?: "")
                    "$spotShort ($tStr)" to ORDER_SUB_COLOR
                }
            }
        }
        val line2Chars = FontMetrics.truncateStyled(
            FontMetrics.parseStyled(line2Text, defaultColor = line2Col),
            maxWidthPx = 128
        )
        if (line2Chars.isNotEmpty()) {
            builder.append(drawAt(boxX + 8, FontMetrics.styledWidth(line2Chars), FontMetrics.toComponent(line2Chars, spec.line2Font)))
        }

        return builder.build()
    }

    private fun buildPrimaryGpsLine(player: Player, ord: CustomerOrder, spotShort: String): Pair<String, TextColor> {
        val dest = ord.meetupLocation()
        if (dest == null || dest.world != player.world) {
            return "Meet @ $spotShort" to ORDER_PRIMARY_COLOR
        }

        val route = AerialMapManager.getActiveRoute(player.uniqueId)
        val (distM, arrow) = if (route != null && route.orderId.equals(ord.orderId, ignoreCase = true) && route.waypoints.isNotEmpty()) {
            val g = SmartGpsRouter.computeTurnGuidance(player.location, route.waypoints, route.currentIndex, dest)
            val a = when (g.instruction) {
                "Straight" -> "^"
                "Bear Right" -> "^>"
                "Turn Right" -> "->"
                "Bear Left" -> "<^"
                "Turn Left" -> "<-"
                else -> "v"
            }
            g.remainingTotal to a
        } else {
            directDistanceAndArrow(player.location, dest)
        }

        return when (ord.walkPhase) {
            MeetupWalkPhase.ARRIVED -> "GPS: $spotShort ${distM}m [$arrow]" to DONE_OBJ_COLOR
            MeetupWalkPhase.WALKING_TO_MEETUP -> "GPS: $spotShort ${distM}m [$arrow]" to ORDER_PRIMARY_COLOR
            else -> {
                val tStr = if (ord.targetMeetupTick >= 0L) DayPeriod.formatClock24(ord.targetMeetupTick) else ""
                "GPS ${distM}m [$arrow] @$tStr" to TITLE_COLOR
            }
        }
    }

    private fun directDistanceAndArrow(from: Location, to: Location): Pair<Int, String> {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val dist = sqrt(dx * dx + dz * dz).toInt().coerceAtLeast(1)
        val targetYaw = Math.toDegrees(atan2(-dx, dz))
        val rel = ((targetYaw - from.yaw.toDouble()) % 360.0 + 540.0) % 360.0 - 180.0
        val arrow = when {
            abs(rel) <= 25.0 -> "^"
            rel in 25.0..65.0 -> "^>"
            rel in 65.0..135.0 -> "->"
            rel in -65.0..-25.0 -> "<^"
            rel in -135.0..-65.0 -> "<-"
            else -> "v"
        }
        return dist to arrow
    }

    private fun drawAt(offsetX: Int, advanceWidth: Int, content: Component): Component {
        return Component.text()
            .append(FontMetrics.space(offsetX))
            .append(content)
            .append(FontMetrics.space(-(offsetX + advanceWidth)))
            .build()
    }
}
