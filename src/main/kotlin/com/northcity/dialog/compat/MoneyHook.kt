package com.northcity.dialog.compat

import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import org.bukkit.entity.Player
import java.util.Locale
import kotlin.math.abs

object MoneyHook {
    @Volatile
    private var vaultEconomyProvider: Any? = null

    @Volatile
    private var vaultChecked: Boolean = false

    fun refreshHooks() {
        vaultChecked = false
        vaultEconomyProvider = null
        resolveVaultProvider()
    }

    fun isVaultConnected(): Boolean = resolveVaultProvider() != null

    fun isPlaceholderApiConnected(): Boolean =
        Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null

    private fun resolveVaultProvider(): Any? {
        if (vaultChecked) return vaultEconomyProvider
        vaultChecked = true
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) return null

        vaultEconomyProvider = runCatching {
            val econClass = Class.forName("net.milkbowl.vault.economy.Economy")
            val registration = Bukkit.getServicesManager().getRegistration(econClass)
            registration?.provider
        }.getOrNull()
        return vaultEconomyProvider
    }

    fun getFormattedBalance(
        player: Player,
        placeholder: String,
        useVaultFallback: Boolean,
        currencySymbol: String,
        compact: Boolean
    ): String {
        val numeric = resolveNumericBalance(player, placeholder, useVaultFallback)
        return formatCurrency(numeric, currencySymbol, compact)
    }

    fun resolveNumericBalance(player: Player, placeholder: String, useVaultFallback: Boolean): Double {
        if (placeholder.isNotBlank() && isPlaceholderApiConnected()) {
            val resolved = PlatformHooks.resolvePlaceholders(player, placeholder).trim()
            if (resolved.isNotEmpty() && !resolved.contains('%')) {
                parseNumber(resolved)?.let { return it }
            }
        }

        if (useVaultFallback) {
            val provider = resolveVaultProvider()
            if (provider != null) {
                val balance = runCatching {
                    val m = provider.javaClass.getMethod("getBalance", OfflinePlayer::class.java)
                    (m.invoke(provider, player) as? Number)?.toDouble()
                }.getOrNull()
                if (balance != null && !balance.isNaN() && !balance.isInfinite()) {
                    return balance
                }
            }
        }

        return 0.0
    }

    private fun parseNumber(raw: String): Double? {
        val clean = raw
            .replace(Regex("§[0-9a-fk-orA-FK-OR]"), "")
            .replace(Regex("<[^>]+>"), "")
            .replace(",", "")
            .replace("$", "")
            .trim()
        if (clean.isEmpty()) return null

        val last = clean.last().uppercaseChar()
        val multiplier = when (last) {
            'K' -> 1_000.0
            'M' -> 1_000_000.0
            'B' -> 1_000_000_000.0
            'T' -> 1_000_000_000_000.0
            else -> 1.0
        }
        val numPart = if (multiplier > 1.0) clean.dropLast(1).trim() else clean
        val value = numPart.toDoubleOrNull() ?: return null
        return if (value.isNaN() || value.isInfinite()) null else value * multiplier
    }

    fun formatCurrency(amount: Double, symbol: String, compact: Boolean): String {
        val safe = if (amount.isNaN() || amount.isInfinite()) 0.0 else amount
        val neg = safe < -0.005
        val absVal = abs(safe)
        val sign = if (neg) "-" else ""
        return "$sign$symbol${formatMagnitude(absVal, compact)}"
    }

    fun formatSignedDelta(delta: Double, symbol: String, compact: Boolean): String {
        val safe = if (delta.isNaN() || delta.isInfinite()) 0.0 else delta
        val sign = if (safe >= 0.0) "+" else "-"
        return "$sign$symbol${formatMagnitude(abs(safe), compact)}"
    }

    private fun formatMagnitude(absVal: Double, compact: Boolean): String {
        if (!compact || absVal < 1_000.0) {
            return absVal.toLong().toString()
        }

        val (divisor, suffix) = when {
            absVal >= 1_000_000_000_000.0 -> 1_000_000_000_000.0 to "T"
            absVal >= 1_000_000_000.0 -> 1_000_000_000.0 to "B"
            absVal >= 1_000_000.0 -> 1_000_000.0 to "M"
            else -> 1_000.0 to "K"
        }

        val scaled = absVal / divisor
        val formatted = if (scaled >= 100.0) {
            String.format(Locale.US, "%.0f", scaled)
        } else {
            val s = String.format(Locale.US, "%.1f", scaled)
            if (s.endsWith(".0")) s.dropLast(2) else s
        }
        return "$formatted$suffix"
    }

    fun deposit(player: Player, amount: Double): Boolean {
        if (amount <= 0.0) return false
        val provider = resolveVaultProvider() ?: return false
        return runCatching {
            val m = provider.javaClass.getMethod("depositPlayer", OfflinePlayer::class.java, Double::class.javaPrimitiveType)
            m.invoke(provider, player, amount)
            true
        }.getOrDefault(false)
    }

    fun hasEnough(player: Player, amount: Double): Boolean {
        if (amount <= 0.0) return true
        val provider = resolveVaultProvider() ?: return false
        return runCatching {
            val m = provider.javaClass.getMethod("getBalance", OfflinePlayer::class.java)
            val bal = (m.invoke(provider, player) as? Number)?.toDouble() ?: 0.0
            bal + 0.0001 >= amount
        }.getOrDefault(false)
    }

    fun withdraw(player: Player, amount: Double): Boolean {
        if (amount <= 0.0) return true
        val provider = resolveVaultProvider() ?: return false
        if (!hasEnough(player, amount)) return false
        return runCatching {
            val m = provider.javaClass.getMethod("withdrawPlayer", OfflinePlayer::class.java, Double::class.javaPrimitiveType)
            m.invoke(provider, player, amount)
            true
        }.getOrDefault(false)
    }
}
