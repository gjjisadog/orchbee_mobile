package com.orchbee.mobile.input

import com.orchbee.mobile.protocol.Key

sealed interface Stroke
data class Characters(val value: String) : Stroke
data class Fixed(val key: Key) : Stroke

class HardwareKeyRouter {
    var ctrl = false
        private set
    var alt = false
        private set
    fun toggleCtrl() { ctrl = !ctrl }
    fun toggleAlt() { alt = !alt }
    fun clear() { ctrl = false; alt = false }

    fun route(stroke: Stroke, controlling: Boolean, down: Boolean = true, consumed: Boolean = false,
              physicalCtrl: Boolean = false, physicalAlt: Boolean = false): Stroke? {
        if (!down || consumed || !controlling) return null
        val c = ctrl || physicalCtrl
        val a = alt || physicalAlt
        clear()
        if (stroke is Fixed && !a && !c) return stroke
        val raw = when (stroke) {
            is Characters -> stroke.value
            is Fixed -> when (stroke.key) {
                Key.esc -> "\u001b"
                Key.tab -> "\t"
                Key.enter -> "\r"
                Key.ctrlC -> "\u0003"
                else -> {
                    val code = when (stroke.key) {
                        Key.up -> "A"
                        Key.down -> "B"
                        Key.right -> "C"
                        else -> "D"
                    }
                    return Characters("\u001b[1;${1 + (if (c) 4 else 0) + (if (a) 2 else 0)}$code")
                }
            }
        }
        val letter = raw.singleOrNull()?.uppercaseChar()
        val text = if (c && letter != null && letter in 'A'..'Z') (letter - '@').toChar().toString() else raw
        return Characters(if (a) "\u001b$text" else text)
    }
}
