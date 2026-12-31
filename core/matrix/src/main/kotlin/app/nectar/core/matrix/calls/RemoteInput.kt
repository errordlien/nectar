package app.nectar.core.matrix.calls

/**
 * What someone you gave control of your screen does with it. Positions are
 * parts of the shared picture: 0,0 is its top left corner, 1,1 the bottom right.
 */
sealed interface RemoteInput {
    enum class Button { Left, Middle, Right }

    data class Move(val x: Double, val y: Double) : RemoteInput

    data class Press(val button: Button, val down: Boolean, val x: Double, val y: Double) : RemoteInput

    /** In Windows' units: 120 is one notch, up and right are positive. */
    data class Wheel(val x: Double, val y: Double, val across: Int, val up: Int) : RemoteInput

    /** A key that doesn't type anything, or is part of a shortcut: a Windows virtual key code. */
    data class Key(val key: Int, val extended: Boolean, val down: Boolean) : RemoteInput

    /** Typed text, whatever keyboard layout either side has. */
    data class Text(val text: String) : RemoteInput

    /** Lets go of every key and button still down. */
    data object LetGo : RemoteInput
}

/** Web key names (`KeyboardEvent.code` and `.key`) as Windows virtual key codes. */
internal object RemoteKeys {
    private class Key(val code: Int, val extended: Boolean = false)

    // No Windows key, Print Screen or media keys: they do nothing useful from afar.
    private val named: Map<String, Key> = buildMap {
        put("Backspace", Key(0x08))
        put("Tab", Key(0x09))
        put("Enter", Key(0x0D))
        put("NumpadEnter", Key(0x0D, extended = true))
        put("ShiftLeft", Key(0xA0))
        put("ShiftRight", Key(0xA1))
        put("ControlLeft", Key(0xA2))
        put("ControlRight", Key(0xA3, extended = true))
        put("AltLeft", Key(0xA4))
        put("AltRight", Key(0xA5, extended = true))
        put("CapsLock", Key(0x14))
        put("Escape", Key(0x1B))
        put("Space", Key(0x20))
        listOf("PageUp", "PageDown", "End", "Home", "ArrowLeft", "ArrowUp", "ArrowRight", "ArrowDown")
            .forEachIndexed { i, name -> put(name, Key(0x21 + i, extended = true)) }
        put("Insert", Key(0x2D, extended = true))
        put("Delete", Key(0x2E, extended = true))
        put("ContextMenu", Key(0x5D, extended = true))
        for (i in 0..9) put("Numpad$i", Key(0x60 + i))
        put("NumpadMultiply", Key(0x6A))
        put("NumpadAdd", Key(0x6B))
        put("NumpadSubtract", Key(0x6D))
        put("NumpadDecimal", Key(0x6E))
        put("NumpadDivide", Key(0x6F, extended = true))
        for (i in 1..12) put("F$i", Key(0x6F + i))
        for (i in 0..9) put("Digit$i", Key('0'.code + i))
        for (c in 'A'..'Z') put("Key$c", Key(c.code))
        // Where a US keyboard has them.
        put("Semicolon", Key(0xBA))
        put("Equal", Key(0xBB))
        put("Comma", Key(0xBC))
        put("Minus", Key(0xBD))
        put("Period", Key(0xBE))
        put("Slash", Key(0xBF))
        put("Backquote", Key(0xC0))
        put("BracketLeft", Key(0xDB))
        put("Backslash", Key(0xDC))
        put("BracketRight", Key(0xDD))
        put("Quote", Key(0xDE))
    }

    /**
     * @param code the key's place on the keyboard
     * @param key what it means there. Letters go by this, so Ctrl+Z is undo
     *   on a German keyboard too.
     */
    fun input(code: String, key: String, down: Boolean): RemoteInput.Key? {
        val letter = key.singleOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' }
        if (letter != null && code.startsWith("Key")) return RemoteInput.Key(letter.code, extended = false, down)
        return named[code]?.let { RemoteInput.Key(it.code, it.extended, down) }
    }
}
