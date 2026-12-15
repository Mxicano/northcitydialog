package com.northcity.dialog.session

import com.northcity.dialog.compat.PlatformHooks
import com.northcity.dialog.render.FontMetrics
import com.northcity.dialog.render.HudComposer
import com.northcity.dialog.render.StyledChar
import com.northcity.dialog.theme.DialogTheme
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Location
import org.bukkit.entity.Player

class DialogSession(
    val player: Player,
    val theme: DialogTheme,
    rawSpeakerName: String,
    rawText: String,
    rawOptions: List<String>,
    val origin: Location,
    private val onSelectOption: (Int) -> Unit,
    private val onAdvance: () -> Unit,
    private val onCancel: () -> Unit
) {
    private val isBedrock: Boolean = theme.bedrockFallback && PlatformHooks.isBedrockPlayer(player)

    val speakerPlain: String = PlatformHooks.resolvePlaceholders(player, rawSpeakerName).ifBlank { "NPC" }
    val resolvedText: String = PlatformHooks.resolvePlaceholders(player, rawText).ifBlank { "..." }
    val options: List<String> = rawOptions.map { PlatformHooks.resolvePlaceholders(player, it).ifBlank { "Continue" } }

    private val speakerChars: List<StyledChar> = FontMetrics.parseStyled(
        speakerPlain,
        defaultColor = theme.nameColor,
        defaultBold = true
    )
    private val lines: List<List<StyledChar>> = FontMetrics.wrapStyledLines(
        FontMetrics.parseStyled(resolvedText, defaultColor = theme.textColor),
        maxWidthPx = 228,
        maxLines = 3
    )
    private val totalChars: Int = lines.sumOf { it.size }.coerceAtLeast(1)

    var revealedChars: Int = 0
        private set
    var selectedOption: Int = 0
        private set
    var isFinished: Boolean = false
        private set

    private var tickCounter: Int = 0
    private var ticksSinceLastRender: Int = 0
    private var dirty: Boolean = true
    private var lastScrollTime: Long = 0L
    private var bedrockChatSent: Boolean = false

    val isTypingComplete: Boolean
        get() = revealedChars >= totalChars

    fun startDisplay() {
        if (isBedrock) {
            revealedChars = totalChars
            renderBedrock(sendChatHeader = true)
        } else {
            dirty = true
            renderJavaHud()
        }
    }

    fun tick() {
        if (isFinished || !player.isOnline) return

        if (player.world != origin.world ||
            player.location.distanceSquared(origin) > theme.maxRangeBlocks * theme.maxRangeBlocks
        ) {
            cancel()
            return
        }

        tickCounter++
        ticksSinceLastRender++

        if (isBedrock) {
            if (ticksSinceLastRender >= 18) {
                renderBedrock(sendChatHeader = false)
            }
            return
        }

        if (!isTypingComplete && tickCounter % theme.typingTicksPerChar == 0) {
            revealedChars = (revealedChars + 1).coerceAtMost(totalChars)
            dirty = true
            val currentChar = charAtGlobalIndex(revealedChars - 1)
            if (currentChar != null && currentChar != ' ') {
                playSound(theme.typingSound, pitch = 0.98f + (revealedChars % 4) * 0.04f)
            }
        }

        // ActionBar stays 100% opaque for 40 ticks; refreshing every 18 ticks keeps it rock-solid with zero fade
        if (dirty || ticksSinceLastRender >= 18) {
            renderJavaHud()
        }
    }

    fun handleConfirmOrSkip() {
        if (isFinished) return
        if (!isTypingComplete) {
            revealedChars = totalChars
            dirty = true
            renderJavaHud()
            return
        }

        playSound(theme.confirmSound, pitch = 1.0f)
        isFinished = true
        DialogManager.end(player.uniqueId, this, clearVisuals = true)

        if (options.isNotEmpty()) {
            onSelectOption(selectedOption)
        } else {
            onAdvance()
        }
    }

    fun handleScroll(delta: Int) {
        if (isFinished || !isTypingComplete || options.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastScrollTime < theme.scrollCooldownMs) return
        lastScrollTime = now

        val next = (selectedOption + delta).mod(options.size)
        if (next != selectedOption) {
            selectedOption = next
            playSound(theme.scrollSound, pitch = 1.1f)
            if (isBedrock) renderBedrock(sendChatHeader = false) else {
                dirty = true
                renderJavaHud()
            }
        }
    }

    fun handleDirectSlot(slotIndex: Int) {
        if (isFinished || !isTypingComplete || options.isEmpty()) return
        if (slotIndex in options.indices && slotIndex != selectedOption) {
            selectedOption = slotIndex
            playSound(theme.scrollSound, pitch = 1.1f)
            if (isBedrock) renderBedrock(sendChatHeader = false) else {
                dirty = true
                renderJavaHud()
            }
        }
    }

    fun cancel() {
        if (isFinished) return
        isFinished = true
        DialogManager.end(player.uniqueId, this, clearVisuals = true)
        onCancel()
    }

    fun forceRefresh() {
        if (isFinished || !player.isOnline || isBedrock) return
        renderJavaHud()
    }

    fun clearHud() {
        if (!isBedrock && com.northcity.dialog.config.DialogConfig.moneyHud.enabled) {
            player.sendActionBar(com.northcity.dialog.render.MoneyHudRenderer.composeFor(player))
        } else {
            player.sendActionBar(Component.empty())
        }
    }

    private fun renderJavaHud() {
        dirty = false
        ticksSinceLastRender = 0
        val dialogHud = HudComposer.compose(
            theme = theme,
            speakerChars = speakerChars,
            fullLines = lines,
            revealedChars = revealedChars,
            isTypingComplete = isTypingComplete,
            options = options,
            selectedIndex = selectedOption,
            showOptions = isTypingComplete && options.isNotEmpty()
        )
        val moneyHud = com.northcity.dialog.render.MoneyHudRenderer.composeFor(player)
        player.sendActionBar(Component.text().append(dialogHud).append(moneyHud).build())
    }

    private fun renderBedrock(sendChatHeader: Boolean) {
        ticksSinceLastRender = 0
        if (sendChatHeader && !bedrockChatSent) {
            bedrockChatSent = true
            player.sendMessage(
                Component.text("[$speakerPlain] ", theme.nameColor, TextDecoration.BOLD)
                    .append(Component.text(resolvedText, theme.textColor).decoration(TextDecoration.BOLD, false))
            )
        }
        val bar = if (options.isNotEmpty()) {
            val chosen = options[selectedOption]
            Component.text("▶ [${selectedOption + 1}/${options.size}] $chosen ", theme.selectedOptionColor, TextDecoration.BOLD)
                .append(Component.text("(Scroll/1-9 | F Confirm | Shift Exit)", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
        } else {
            Component.text("[$speakerPlain] ", theme.nameColor, TextDecoration.BOLD)
                .append(Component.text("Press [F] Next | [Shift] Exit", NamedTextColor.GRAY).decoration(TextDecoration.BOLD, false))
        }
        player.sendActionBar(bar)
    }

    private fun charAtGlobalIndex(globalIdx: Int): Char? {
        var idx = globalIdx
        for (line in lines) {
            if (idx < line.size) return line[idx].ch
            idx -= line.size
        }
        return null
    }

    private fun playSound(soundId: String, pitch: Float) {
        if (soundId.isBlank() || theme.soundVolume <= 0f) return
        runCatching {
            val sound = Sound.sound(Key.key(soundId), Sound.Source.MASTER, theme.soundVolume, pitch)
            player.playSound(sound, Sound.Emitter.self())
        }
    }
}
