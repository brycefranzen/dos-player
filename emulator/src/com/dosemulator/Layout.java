package com.dosemulator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * On-screen control layout. Same JSON shape as the old web app:
 * {opacity, haptics, hidden, landscape:[ctl...], portrait:[ctl...]}.
 * Positions are fractions of the screen; sizes are % of the smaller screen side.
 */
final class Layout {
    static final class Ctl {
        String type = "button";      // "button" | "dpad"
        List<String> keys = new ArrayList<>();
        float x = 0.5f, y = 0.5f, size = 15;
        String shape = "circle";     // circle | square | pill
        String label = "";
        boolean toggle;
        String scheme = "arrows";    // dpad
        boolean diag = true;         // dpad
        transient boolean latched;

        boolean isDpad() { return "dpad".equals(type); }

        static Ctl button(float x, float y, float size, String shape, String... keys) {
            Ctl c = new Ctl();
            c.x = x; c.y = y; c.size = size; c.shape = shape;
            for (String k : keys) c.keys.add(k);
            return c;
        }

        static Ctl dpad(float x, float y, float size) {
            Ctl c = new Ctl();
            c.type = "dpad"; c.x = x; c.y = y; c.size = size;
            return c;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("x", round(x));
            o.put("y", round(y));
            o.put("size", round(size));
            if (isDpad()) {
                o.put("scheme", scheme);
                o.put("diag", diag);
            } else {
                o.put("keys", new JSONArray(keys));
                o.put("shape", shape);
                o.put("label", label);
                if (toggle) o.put("toggle", true);
            }
            return o;
        }

        static Ctl fromJson(JSONObject o) {
            Ctl c = new Ctl();
            c.type = o.optString("type", "button");
            c.x = (float) o.optDouble("x", 0.5);
            c.y = (float) o.optDouble("y", 0.5);
            c.size = (float) o.optDouble("size", 15);
            c.shape = o.optString("shape", "circle");
            c.label = o.optString("label", "");
            c.toggle = o.optBoolean("toggle", false);
            c.scheme = o.optString("scheme", "arrows");
            c.diag = o.optBoolean("diag", true);
            JSONArray k = o.optJSONArray("keys");
            if (k != null) for (int i = 0; i < k.length(); i++) if (!k.optString(i).isEmpty()) c.keys.add(k.optString(i));
            return c;
        }
    }

    static double round(float v) { return Math.round(v * 10000) / 10000.0; }

    float opacity = 0.7f;
    boolean haptics = true, hidden;
    List<Ctl> landscape, portrait;

    List<Ctl> controls(boolean isLandscape) {
        if (isLandscape) {
            if (landscape == null) landscape = defaults(true);
            return landscape;
        }
        if (portrait == null) portrait = defaults(false);
        return portrait;
    }

    void reset(boolean isLandscape) {
        if (isLandscape) landscape = defaults(true); else portrait = defaults(false);
    }

    static List<Ctl> defaults(boolean isLandscape) {
        List<Ctl> l = new ArrayList<>();
        if (isLandscape) {
            l.add(Ctl.dpad(0.14f, 0.68f, 40));
            l.add(Ctl.button(0.90f, 0.74f, 17, "circle", "Space"));
            l.add(Ctl.button(0.77f, 0.84f, 16, "circle", "Ctrl"));
            l.add(Ctl.button(0.80f, 0.56f, 15, "circle", "Alt"));
            l.add(Ctl.button(0.93f, 0.44f, 13, "square", "Enter"));
            l.add(Ctl.button(0.05f, 0.12f, 11, "square", "Esc"));
        } else {
            l.add(Ctl.dpad(0.26f, 0.76f, 44));
            l.add(Ctl.button(0.82f, 0.80f, 19, "circle", "Space"));
            l.add(Ctl.button(0.62f, 0.90f, 16, "circle", "Ctrl"));
            l.add(Ctl.button(0.64f, 0.68f, 16, "circle", "Alt"));
            l.add(Ctl.button(0.86f, 0.60f, 14, "square", "Enter"));
            l.add(Ctl.button(0.10f, 0.52f, 12, "square", "Esc"));
        }
        return l;
    }

    static Layout fromJson(JSONObject o) {
        Layout l = new Layout();
        if (o == null) return l;
        l.opacity = (float) o.optDouble("opacity", 0.7);
        l.haptics = o.optBoolean("haptics", true);
        l.hidden = o.optBoolean("hidden", false);
        l.landscape = list(o.optJSONArray("landscape"));
        l.portrait = list(o.optJSONArray("portrait"));
        return l;
    }

    private static List<Ctl> list(JSONArray a) {
        if (a == null) return null;
        List<Ctl> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.add(Ctl.fromJson(o));
        }
        return out;
    }

    JSONObject toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("opacity", round(opacity));
            o.put("haptics", haptics);
            o.put("hidden", hidden);
            if (landscape != null) o.put("landscape", arr(landscape));
            if (portrait != null) o.put("portrait", arr(portrait));
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONArray arr(List<Ctl> l) throws Exception {
        JSONArray a = new JSONArray();
        for (Ctl c : l) a.put(c.toJson());
        return a;
    }
}
