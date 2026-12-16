package com.northcity.dialog.session

import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.config.DialogConfig
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class MoneySlot {
    CASH,
    BANK
}

data class MoneyFloatEffect(
    val slot: MoneySlot,
    val delta: Double,
    val formattedText: String,
    var ageTicks: Int = 0
) {
    val isGain: Boolean get() = delta >= 0.0

    fun currentFrame(ticksPerFrame: Int): Int = ageTicks / ticksPerFrame.coerceAtLeast(1)

    fun isExpired(ticksPerFrame: Int, totalFrames: Int = TOTAL_FRAMES): Boolean =
        currentFrame(ticksPerFrame) >= totalFrames

    companion object {
        const val TOTAL_FRAMES = 8
    }
}

private data class BalanceSnapshot(
    var lastCash: Double,
    var lastBank: Double
)

object MoneyEffectManager {
    private val snapshots = ConcurrentHashMap<UUID, BalanceSnapshot>()
    private val activeEffects = ConcurrentHashMap<UUID, MutableList<MoneyFloatEffect>>()
    private var pollTickCounter: Int = 0

    fun seedPlayer(player: Player) {
        val cfg = DialogConfig.moneyHud
        if (!cfg.enabled) return
        val cash = if (cfg.cashEnabled) {
            MoneyHook.resolveNumericBalance(player, cfg.cashPlaceholder, cfg.cashUseVaultFallback)
        } else 0.0
        val bank = if (cfg.bankEnabled) {
            MoneyHook.resolveNumericBalance(player, cfg.bankPlaceholder, cfg.bankUseVaultFallback)
        } else 0.0
        snapshots[player.uniqueId] = BalanceSnapshot(cash, bank)
    }

    fun removePlayer(uuid: UUID) {
        snapshots.remove(uuid)
        activeEffects.remove(uuid)
    }

    fun clearAll() {
        snapshots.clear()
        activeEffects.clear()
        pollTickCounter = 0
    }

    fun getEffects(uuid: UUID): List<MoneyFloatEffect> =
        activeEffects[uuid]?.toList() ?: emptyList()

    fun hasActiveEffects(uuid: UUID): Boolean =
        !activeEffects[uuid].isNullOrEmpty()

    /**
     * Triggers a rising & fading Schedule 1 delta popup (+$300 / -$50) over Cash or Bank.
     * Can be triggered automatically by Vault polling OR manually via /ncdialog moneyfx.
     */
    fun withdrawCashWithEffect(player: Player, amount: Double): Boolean {
        if (amount <= 0.0) return true
        val ok = MoneyHook.withdraw(player, amount)
        if (!ok) return false
        val snap = snapshots[player.uniqueId]
        if (snap != null) {
            snap.lastCash = (snap.lastCash - amount).coerceAtLeast(0.0)
        } else {
            seedPlayer(player)
        }
        triggerEffect(player, MoneySlot.CASH, -amount)
        return true
    }

    fun depositCashWithEffect(player: Player, amount: Double) {
        if (amount <= 0.0) return
        val deposited = MoneyHook.deposit(player, amount)
        if (deposited) {
            val snap = snapshots[player.uniqueId]
            if (snap != null) {
                snap.lastCash += amount
            } else {
                seedPlayer(player)
            }
        }
        triggerEffect(player, MoneySlot.CASH, amount)
    }

