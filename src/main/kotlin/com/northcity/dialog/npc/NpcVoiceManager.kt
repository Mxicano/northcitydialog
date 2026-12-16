package com.northcity.dialog.npc

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Location
import org.bukkit.entity.Player
import java.util.Random
import kotlin.math.abs

enum class NpcVoiceType(val soundKey: String) {
    COP("luxtw:npc.voice.cop"),
    HOMELESS("luxtw:npc.voice.homeless"),
    DEALER("luxtw:npc.voice.dealer"),
    DOCTOR("luxtw:npc.voice.doctor"),
    TECHNICIAN("luxtw:npc.voice.technician"),
    SHOPKEEPER("luxtw:npc.voice.shopkeeper"),
    SUPPLIER("luxtw:npc.voice.supplier"),
    CITIZEN_CALM("luxtw:npc.voice.citizen_calm"),
    CITIZEN_GRUFF("luxtw:npc.voice.citizen_gruff"),
    CITIZEN_BRIGHT("luxtw:npc.voice.citizen_bright"),
    VIP("luxtw:npc.voice.vip")
}

object NpcVoiceManager {
    private val rng = Random()

    fun voiceForJob(jobId: String?, seedKey: String): NpcVoiceType {
        return when (jobId?.trim()?.lowercase()) {
            "cop", "police" -> NpcVoiceType.COP
            "homeless", "beggar" -> NpcVoiceType.HOMELESS
            "dealer" -> NpcVoiceType.DEALER
            "doctor", "medic" -> NpcVoiceType.DOCTOR
            "technician", "tech" -> NpcVoiceType.TECHNICIAN
            "shopkeeper", "shop", "clerk" -> NpcVoiceType.SHOPKEEPER
            "supplier" -> NpcVoiceType.SUPPLIER
            "vip", "luxury" -> NpcVoiceType.VIP
            else -> {
                val bucket = abs(seedKey.lowercase().hashCode()) % 3
                when (bucket) {
                    0 -> NpcVoiceType.CITIZEN_CALM
                    1 -> NpcVoiceType.CITIZEN_GRUFF
                    else -> NpcVoiceType.CITIZEN_BRIGHT
                }
            }
        }
    }

    /**
     * Plays a random vocal clip from the NPC's distinct voice bank in sounds.json,
     * subtly individualized by a deterministic per-NPC pitch signature + natural talk variance.
     */
    fun speak(
        player: Player,
        voiceType: NpcVoiceType,
        npcUniqueSeed: String,
        origin: Location? = null,
        volume: Float = 0.85f
    ) {
        // Deterministic personal pitch fingerprint (-0.10 .. +0.10) so every individual NPC sounds distinct
        val hash = abs(npcUniqueSeed.lowercase().hashCode())
        val personalOffset = ((hash % 21) - 10) * 0.01f
        val talkJitter = (rng.nextFloat() * 0.08f) - 0.04f
        val finalPitch = (1.0f + personalOffset + talkJitter).coerceIn(0.62f, 1.55f)

        runCatching {
            val sound = Sound.sound(Key.key(voiceType.soundKey), Sound.Source.NEUTRAL, volume, finalPitch)
            if (origin != null && origin.world == player.world) {
                player.playSound(sound, origin.x, origin.y, origin.z)
            } else {
                player.playSound(sound, Sound.Emitter.self())
            }
        }
    }

    fun speakForJob(player: Player, jobId: String?, npcSeed: String, origin: Location? = null) {
        speak(player, voiceForJob(jobId, npcSeed), npcSeed, origin)
    }
}
