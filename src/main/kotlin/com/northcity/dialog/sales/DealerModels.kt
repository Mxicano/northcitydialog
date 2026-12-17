package com.northcity.dialog.sales

import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import java.util.UUID

data class DealerDefinition(
    val id: String,
    val name: String,
    val subtitle: String,
    val introLine: String,
    val pitchLine: String,
    val signingFee: Double,
    val cutPercent: Double,
    val maxSlots: Int,
    val saleIntervalSeconds: Int,
    val accentColor: TextColor,
    val skin: String = ""
)

data class DealerStockSlot(
    val isJar: Boolean,
    val strain: StrainType,
    val rarity: ProductRarity,
    val mixed: Boolean,
    var amount: Int
)

data class PlayerDealerState(
    val dealerId: String,
    val playerUuid: UUID,
    var hired: Boolean = false,
    var pendingCash: Double = 0.0,
    var totalUnitsSold: Int = 0,
    var totalEarned: Double = 0.0,
    var lastSaleTickMs: Long = System.currentTimeMillis(),
    val stock: MutableList<DealerStockSlot> = mutableListOf(),
    val assignedCustomers: MutableList<String> = mutableListOf()
)

data class SpawnedDealerNpc(
    val entityUuid: UUID,
    val fancyKey: String,
    val dealerId: String,
    val displayName: String,
    val skin: String,
    val worldName: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    var holoUuid: UUID? = null
) {
    fun toLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x, y, z, yaw, 0f)
    }
}
