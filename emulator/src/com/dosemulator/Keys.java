package com.dosemulator;

import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DOS key table: id -> label, group and libretro key code (RETROK_*).
 * Negative codes are not keys: -1/-2 mouse buttons, <= -10 save-state actions handled by the player.
 * The ids match the old web app's layouts, so control layouts use the same JSON format.
 */
public final class Keys {
    public static final class Key {
        public final String id, label, group;
        public final int code;
        Key(String id, String label, int code, String group) { this.id = id; this.label = label; this.code = code; this.group = group; }
    }

    public static final int MOUSE_LEFT = -1, MOUSE_RIGHT = -2;
    public static final int STATE_SAVE = -10, STATE_LOAD = -11, SLOT_NEXT = -12, SLOT_PREV = -13;
    /** Slot N is -20 - N. */
    public static final int SLOT_BASE = -20;

    public static final Map<String, Key> ALL = new LinkedHashMap<>();

    private static void add(String id, String label, int code, String group) { ALL.put(id, new Key(id, label, code, group)); }

    static {
        add("Up", "↑", 273, "Arrows");
        add("Down", "↓", 274, "Arrows");
        add("Left", "←", 276, "Arrows");
        add("Right", "→", 275, "Arrows");
        add("Space", "Space", 32, "Common");
        add("Enter", "Enter", 13, "Common");
        add("Esc", "Esc", 27, "Common");
        add("Ctrl", "Ctrl", 306, "Common");
        add("Alt", "Alt", 308, "Common");
        add("Shift", "Shift", 304, "Common");
        add("Tab", "Tab", 9, "Common");
        add("Backspace", "⌫", 8, "Common");
        for (char c = 'A'; c <= 'Z'; c++) add(String.valueOf(c), String.valueOf(c), 'a' + (c - 'A'), "Letters");
        for (int d = 0; d <= 9; d++) add("D" + d, String.valueOf(d), '0' + d, "Digits");
        for (int f = 1; f <= 12; f++) add("F" + f, "F" + f, 281 + f, "Function");
        add("Insert", "Ins", 277, "Navigation");
        add("Delete", "Del", 127, "Navigation");
        add("Home", "Home", 278, "Navigation");
        add("End", "End", 279, "Navigation");
        add("PageUp", "PgUp", 280, "Navigation");
        add("PageDown", "PgDn", 281, "Navigation");
        add("CapsLock", "Caps", 301, "Other");
        add("NumLock", "NumLk", 300, "Other");
        add("ScrollLock", "ScrLk", 302, "Other");
        add("Pause", "Pause", 19, "Other");
        add("Backquote", "`", 96, "Symbols");
        add("Minus", "-", 45, "Symbols");
        add("Equal", "=", 61, "Symbols");
        add("BracketLeft", "[", 91, "Symbols");
        add("BracketRight", "]", 93, "Symbols");
        add("Backslash", "\\", 92, "Symbols");
        add("Semicolon", ";", 59, "Symbols");
        add("Quote", "'", 39, "Symbols");
        add("Comma", ",", 44, "Symbols");
        add("Period", ".", 46, "Symbols");
        add("Slash", "/", 47, "Symbols");
        for (int n = 0; n <= 9; n++) add("Num" + n, "Num " + n, 256 + n, "Numpad");
        add("NumAdd", "Num +", 270, "Numpad");
        add("NumSub", "Num -", 269, "Numpad");
        add("NumMul", "Num *", 268, "Numpad");
        add("NumDiv", "Num /", 267, "Numpad");
        add("NumDot", "Num .", 266, "Numpad");
        add("NumEnter", "Num Enter", 271, "Numpad");
        add("MouseLeft", "L-Click", MOUSE_LEFT, "Mouse");
        add("MouseRight", "R-Click", MOUSE_RIGHT, "Mouse");
        add("StateSave", "Save", STATE_SAVE, "Save states");
        add("StateLoad", "Load", STATE_LOAD, "Save states");
        add("SlotNext", "Slot ▶", SLOT_NEXT, "Save states");
        add("SlotPrev", "◀ Slot", SLOT_PREV, "Save states");
        for (int n = 1; n <= 10; n++) add("Slot" + n, "Slot " + n, SLOT_BASE - n, "Save states");
    }

