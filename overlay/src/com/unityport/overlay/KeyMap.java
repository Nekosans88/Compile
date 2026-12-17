package com.unityport.overlay;

import android.view.KeyEvent;

/** Traduce nombres de ejes/teclas de Unity a KeyEvents de Android (Unity los lee como teclado). */
final class KeyMap {
    static final String[] NAMES = {
        "Fire1", "Fire2", "Fire3", "Jump", "Submit", "Cancel",
        "Up", "Down", "Left", "Right",
        "W", "A", "S", "D", "E", "Q", "R", "F", "Z", "X", "C", "V",
        "Space", "Enter", "Esc", "Shift", "Ctrl", "Alt", "Tab",
        "1", "2", "3", "4"
    };

    static int code(String k) {
        switch (k) {
            case "Fire1": case "Ctrl": return KeyEvent.KEYCODE_CTRL_LEFT;
            case "Fire2": case "Alt": return KeyEvent.KEYCODE_ALT_LEFT;
            case "Fire3": case "Shift": return KeyEvent.KEYCODE_SHIFT_LEFT;
            case "Jump": case "Space": return KeyEvent.KEYCODE_SPACE;
            case "Submit": case "Enter": return KeyEvent.KEYCODE_ENTER;
            case "Cancel": case "Esc": return KeyEvent.KEYCODE_ESCAPE;
            case "Up": return KeyEvent.KEYCODE_DPAD_UP;
            case "Down": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "Left": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "Right": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "Tab": return KeyEvent.KEYCODE_TAB;
            default:
        }
        if (k.length() == 1) {
            char c = Character.toUpperCase(k.charAt(0));
            if (c >= 'A' && c <= 'Z') return KeyEvent.KEYCODE_A + (c - 'A');
            if (c >= '0' && c <= '9') return KeyEvent.KEYCODE_0 + (c - '0');
        }
        return KeyEvent.KEYCODE_UNKNOWN;
    }

    static String shortLabel(String key) {
        switch (key) {
            case "Up": return "\u25B2";
            case "Down": return "\u25BC";
            case "Left": return "\u25C0";
            case "Right": return "\u25B6";
            default: return key.length() <= 3 ? key : key.substring(0, 3);
        }
    }
}
