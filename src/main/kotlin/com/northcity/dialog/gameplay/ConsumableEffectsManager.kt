package com.northcity.dialog.gameplay

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.farming.CustomItemKind
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.ProductCatalogManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Particle
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

object ConsumableEffectsManager : Listener {
    private val ACCENT = TextColor.color(0xFCC860)
    private val GREEN = TextColor.color(0x5BFF82)

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        Bukkit.getPluginManager().registerEvents(this, plugin)
    }

    fun shutdown() {
        if (registered) {
            HandlerList.unregisterAll(this)
            registered = false
        }
    }

    @EventHandler(priority = EventPriority.NORMAL)
    fun onConsumeRightClickAir(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_AIR) return
        val player = event.player
        // Require Sneak + Right-Click Air so players never accidentally consume products while trading/farming!
        if (!player.isSneaking) return
        if (AerialMapManager.isInAerialMap(player.uniqueId) || DialogManager.get(player.uniqueId) != null || StealManager.isStealing(player.uniqueId)) return

        val hand = player.inventory.itemInMainHand
        if (hand.type.isAir) return

        val kind = FarmingItems.getKind(hand)
        val effectsToApply = mutableListOf<String>()
        var itemTitle = "Product"

        when (kind) {
            CustomItemKind.BUD, CustomItemKind.BAGGIE -> {
                val strain = FarmingItems.getStrain(hand) ?: return
                itemTitle = hand.itemMeta?.displayName()?.let { PlainTextComponentSerializer.plainText().serialize(it) } ?: strain.displayName
                effectsToApply.add(strain.baseEffect)
                // Also extract any custom mix effect shown in lore ("Effect: Calming + Energizing")
                hand.itemMeta?.lore()?.forEach { line ->
                    val plain = PlainTextComponentSerializer.plainText().serialize(line)
                    if (plain.startsWith("Effect: ")) {
                        val after = plain.removePrefix("Effect: ").substringBefore("|").trim()
                        for (part in after.split("+")) {
                            val clean = part.trim()
                            if (clean.isNotEmpty() && clean !in effectsToApply) effectsToApply.add(clean)
                        }
                    }
                }
            }
            CustomItemKind.CRYSTAL_SHARD -> {
                itemTitle = "Crystal Product"
                effectsToApply.addAll(listOf("Energizing", "Athletic", "Bright-Eyed"))
            }
            CustomItemKind.POWDER_ROCK -> {
                itemTitle = "Refined Powder"
                effectsToApply.addAll(listOf("Energizing", "Tropic Thunder", "Thought-Provoking"))
            }
            else -> {
                val mixEff = Schedule1Catalog.getMixerEffect(hand) ?: return
                itemTitle = hand.itemMeta?.displayName()?.let { PlainTextComponentSerializer.plainText().serialize(it) } ?: "Drink"
                effectsToApply.add(mixEff)
            }
        }

        event.isCancelled = true
        if (player.gameMode != GameMode.CREATIVE) {
            if (hand.amount <= 1) player.inventory.setItemInMainHand(null) else hand.amount -= 1
        }

        for (eff in effectsToApply) {
            applySchedule1Effect(player, eff, durationTicks = 20 * 25)
        }

        runCatching {
            val s = Sound.sound(Key.key("minecraft:entity.generic.drink"), Sound.Source.PLAYERS, 0.8f, 1.1f)
            player.playSound(s, Sound.Emitter.self())
        }
        player.sendMessage(
            Component.text("[Consumed] ", GREEN, TextDecoration.BOLD)
                .append(Component.text("$itemTitle -> Effects: ", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                .append(Component.text(effectsToApply.joinToString(", "), ACCENT, TextDecoration.BOLD))
        )
    }

    fun applySchedule1Effect(player: Player, effectName: String, durationTicks: Int = 20 * 25) {
        val loc = player.eyeLocation
        val world = player.world
        when (effectName.trim().lowercase()) {
            "energizing" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SPEED, durationTicks, 1, false, true))
                world.spawnParticle(Particle.ELECTRIC_SPARK, loc, 14, 0.4, 0.4, 0.4, 0.05)
            }
            "athletic" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SPEED, durationTicks, 1, false, true))
                player.addPotionEffect(PotionEffect(PotionEffectType.JUMP_BOOST, durationTicks, 1, false, true))
                world.spawnParticle(Particle.CLOUD, loc, 12, 0.35, 0.25, 0.35, 0.04)
            }
            "calming" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.REGENERATION, durationTicks / 2, 0, false, true))
                world.spawnParticle(Particle.HAPPY_VILLAGER, loc, 12, 0.4, 0.4, 0.4)
            }
            "refreshing" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.HASTE, durationTicks, 0, false, true))
                player.addPotionEffect(PotionEffect(PotionEffectType.REGENERATION, durationTicks / 3, 0, false, true))
                world.spawnParticle(Particle.SPLASH, loc, 16, 0.4, 0.3, 0.4)
            }
            "sedating" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, durationTicks, 0, false, true))
                player.addPotionEffect(PotionEffect(PotionEffectType.RESISTANCE, durationTicks, 0, false, true))
                world.spawnParticle(Particle.DUST, loc, 14, 0.4, 0.4, 0.4, 0.0, Particle.DustOptions(Color.fromRGB(0xC87DFF), 1.4f))
            }
            "sneaky" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.INVISIBILITY, durationTicks, 0, false, false))
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, loc, 10, 0.3, 0.3, 0.3, 0.02)
            }
            "calorie-dense" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.ABSORPTION, durationTicks, 1, false, true))
                player.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, durationTicks / 2, 0, false, true))
            }
            "gingeritis" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.FIRE_RESISTANCE, durationTicks, 0, false, true))
                world.spawnParticle(Particle.FLAME, loc, 14, 0.4, 0.4, 0.4, 0.03)
            }
            "tropic thunder" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.STRENGTH, durationTicks, 0, false, true))
                world.spawnParticle(Particle.ELECTRIC_SPARK, loc, 20, 0.5, 0.5, 0.5, 0.08)
            }
            "balding" -> {
                world.spawnParticle(Particle.POOF, loc, 18, 0.35, 0.35, 0.35, 0.04)
            }
            "toxic" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.NAUSEA, 20 * 10, 0, false, true))
                world.spawnParticle(Particle.DUST, loc, 18, 0.45, 0.4, 0.45, 0.0, Particle.DustOptions(Color.fromRGB(0x65A30D), 1.6f))
            }
            "slippery" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SPEED, durationTicks, 2, false, true))
                world.spawnParticle(Particle.SNOWFLAKE, loc, 16, 0.4, 0.4, 0.4, 0.04)
            }
            "foggy" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.DARKNESS, 20 * 10, 0, false, true))
                world.spawnParticle(Particle.LARGE_SMOKE, loc, 16, 0.6, 0.4, 0.6, 0.02)
            }
            "spicy" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SPEED, durationTicks, 1, false, true))
                world.spawnParticle(Particle.FLAME, loc, 18, 0.4, 0.4, 0.4, 0.05)
            }
            "bright-eyed" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.NIGHT_VISION, durationTicks * 2, 0, false, true))
                player.addPotionEffect(PotionEffect(PotionEffectType.GLOWING, durationTicks, 0, false, true))
                world.spawnParticle(Particle.END_ROD, loc, 14, 0.4, 0.4, 0.4, 0.04)
            }
            "jennerising" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.GLOWING, durationTicks, 0, false, true))
                world.spawnParticle(Particle.HEART, loc, 10, 0.4, 0.4, 0.4)
            }
            "thought-provoking" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SLOW_FALLING, durationTicks, 0, false, true))
                player.addPotionEffect(PotionEffect(PotionEffectType.NIGHT_VISION, durationTicks, 0, false, true))
                world.spawnParticle(Particle.ENCHANT, loc, 22, 0.5, 0.5, 0.5, 0.3)
            }
            "long faced" -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.JUMP_BOOST, durationTicks, 2, false, true))
                world.spawnParticle(Particle.WITCH, loc, 14, 0.4, 0.4, 0.4)
            }
            else -> {
                player.addPotionEffect(PotionEffect(PotionEffectType.SPEED, durationTicks / 2, 0, false, true))
            }
        }
    }
}
