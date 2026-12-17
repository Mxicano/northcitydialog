package com.northcity.dialog.phone

import com.northcity.dialog.farming.ProductRarity
import com.northcity.dialog.farming.StrainType
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import java.util.UUID

enum class LivingStatus(
    val id: String,
    val displayName: String,
    val color: TextColor,
    val minBudget: Double,
    val maxBudget: Double,
    val prefersJar: Boolean,
    val preferredMinRarity: ProductRarity
) {
    LOW("low", "Low Income", TextColor.color(0x94A3B8), 40.0, 100.0, false, ProductRarity.POOR),
    MIDDLE("middle", "Middle Class", TextColor.color(0x4ADE80), 90.0, 210.0, false, ProductRarity.STANDARD),
    UPPER("upper", "Upper Class", TextColor.color(0x58C4F6), 190.0, 420.0, true, ProductRarity.PREMIUM),
    LUXURY("luxury", "Luxury VIP", TextColor.color(0xFACC15), 360.0, 820.0, true, ProductRarity.HEAVENLY);

    companion object {
        fun parse(raw: String?): LivingStatus {
            if (raw.isNullOrBlank()) return MIDDLE
            return entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) } ?: MIDDLE
        }
    }
}

data class CustomerProfile(
    val id: String,
    val name: String,
    val district: String,
    val status: LivingStatus,
    val favoriteStrain: StrainType,
    val preferredEffects: List<String> = emptyList(),
    val maxBudget: Double = status.maxBudget,
    val skin: String = "",
    val regionId: String = "",
    val lifeNpcId: String? = null,
    val allowedStrains: List<StrainType> = emptyList()
) {
    fun effectiveRegionId(): String =
        regionId.trim().lowercase().ifBlank {
            district.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        }
}

data class PlayerProductEntry(
    val productId: String,
    val displayName: String,
    val baseStrain: StrainType,
    val isCustomMix: Boolean,
    val mixerId: String? = null,
    val mixerName: String? = null,
    val mixerEffect: String? = null,
    val valueMultiplier: Double = 1.0,
    var listed: Boolean = false
) {
    fun recipeText(): String = if (isCustomMix && mixerName != null) {
        "${baseStrain.displayName} + $mixerName -> ${baseStrain.baseEffect} + ${mixerEffect ?: "Boost"}"
    } else {
        "Base Strain (Grow ${baseStrain.displayName} Seeds -> Effect: ${baseStrain.baseEffect})"
    }
}

enum class NotificationKind(val label: String, val color: TextColor) {
    CUSTOMER_ORDER("Customer Order", TextColor.color(0x5BFF82)),
    DEALER_OUT_OF_STOCK("Dealer Alert", TextColor.color(0xFF5E5E)),
    STASH_DROP("Dead Drop Ready", TextColor.color(0xFCC860)),
    SUPPLIER_MEETUP("Supplier Meetup", TextColor.color(0xC87DFF)),
    INFO("System Alert", TextColor.color(0x58C4F6))
}

data class PhoneNotification(
    val id: String,
    val kind: NotificationKind,
    val sender: String,
    val title: String,
    val body: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    var read: Boolean = false,
    val refId: String? = null
)

enum class OrderState {
    PENDING_SCHEDULE,
    SCHEDULED,
    COMPLETED,
    EXPIRED
}

enum class MeetupWalkPhase {
    WAITING_DEPART,
    WALKING_TO_MEETUP,
    ARRIVED,
    WALKING_BACK
}

data class CustomerOrder(
    val orderId: String,
    val playerUuid: UUID,
    val customerId: String,
    val customerName: String,
    val customerStatus: LivingStatus,
    val productId: String,
    val productName: String,
    val strain: StrainType,
    val isCustomMix: Boolean,
    val isJar: Boolean,
    val quantity: Int,
    val offerCash: Double,
    var askingPrice: Double = offerCash,
    val maxBudget: Double = customerStatus.maxBudget,
    val createdDay: Long,
    var scheduledPeriod: DayPeriod? = null,
    var targetMeetupTick: Long = -1L,
    var departAtTick: Long = -1L,
    var walkSpeedBpt: Double = 0.20,
    var walkPhase: MeetupWalkPhase = MeetupWalkPhase.WAITING_DEPART,
    var estimatedWalkSeconds: Int = 0,
    var estimatedDistanceBlocks: Double = 0.0,
    var meetupSpotId: String? = null,
    var meetupWorld: String = "",
    var meetupX: Double = 0.0,
    var meetupY: Double = 0.0,
    var meetupZ: Double = 0.0,
    var meetupLabel: String = "",
    var originX: Double = 0.0,
    var originY: Double = 0.0,
    var originZ: Double = 0.0,
    var walkStartedMs: Long = 0L,
    var totalPathLength: Double = 0.0,
    var state: OrderState = OrderState.PENDING_SCHEDULE,
    var spawnedEntityUuid: UUID? = null,
    var holoUuid: UUID? = null,
    var notifiedDeparted: Boolean = false,
    var notifiedArrival: Boolean = false
) {
    fun meetupLocation(): Location? {
        if (meetupWorld.isBlank()) return null
        val w = Bukkit.getWorld(meetupWorld) ?: return null
        return Location(w, meetupX, meetupY, meetupZ)
    }

    fun originLocation(): Location? {
        if (meetupWorld.isBlank()) return null
        val w = Bukkit.getWorld(meetupWorld) ?: return null
        return Location(w, originX, originY, originZ)
    }
}

data class DeadDropStash(
    val id: String,
    val label: String,
    val worldName: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val facing: String = "NORTH",
    val wallMounted: Boolean = false,
    var displayUuid: UUID? = null
) {
    fun blockLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x.toDouble(), y.toDouble(), z.toDouble())
    }
}

data class MeetupSpot(
    val id: String,
    val label: String,
    val worldName: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val regionId: String = ""
) {
    fun toLocation(): Location? {
        val w = Bukkit.getWorld(worldName) ?: return null
        return Location(w, x, y, z, yaw, 0f)
    }
}

data class MapPoi(
    val id: String,
    val label: String,
    val category: String,
    val worldName: String,
    val x: Double,
    val y: Double,
    val z: Double
)
