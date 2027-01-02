package com.aioos.app.vm

import android.view.KeyEvent

/**
 * Maps Android KeyEvents and characters to X11 KeySyms for QEMU VNC (RFB KeyEvent).
 */
object VncKeySyms {
    const val BACKSPACE = 0xFF08
    const val TAB = 0xFF09
    const val RETURN = 0xFF0D
    const val ESCAPE = 0xFF1B
    const val INSERT = 0xFF63
    const val DELETE = 0xFFFF

    const val HOME = 0xFF50
    const val LEFT = 0xFF51
    const val UP = 0xFF52
    const val RIGHT = 0xFF53
    const val DOWN = 0xFF54
    const val PAGE_UP = 0xFF55
    const val PAGE_DOWN = 0xFF56
    const val END = 0xFF57

    const val F1 = 0xFFBE
    const val F2 = 0xFFBF
    const val F3 = 0xFFC0
    const val F4 = 0xFFC1
    const val F5 = 0xFFC2
    const val F6 = 0xFFC3
    const val F7 = 0xFFC4
    const val F8 = 0xFFC5
    const val F9 = 0xFFC6
    const val F10 = 0xFFC7
    const val F11 = 0xFFC8
    const val F12 = 0xFFC9

    const val SHIFT_L = 0xFFE1
    const val SHIFT_R = 0xFFE2
    const val CTRL_L = 0xFFE3
    const val CTRL_R = 0xFFE4
    const val CAPS_LOCK = 0xFFE5
    const val ALT_L = 0xFFE9
    const val ALT_R = 0xFFEA
    const val SUPER_L = 0xFFEB // Windows key
    const val PRINT_SCREEN = 0xFF61
    const val MENU = 0xFF67
    const val NUM_LOCK = 0xFF7F

    const val KP_ENTER = 0xFF8D
    const val KP_MULTIPLY = 0xFFAA
    const val KP_ADD = 0xFFAB
    const val KP_SUBTRACT = 0xFFAD
    const val KP_DECIMAL = 0xFFAE
    const val KP_DIVIDE = 0xFFAF
    const val KP_0 = 0xFFB0
    const val KP_1 = 0xFFB1
    const val KP_2 = 0xFFB2
    const val KP_3 = 0xFFB3
    const val KP_4 = 0xFFB4
    const val KP_5 = 0xFFB5
    const val KP_6 = 0xFFB6
    const val KP_7 = 0xFFB7
    const val KP_8 = 0xFFB8
    const val KP_9 = 0xFFB9

    fun fromChar(ch: Char): Int? {
        val code = ch.code
        return when {
            ch == '\n' || ch == '\r' -> RETURN
            ch == '\t' -> TAB
            code in 0x20..0x7E -> code
            else -> null
        }
    }

    fun fromAndroidKeyCode(keyCode: Int, unicodeChar: Int = 0): Int? {
        return when (keyCode) {
            KeyEvent.KEYCODE_DEL -> BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> DELETE
            KeyEvent.KEYCODE_TAB -> TAB
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> RETURN
            KeyEvent.KEYCODE_ESCAPE -> ESCAPE
            KeyEvent.KEYCODE_INSERT -> INSERT
            KeyEvent.KEYCODE_MOVE_HOME -> HOME
            KeyEvent.KEYCODE_MOVE_END -> END
            KeyEvent.KEYCODE_PAGE_UP -> PAGE_UP
            KeyEvent.KEYCODE_PAGE_DOWN -> PAGE_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_SHIFT_LEFT -> SHIFT_L
            KeyEvent.KEYCODE_SHIFT_RIGHT -> SHIFT_R
            KeyEvent.KEYCODE_CTRL_LEFT -> CTRL_L
            KeyEvent.KEYCODE_CTRL_RIGHT -> CTRL_R
            KeyEvent.KEYCODE_ALT_LEFT -> ALT_L
            KeyEvent.KEYCODE_ALT_RIGHT -> ALT_R
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> SUPER_L
            KeyEvent.KEYCODE_F1 -> F1
            KeyEvent.KEYCODE_F2 -> F2
            KeyEvent.KEYCODE_F3 -> F3
            KeyEvent.KEYCODE_F4 -> F4
            KeyEvent.KEYCODE_F5 -> F5
            KeyEvent.KEYCODE_F6 -> F6
            KeyEvent.KEYCODE_F7 -> F7
            KeyEvent.KEYCODE_F8 -> F8
            KeyEvent.KEYCODE_F9 -> F9
            KeyEvent.KEYCODE_F10 -> F10
            KeyEvent.KEYCODE_F11 -> F11
            KeyEvent.KEYCODE_F12 -> F12
            else -> if (unicodeChar in 0x20..0x7E) unicodeChar else null
        }
    }
}