    fun triggerEffect(player: Player, slot: MoneySlot, delta: Double) {
        val cfg = DialogConfig.moneyHud
        if (!cfg.enabled || !cfg.effectsEnabled) return
        if (abs(delta) < 0.01) return
        if (DialogConfig.baseTheme.bedrockFallback && PlatformHooks.isBedrockPlayer(player)) return

        val label = MoneyHook.formatSignedDelta(delta, cfg.currencySymbol, cfg.compactFormat)
        val list = activeEffects.computeIfAbsent(player.uniqueId) { mutableListOf() }

        // If a brand-new popup on the same slot already spawned within the last 3 ticks, merge amounts cleanly
        val recentSame = list.lastOrNull { it.slot == slot && it.ageTicks <= 3 }
        if (recentSame != null) {
            val combined = recentSame.delta + delta
            list.remove(recentSame)
            if (abs(combined) >= 0.01) {
                val mergedLabel = MoneyHook.formatSignedDelta(combined, cfg.currencySymbol, cfg.compactFormat)
                list.add(MoneyFloatEffect(slot, combined, mergedLabel, ageTicks = 0))
            }
        } else {
            // Keep at most 2 concurrent popups per slot to keep screen ultra-clean
            val sameSlot = list.filter { it.slot == slot }
            if (sameSlot.size >= 2) {
                list.remove(sameSlot.first())
            }
            list.add(MoneyFloatEffect(slot, delta, label, ageTicks = 0))
        }

        // Play subtle gain/loss sound if configured
        val soundId = if (delta >= 0.0) cfg.gainSound else cfg.lossSound
        val pitch = if (delta >= 0.0) 1.45f else 0.78f
        if (soundId.isNotBlank() && cfg.effectSoundVolume > 0f) {
            runCatching {
                val s = Sound.sound(Key.key(soundId), Sound.Source.MASTER, cfg.effectSoundVolume, pitch)
                player.playSound(s, Sound.Emitter.self())
            }
        }
    }

    /**
     * Called every server tick from DialogManager.
     * Returns the set of player UUIDs whose HUD needs an immediate ActionBar refresh this tick.
     */
    fun tickAndPoll(): Set<UUID> {
        val cfg = DialogConfig.moneyHud
        if (!cfg.enabled || !cfg.effectsEnabled) return emptySet()

        val dirtyPlayers = mutableSetOf<UUID>()

        // 1. Poll Vault / PlaceholderAPI balances periodically to auto-detect purchases & income
        pollTickCounter++
        if (pollTickCounter >= cfg.pollIntervalTicks) {
            pollTickCounter = 0
            for (player in Bukkit.getOnlinePlayers()) {
                if (DialogConfig.baseTheme.bedrockFallback && PlatformHooks.isBedrockPlayer(player)) continue
                val uuid = player.uniqueId
                val snap = snapshots[uuid]
                val cashNow = if (cfg.cashEnabled) {
                    MoneyHook.resolveNumericBalance(player, cfg.cashPlaceholder, cfg.cashUseVaultFallback)
                } else 0.0
                val bankNow = if (cfg.bankEnabled) {
                    MoneyHook.resolveNumericBalance(player, cfg.bankPlaceholder, cfg.bankUseVaultFallback)
                } else 0.0

                if (snap == null) {
                    snapshots[uuid] = BalanceSnapshot(cashNow, bankNow)
                    continue
                }

                val cashDelta = cashNow - snap.lastCash
                if (cfg.cashEnabled && abs(cashDelta) >= 0.01) {
                    snap.lastCash = cashNow
                    triggerEffect(player, MoneySlot.CASH, cashDelta)
                    dirtyPlayers.add(uuid)
                }

                val bankDelta = bankNow - snap.lastBank
                if (cfg.bankEnabled && abs(bankDelta) >= 0.01) {
                    snap.lastBank = bankNow
                    triggerEffect(player, MoneySlot.BANK, bankDelta)
                    dirtyPlayers.add(uuid)
                }
            }
        }

        // 2. Advance active floating animations and mark players dirty whenever a frame transitions or expires
        val tpf = cfg.ticksPerFrame.coerceAtLeast(1)
        val iter = activeEffects.entries.iterator()
        while (iter.hasNext()) {
            val (uuid, list) = iter.next()
            var changed = false
            val fxIter = list.iterator()
            while (fxIter.hasNext()) {
                val fx = fxIter.next()
                val prevFrame = fx.currentFrame(tpf)
                fx.ageTicks++
                val nextFrame = fx.currentFrame(tpf)
                if (fx.isExpired(tpf)) {
                    fxIter.remove()
                    changed = true
                } else if (nextFrame != prevFrame || fx.ageTicks == 1) {
                    changed = true
                }
            }
            if (list.isEmpty()) {
                iter.remove()
            }
            if (changed) {
                dirtyPlayers.add(uuid)
            }
        }

        return dirtyPlayers
    }
}
