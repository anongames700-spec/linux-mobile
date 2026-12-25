package org.linuxmobile.core.vnc

import android.view.KeyEvent

/**
 * Maps Android KeyEvent keyCodes and Unicode characters to X11 Keysyms
 * required by the RFB (VNC) KeyEvent message.
 */
object KeysymMap {

    // Special X11 keysyms
    const val XK_BACKSPACE = 0xFF08
    const val XK_TAB = 0xFF09
    const val XK_RETURN = 0xFF0D
    const val XK_ESCAPE = 0xFF1B
    const val XK_DELETE = 0xFFFF
    const val XK_HOME = 0xFF50
    const val XK_LEFT = 0xFF51
    const val XK_UP = 0xFF52
    const val XK_RIGHT = 0xFF53
    const val XK_DOWN = 0xFF54
    const val XK_PAGE_UP = 0xFF55
    const val XK_PAGE_DOWN = 0xFF56
    const val XK_END = 0xFF57
    const val XK_INSERT = 0xFF63
    const val XK_F1 = 0xFFBE
    const val XK_F2 = 0xFFBF
    const val XK_F3 = 0xFFC0
    const val XK_F4 = 0xFFC1
    const val XK_F5 = 0xFFC2
    const val XK_F6 = 0xFFC3
    const val XK_F7 = 0xFFC4
    const val XK_F8 = 0xFFC5
    const val XK_F9 = 0xFFC6
    const val XK_F10 = 0xFFC7
    const val XK_F11 = 0xFFC8
    const val XK_F12 = 0xFFC9
    const val XK_SHIFT_L = 0xFFE1
    const val XK_SHIFT_R = 0xFFE2
    const val XK_CONTROL_L = 0xFFE3
    const val XK_CONTROL_R = 0xFFE4
    const val XK_CAPS_LOCK = 0xFFE5
    const val XK_META_L = 0xFFE7
    const val XK_ALT_L = 0xFFE9
    const val XK_ALT_R = 0xFFEA
    const val XK_SUPER_L = 0xFFEB

    fun fromAndroidKeyEvent(event: KeyEvent): Int {
        when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> return XK_BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> return XK_DELETE
            KeyEvent.KEYCODE_TAB -> return XK_TAB
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> return XK_RETURN
            KeyEvent.KEYCODE_ESCAPE -> return XK_ESCAPE
            KeyEvent.KEYCODE_DPAD_LEFT -> return XK_LEFT
            KeyEvent.KEYCODE_DPAD_UP -> return XK_UP
            KeyEvent.KEYCODE_DPAD_RIGHT -> return XK_RIGHT
            KeyEvent.KEYCODE_DPAD_DOWN -> return XK_DOWN
            KeyEvent.KEYCODE_MOVE_HOME -> return XK_HOME
            KeyEvent.KEYCODE_MOVE_END -> return XK_END
            KeyEvent.KEYCODE_PAGE_UP -> return XK_PAGE_UP
            KeyEvent.KEYCODE_PAGE_DOWN -> return XK_PAGE_DOWN
            KeyEvent.KEYCODE_INSERT -> return XK_INSERT
            KeyEvent.KEYCODE_SHIFT_LEFT -> return XK_SHIFT_L
            KeyEvent.KEYCODE_SHIFT_RIGHT -> return XK_SHIFT_R
            KeyEvent.KEYCODE_CTRL_LEFT -> return XK_CONTROL_L
            KeyEvent.KEYCODE_CTRL_RIGHT -> return XK_CONTROL_R
            KeyEvent.KEYCODE_ALT_LEFT -> return XK_ALT_L
            KeyEvent.KEYCODE_ALT_RIGHT -> return XK_ALT_R
            KeyEvent.KEYCODE_META_LEFT -> return XK_SUPER_L
            KeyEvent.KEYCODE_CAPS_LOCK -> return XK_CAPS_LOCK
            KeyEvent.KEYCODE_F1 -> return XK_F1
            KeyEvent.KEYCODE_F2 -> return XK_F2
            KeyEvent.KEYCODE_F3 -> return XK_F3
            KeyEvent.KEYCODE_F4 -> return XK_F4
            KeyEvent.KEYCODE_F5 -> return XK_F5
            KeyEvent.KEYCODE_F6 -> return XK_F6
            KeyEvent.KEYCODE_F7 -> return XK_F7
            KeyEvent.KEYCODE_F8 -> return XK_F8
            KeyEvent.KEYCODE_F9 -> return XK_F9
            KeyEvent.KEYCODE_F10 -> return XK_F10
            KeyEvent.KEYCODE_F11 -> return XK_F11
            KeyEvent.KEYCODE_F12 -> return XK_F12
        }

        val unicode = event.unicodeChar
        if (unicode > 0) {
            return unicodeToKeysym(unicode)
        }
        return 0
    }

    fun unicodeToKeysym(codePoint: Int): Int {
        return when {
            codePoint in 0x20..0x7E -> codePoint
            codePoint in 0xA0..0xFF -> codePoint
            codePoint > 0xFF -> 0x01000000 or codePoint
            else -> 0
        }
    }
}
