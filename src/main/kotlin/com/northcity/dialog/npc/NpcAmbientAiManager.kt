package com.northcity.dialog.npc

import com.northcity.dialog.catalog.Schedule1Catalog
import com.northcity.dialog.compat.MoneyHook
import com.northcity.dialog.config.DialogConfig
import com.northcity.dialog.farming.FarmingItems
import com.northcity.dialog.phone.AerialMapManager
import com.northcity.dialog.phone.DayPeriod
import com.northcity.dialog.phone.SupplierManager
import com.northcity.dialog.police.PoliceWantedManager
import com.northcity.dialog.police.WantedPhase
import com.northcity.dialog.sales.DealerManager
import com.northcity.dialog.session.DialogManager
import com.northcity.dialog.session.DialogSession
import com.northcity.dialog.session.MoneyEffectManager
import com.northcity.dialog.shop.ShopManager
import com.northcity.dialog.steal.StealManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Villager
import org.bukkit.event.inventory.InventoryType
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2

object NpcAmbientAiManager {
    private val ACCENT = TextColor.color(0xFCC860)
    private val BLUE = TextColor.color(0x58C4F6)
    private val GREEN = TextColor.color(0x5BFF82)
    private val RED = TextColor.color(0xFF5E5E)

    private val ILLEGAL_VISIBLE_IDS = setOf("m1911", "revolver", "machete", "cocaine", "meth", "baby_blue", "biker_crank", "glass")

    // Per-(player, npc) proximity check cooldowns
    private val proximityCooldowns = ConcurrentHashMap<String, Long>()
    // Global per-player 15 real-minute cooldown after a homeless NPC actually begs/chases them!
    private val homelessGlobalCooldown = ConcurrentHashMap<UUID, Long>()
    private val contrabandAlertCooldown = ConcurrentHashMap<UUID, Long>()
    private val rng = Random()

    private lateinit var plugin: Plugin
    private var aiTask: BukkitTask? = null
    private var tickCounter: Int = 0

    @Volatile
    private var registered = false

