package com.northcity.dialog.shop

import com.northcity.dialog.progression.StreetRank
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import java.util.UUID

data class ShopItemEntry(
    val catalogId: String,
    val price: Double,
    val stackable: Boolean = true,
    val note: String? = null,
    val requiredRank: StreetRank? = null
)

data class ShopDefinition(
    val id: String,
    val title: String,
    val defaultNpcName: String,
    val subtitle: String,
    val accentColor: TextColor,
    val skin: String = "",
    val items: List<ShopItemEntry>
)

data class SpawnedShopNpc(
    val entityUuid: UUID,
    val fancyKey: String,
    val shopId: String,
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
