package com.northcity.dialog.theme

import net.kyori.adventure.text.format.TextColor

enum class FreezeMode {
    POSITION,
    SLOWNESS,
    NONE;

    companion object {
        fun parse(raw: String?): FreezeMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: POSITION
    }
}

data class DialogTheme(
    val id: String = "north_city",
    val boxGlyph: Char = '\uE001',
    val boxWidth: Int = 256,
    val fogGlyph: Char = '\uE000',
    val fogWidth: Int = 960,
    val showFog: Boolean = true,
    val showPortrait: Boolean = true,
    val showControlsHint: Boolean = true,
    val portraitFrameGlyph: Char = '\uE010',
    val portraitGlyph: Char = '\uE020',
    val portraitWidth: Int = 32,
    val answersBoxGlyph: Char = '\uE030',
    val answersBoxWidth: Int = 132,
    val cursorGlyphs: List<Char> = listOf('\uE040', '\uE041', '\uE042'),
    val cursorWidth: Int = 8,
    val highlightGlyphs: List<Char> = listOf('\uE050', '\uE051', '\uE052'),
    val highlightWidth: Int = 122,
    val nameColor: TextColor = TextColor.color(0xFCC860),
    val textColor: TextColor = TextColor.color(0xE8EEF5),
    val hintColor: TextColor = TextColor.color(0x8A98AE),
    val optionColor: TextColor = TextColor.color(0xA8B5C8),
    val selectedOptionColor: TextColor = TextColor.color(0xFFF3D1),
    val hintTyping: String = "<#FCC860>[F]</#FCC860> Skip   <#4E5B70>|</#4E5B70>   <#FCC860>[Shift]</#FCC860> Exit",
    val hintNext: String = "<#FCC860>[F]</#FCC860> Next   <#4E5B70>|</#4E5B70>   <#FCC860>[Shift]</#FCC860> Exit",
    val hintOptions: String = "<#FCC860>[Scroll]</#FCC860> Select  <#4E5B70>|</#4E5B70>  <#FCC860>[F]</#FCC860> Confirm  <#4E5B70>|</#4E5B70>  <#FCC860>[Shift]</#FCC860> Exit",
    val typingTicksPerChar: Int = 1,
    val maxRangeBlocks: Double = 4.0,
    val freezeMode: FreezeMode = FreezeMode.POSITION,
    val hideChat: Boolean = true,
    val allowSneakExit: Boolean = true,
    val scrollCooldownMs: Long = 110L,
    val bedrockFallback: Boolean = true,
    val typingSound: String = "luxtw:dialog.type",
    val scrollSound: String = "luxtw:dialog.scroll",
    val confirmSound: String = "luxtw:dialog.confirm",
    val soundVolume: Float = 0.65f,
) {
    companion object {
        val NORTH_CITY = DialogTheme()
    }
}