    fun register(plugin: Plugin) {
        if (registered) return
        registered = true
        this.plugin = plugin

        aiTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            tickCounter++
            tickAmbientNpcBrains()
        }, 20L, 20L)
    }

    fun shutdown() {
        aiTask?.cancel()
        aiTask = null
        proximityCooldowns.clear()
        homelessGlobalCooldown.clear()
        contrabandAlertCooldown.clear()
        registered = false
    }

    private fun faceTowards(npc: LivingEntity, target: Location) {
        val loc = npc.location
        val dx = target.x - loc.x
        val dz = target.z - loc.z
        val yaw = (Math.toDegrees(atan2(-dx, dz))).toFloat()
        npc.setRotation(yaw, 0f)
    }

    private fun hasOpenCustomMenu(player: Player): Boolean {
        val topType = player.openInventory.topInventory.type
        return topType != InventoryType.CRAFTING && topType != InventoryType.PLAYER
    }

    private fun isHoldingVisibleIllegalItem(stack: ItemStack?): Boolean {
        if (stack == null || stack.type.isAir) return false
        if (FarmingItems.isPackagedProduct(stack)) return true
        val catId = stack.itemMeta?.persistentDataContainer
            ?.get(Schedule1Catalog.catalogIdKey, PersistentDataType.STRING)
            ?.lowercase()
        return catId != null && catId in ILLEGAL_VISIBLE_IDS
    }

    private fun tickAmbientNpcBrains() {
        val now = System.currentTimeMillis()
        if (tickCounter % 120 == 0) {
            proximityCooldowns.entries.removeIf { it.value < now }
            homelessGlobalCooldown.entries.removeIf { it.value < now }
            contrabandAlertCooldown.entries.removeIf { now - it.value > 60_000L }
        }

        val salesCfg = DialogConfig.sales

        for (player in Bukkit.getOnlinePlayers()) {
            if (player.isDead || !player.isOnline) continue
            if (AerialMapManager.isInAerialMap(player.uniqueId) || com.northcity.dialog.gameplay.IntroManager.isInIntro(player.uniqueId)) continue
            if (DialogManager.get(player.uniqueId) != null || StealManager.isStealing(player.uniqueId)) continue

            val holdingIllegal = isHoldingVisibleIllegalItem(player.inventory.itemInMainHand)
            val wantedPhase = PoliceWantedManager.getPhase(player.uniqueId)
            val period = DayPeriod.current(player.world.time)
            val inMenu = hasOpenCustomMenu(player)

            for (ent in player.getNearbyEntities(8.0, 4.0, 8.0)) {
                val npc = ent as? LivingEntity ?: continue
                if (npc is Player || npc.isDead) continue
                if (ShopManager.isShopNpc(npc) || DealerManager.isDealerNpc(npc)) continue
                if (SupplierManager.isMeetupSupplierNpc(npc)) continue
                if (com.northcity.dialog.phone.CustomerOrderManager.isOrderNpc(npc)) continue
                if (StealManager.isNpcBusy(npc.uniqueId)) continue

                val distSq = npc.location.distanceSquared(player.location)
                val jobId = NpcLifeManager.getJobId(npc)
                val npcName = npc.customName()?.let { PlainTextComponentSerializer.plainText().serialize(it) }
                    ?: NpcLifeManager.getProfileId(npc) ?: "Citizen"
                val cdKey = "${player.uniqueId}:${npc.uniqueId}"

                // 1. SMART POLICE AI: Spot visible weapons/contraband OR give realistic law-abiding advice!
                if (PoliceWantedManager.isCop(npc)) {
                    if (holdingIllegal && distSq <= 7.5 * 7.5 && npc.hasLineOfSight(player)) {
                        val lastAlert = contrabandAlertCooldown[player.uniqueId] ?: 0L
                        if (now - lastAlert >= 12_000L) {
                            contrabandAlertCooldown[player.uniqueId] = now
                            faceTowards(npc, player.location)
                            NpcVoiceManager.speak(player, NpcVoiceType.COP, npcName, npc.location)
                            if (wantedPhase == WantedPhase.NONE) {
                                player.sendMessage(
                                    Component.text("[$npcName] ", BLUE, TextDecoration.BOLD)
                                        .append(Component.text("Hey! Put that away right now — let me check what you're carrying!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                                )
                                PoliceWantedManager.triggerInvestigating(player)
                            } else if (wantedPhase == WantedPhase.INVESTIGATING) {
                                player.sendMessage(
                                    Component.text("[$npcName] ", RED, TextDecoration.BOLD)
                                        .append(Component.text("Hands up! Confirmed illegal item in plain sight — you're under arrest!", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                                )
                                PoliceWantedManager.setPhase(player, WantedPhase.UNDER_ARREST, announce = true)
                            }
                        }
                        continue
                    }

                    if (wantedPhase == WantedPhase.NONE && distSq <= 6.2 * 6.2) {
                        val until = proximityCooldowns[cdKey] ?: 0L
                        if (now >= until) {
                            proximityCooldowns[cdKey] = now + 75_000L
                            faceTowards(npc, player.location)
                            NpcVoiceManager.speak(player, NpcVoiceType.COP, npcName, npc.location)
                            val line = pickPoliceAdvice(period)
                            player.sendMessage(
                                Component.text("[$npcName] ", BLUE, TextDecoration.BOLD)
                                    .append(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                            )
                        }
                    }
                    continue
                }

                // 2. HOMELESS NPC AI: Low 15% probability per pass + strict 15 real-minute global cooldown!
                //    Never interrupts players who are Wanted, inside menus, or inside Aerial Map.
                if (jobId.equals("homeless", ignoreCase = true) && distSq <= 4.5 * 4.5 && !inMenu && wantedPhase == WantedPhase.NONE) {
                    val globalUntil = homelessGlobalCooldown[player.uniqueId] ?: 0L
                    if (now < globalUntil) continue

                    val passUntil = proximityCooldowns[cdKey] ?: 0L
                    if (now < passUntil) continue

                    // Prevent re-rolling every second while standing next to the same homeless NPC
                    proximityCooldowns[cdKey] = now + 35_000L

                    if (rng.nextDouble() < salesCfg.homelessBegChance) {
                        val cooldownMs = salesCfg.homelessBegCooldownMinutes.coerceAtLeast(1) * 60_000L
                        homelessGlobalCooldown[player.uniqueId] = now + cooldownMs
                        faceTowards(npc, player.location)
                        // Subtle realistic step toward the player if entity has AI enabled
                        if (npc.hasAI() && distSq > 2.2 * 2.2) {
                            val dir = player.location.toVector().subtract(npc.location.toVector()).setY(0.0)
                            if (dir.lengthSquared() > 0.01) {
                                npc.velocity = dir.normalize().multiply(0.24)
                            }
                        }
                        val askAmt = 1 + rng.nextInt(15) // Random $1 .. $15
                        openHomelessBegDialog(player, npc, npcName, askAmt)
                        break
                    }
                    continue
                }

                // 3. REALISTIC AMBIENT CITIZEN / DOCTOR / TECH REACTIONS (only occasionally within 4.2 blocks)
                if ((npc is Villager || NpcLifeManager.getProfileId(npc) != null) && distSq <= 4.2 * 4.2) {
                    val until = proximityCooldowns[cdKey] ?: 0L
                    if (now >= until && rng.nextInt(6) == 0) {
                        proximityCooldowns[cdKey] = now + 95_000L
                        faceTowards(npc, player.location)
                        NpcVoiceManager.speakForJob(player, jobId, npcName, npc.location)
                        val bark = pickAmbientBark(player, jobId, period, wantedPhase)
                        player.sendMessage(
                            Component.text("[$npcName] ", ACCENT, TextDecoration.BOLD)
                                .append(Component.text(bark, NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                        )
                    }
                }
            }
        }
    }

    /**
     * Opens an interactive Schedule 1 Dialogue when a Homeless NPC begs the player for $1-$15!
     */
    fun openHomelessBegDialog(player: Player, npc: LivingEntity, npcName: String, requestedAmount: Int? = null) {
        val ask = requestedAmount ?: (1 + rng.nextInt(15))
        val sym = DialogConfig.moneyHud.currencySymbol
        val pid = NpcLifeManager.getProfileId(npc)
        val period = DayPeriod.current(player.world.time)
        val plea = when (period) {
            DayPeriod.LATE_NIGHT, DayPeriod.EVENING ->
                "Hey friend... it's freezing out here tonight. Could you spare $sym$ask for a hot meal and shelter?"
            DayPeriod.MORNING ->
                "Morning stranger... haven't eaten since yesterday. Any chance you can spare $sym$ask?"
            else ->
                "Excuse me... times are hard on North City streets. Could you spare $sym$ask to help me out?"
        }

        NpcVoiceManager.speak(player, NpcVoiceType.HOMELESS, npcName, npc.location)
        val theme = DialogConfig.themeForSpeaker(npcName)
        val session = DialogSession(
            player = player,
            theme = theme,
            rawSpeakerName = npcName,
            rawText = plea,
            rawOptions = listOf("Give $sym$ask", "Sorry, I can't spare any cash"),
            origin = player.location.clone(),
            onSelectOption = { idx ->
                if (idx == 0) {
                    val vaultOn = MoneyHook.isVaultConnected()
                    if (vaultOn && !MoneyHook.hasEnough(player, ask.toDouble())) {
                        NpcVoiceManager.speak(player, NpcVoiceType.HOMELESS, npcName, npc.location)
                        player.sendMessage(
                            Component.text("[$npcName] ", ACCENT, TextDecoration.BOLD)
                                .append(Component.text("Looks like your pockets are empty too... stay safe out there.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                        )
                    } else {
                        if (vaultOn) {
                            MoneyEffectManager.withdrawCashWithEffect(player, ask.toDouble())
                            DialogManager.refreshPlayerNow(player)
                        }
                        if (pid != null) NpcLifeManager.addTrust(player.uniqueId, pid, 15)
                        NpcVoiceManager.speak(player, NpcVoiceType.HOMELESS, npcName, npc.location)
                        val stashes = SupplierManager.allStashes()
                        val bonusTip = if (stashes.isNotEmpty() && rng.nextDouble() < 0.45) {
                            val st = stashes[rng.nextInt(stashes.size)]
                            " Here's a tip — I saw runners dropping packages near '${st.label}' (X:${st.x}, Z:${st.z})."
                        } else {
                            " Bless you! I'll remember your kindness around North City."
                        }
                        player.sendMessage(
                            Component.text("[$npcName] ", GREEN, TextDecoration.BOLD)
                                .append(Component.text("Thank you so much for the $sym$ask!$bonusTip", NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false))
                        )
                    }
                } else {
                    NpcVoiceManager.speak(player, NpcVoiceType.HOMELESS, npcName, npc.location)
                    player.sendMessage(
                        Component.text("[$npcName] ", NamedTextColor.GRAY, TextDecoration.BOLD)
                            .append(Component.text("Alright... I understand. Take care anyway.", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
                    )
                }
            },
            onAdvance = {},
            onCancel = {}
        )
        DialogManager.start(session)
    }

    fun buildContextualDialogue(player: Player, profile: NpcProfile): String {
        val period = DayPeriod.current(player.world.time)
        val wanted = PoliceWantedManager.getPhase(player.uniqueId)
        val trust = NpcLifeManager.getTrust(player.uniqueId, profile.id)
        val raining = player.world.hasStorm()

        if (wanted != WantedPhase.NONE && profile.role != NpcRole.COP) {
            return "Keep moving! Police are crawling all over the block looking for you — don't drag me into this!"
        }

        return when (profile.jobId.lowercase()) {
            "cop" -> pickPoliceAdvice(period)
            "doctor" -> when {
                player.health < 14.0 -> "Whoa, you look hurt! Patch yourself up before you collapse — the ER is already swamped tonight."
                period == DayPeriod.LATE_NIGHT -> "Graveyard shift at North City Hospital never slows down. Stay safe out on the streets."
                else -> "Long shift at the clinic today. Take care of your health and watch your stamina out there."
            }
            "technician" -> when {
                raining -> "This rain is flooding the lower sewer tunnels again. Watch your step near the grates."
                period == DayPeriod.LATE_NIGHT || period == DayPeriod.EVENING -> "Night maintenance runs quiet down below. Nobody bothers you if you know which tunnels stay unlocked."
                else -> "Pipes and power lines keep North City running. Keep your head down and your gear dry."
            }
            "homeless" -> "Rough day on the curb... every dollar counts when you're sleeping under the overpass."
            "dealer" -> if (trust >= 30) {
                "Word travels fast — people are asking for top-shelf product. Keep the supply moving."
            } else {
                "Don't flash anything in front of the patrol cops. Keep it clean and discreet."
            }
            else -> when {
                raining -> "Terrible weather in North City today. Everybody's rushing indoors."
                period == DayPeriod.MORNING -> "Morning! Grabbing coffee before the downtown rush kicks in."
                period == DayPeriod.AFTERNOON -> "Busy afternoon on the avenue. Feels like half the city is out walking today."
                period == DayPeriod.EVENING -> "Evening already... shops are winding down and the patrols are doubling up."
                else -> "Pretty late to be wandering around, huh? Stay sharp — cops enforce curfew strictly out here."
            }
        }
    }

    private fun pickPoliceAdvice(period: DayPeriod): String {
        val pool = when (period) {
            DayPeriod.LATE_NIGHT, DayPeriod.EVENING -> listOf(
                "Evening, citizen. Curfew patrol is active — don't break the law on my watch.",
                "Keep your hands visible and stay out of dark alleys tonight. North City PD is patrolling.",
                "Friendly reminder: keep it legal after sundown, or you'll spend the night in a cell.",
                "Move along safely, citizen. We've had reports of street deals in this district."
            )
            else -> listOf(
                "Good day, citizen. Follow the law and keep North City safe.",
                "Stay out of trouble today. North City PD has zero tolerance for street contraband.",
                "Keep your nose clean and obey city ordinances — we're always watching.",
                "Everything peaceful on your end? Remember, breaking the law catches up fast here."
            )
        }
        return pool[rng.nextInt(pool.size)]
    }

    private fun pickAmbientBark(player: Player, jobId: String, period: DayPeriod, wanted: WantedPhase): String {
        if (wanted != WantedPhase.NONE) {
            return "Hey! Don't bring the cops over here!"
        }
        return when (jobId.lowercase()) {
            "doctor" -> if (player.health < 14.0) "You're looking rough — stop by the hospital if you need help!" else "Another busy shift at North City Medical."
            "technician" -> "Pressure's building in the downtown mains again..."
            else -> when (period) {
                DayPeriod.MORNING -> "Need a strong coffee to survive this morning."
                DayPeriod.AFTERNOON -> "Prices at Gas-Mart keep going up every week..."
                DayPeriod.EVENING -> "Heading home before the night shift cops roll out."
                DayPeriod.LATE_NIGHT -> "Quiet night... too quiet on this block."
            }
        }
    }
}