    public static Key get(String id) { return id == null ? null : ALL.get(id); }

    public static String label(String id) {
        Key k = get(id);
        return k == null ? String.valueOf(id) : k.label;
    }

    /** D-pad schemes: name, up, down, left, right. */
    public static final String[][] DPAD_SCHEMES = {
            {"arrows", "Arrow keys", "Up", "Down", "Left", "Right"},
            {"wasd", "W A S D", "W", "S", "A", "D"},
            {"numpad", "Numpad 8/2/4/6", "Num8", "Num2", "Num4", "Num6"},
            {"ijkl", "I J K L", "I", "K", "J", "L"},
            {"qaop", "Q A O P", "Q", "A", "O", "P"},
    };

    public static String[] scheme(String id) {
        for (String[] s : DPAD_SCHEMES) if (s[0].equals(id)) return s;
        return DPAD_SCHEMES[0];
    }

    /** Display strings for a key picker, with the matching ids. */
    public static List<String[]> pickerEntries() {
        List<String[]> out = new ArrayList<>();
        for (Key k : ALL.values()) {
            String text = k.group + " · " + k.label;
            if (!k.label.equals(k.id) && !k.group.equals("Digits") && !k.group.equals("Save states")) text += "  (" + k.id + ")";
            out.add(new String[]{k.id, text});
        }
        return out;
    }

    /** Android hardware key code -> libretro key code, or 0. */
    public static int fromAndroid(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) return 'a' + (keyCode - KeyEvent.KEYCODE_A);
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) return '0' + (keyCode - KeyEvent.KEYCODE_0);
        if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12) return 282 + (keyCode - KeyEvent.KEYCODE_F1);
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) return 256 + (keyCode - KeyEvent.KEYCODE_NUMPAD_0);
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return 273;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 274;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 275;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 276;
            case KeyEvent.KEYCODE_SPACE: return 32;
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_DPAD_CENTER: return 13;
            case KeyEvent.KEYCODE_ESCAPE: return 27;
            case KeyEvent.KEYCODE_TAB: return 9;
            case KeyEvent.KEYCODE_DEL: return 8;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 127;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 306;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 305;
            case KeyEvent.KEYCODE_ALT_LEFT: return 308;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 307;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 304;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 303;
            case KeyEvent.KEYCODE_INSERT: return 277;
            case KeyEvent.KEYCODE_MOVE_HOME: return 278;
            case KeyEvent.KEYCODE_MOVE_END: return 279;
            case KeyEvent.KEYCODE_PAGE_UP: return 280;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 281;
            case KeyEvent.KEYCODE_CAPS_LOCK: return 301;
            case KeyEvent.KEYCODE_NUM_LOCK: return 300;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return 302;
            case KeyEvent.KEYCODE_BREAK: return 19;
            case KeyEvent.KEYCODE_GRAVE: return 96;
            case KeyEvent.KEYCODE_MINUS: return 45;
            case KeyEvent.KEYCODE_EQUALS: return 61;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 91;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 93;
            case KeyEvent.KEYCODE_BACKSLASH: return 92;
            case KeyEvent.KEYCODE_SEMICOLON: return 59;
            case KeyEvent.KEYCODE_APOSTROPHE: return 39;
            case KeyEvent.KEYCODE_COMMA: return 44;
            case KeyEvent.KEYCODE_PERIOD: return 46;
            case KeyEvent.KEYCODE_SLASH: return 47;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return 270;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return 269;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return 268;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return 267;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return 266;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 271;
            // common gamepad buttons
            case KeyEvent.KEYCODE_BUTTON_A: return 32;
            case KeyEvent.KEYCODE_BUTTON_B: return 306;
            case KeyEvent.KEYCODE_BUTTON_X: return 308;
            case KeyEvent.KEYCODE_BUTTON_Y: return 304;
            case KeyEvent.KEYCODE_BUTTON_START: return 13;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return 27;
        }
        return 0;
    }

    private Keys() { }
}
