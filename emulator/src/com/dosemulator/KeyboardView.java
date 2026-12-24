package com.dosemulator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Full DOS keyboard drawn on a Canvas. Shift/Ctrl/Alt latch until the next key is released. */
final class KeyboardView extends View {
    interface Host {
        void keyDown(String id);
        void keyUp(String id);
        void haptic();
    }

    private static final String[][] ROWS = {
            {"Esc", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"},
            {"Backquote", "D1", "D2", "D3", "D4", "D5", "D6", "D7", "D8", "D9", "D0", "Minus", "Equal", "Backspace:1.6"},
            {"Tab:1.4", "Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P", "BracketLeft", "BracketRight", "Backslash"},
            {"CapsLock:1.6", "A", "S", "D", "F", "G", "H", "J", "K", "L", "Semicolon", "Quote", "Enter:1.9"},
            {"Shift:2", "Z", "X", "C", "V", "B", "N", "M", "Comma", "Period", "Slash", "Up", "Delete"},
            {"Ctrl:1.3", "Alt:1.3", "Space:4", "Insert", "Home", "End", "PageUp", "PageDown", "Left", "Down", "Right"},
    };

    private static final class K {
        final String id, label;
        final float grow;
        final RectF rect = new RectF();
        K(String id, float grow) { this.id = id; this.grow = grow; this.label = Keys.label(id); }
    }

    private final Host host;
    private final List<List<K>> rows = new ArrayList<>();
    private final SparseArray<K> pressed = new SparseArray<>();
    private final Set<String> latched = new HashSet<>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    KeyboardView(Context c, Host host) {
        super(c);
        this.host = host;
        density = c.getResources().getDisplayMetrics().density;
        for (String[] row : ROWS) {
            List<K> r = new ArrayList<>();
            for (String spec : row) {
                String[] p = spec.split(":");
                r.add(new K(p[0], p.length > 1 ? Float.parseFloat(p[1]) : 1));
            }
            rows.add(r);
        }
        setBackgroundColor(Ui.BG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(density);
        stroke.setColor(Ui.LINE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float gap = 4 * density, pad = 4 * density;
        float rowH = (h - pad * 2 - gap * (rows.size() - 1)) / rows.size();
        for (int i = 0; i < rows.size(); i++) {
            List<K> r = rows.get(i);
            float total = 0;
            for (K k : r) total += k.grow;
            float avail = w - pad * 2 - gap * (r.size() - 1);
            float x = pad, y = pad + i * (rowH + gap);
            for (K k : r) {
                float kw = avail * k.grow / total;
                k.rect.set(x, y, x + kw, y + rowH);
                x += kw + gap;
            }
        }
    }

    void releaseAll() {
        for (int i = 0; i < pressed.size(); i++) host.keyUp(pressed.valueAt(i).id);
        pressed.clear();
        for (String m : latched) host.keyUp(m);
        latched.clear();
        invalidate();
    }

    private K hit(float x, float y) {
        for (List<K> r : rows) for (K k : r) if (k.rect.contains(x, y)) return k;
        return null;
    }

    private static boolean isModifier(String id) { return id.equals("Shift") || id.equals("Ctrl") || id.equals("Alt"); }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
            int i = e.getActionIndex();
            K k = hit(e.getX(i), e.getY(i));
            if (k == null) return true;
            host.haptic();
            if (isModifier(k.id)) {
                if (latched.remove(k.id)) host.keyUp(k.id);
                else { latched.add(k.id); host.keyDown(k.id); }
            } else {
                pressed.put(e.getPointerId(i), k);
                host.keyDown(k.id);
            }
            invalidate();
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_CANCEL) {
            int id = e.getPointerId(e.getActionIndex());
            K k = pressed.get(id);
            if (k != null) {
                pressed.remove(id);
                host.keyUp(k.id);
                for (String m : latched) host.keyUp(m);
                latched.clear();
                invalidate();
            }
            if (a == MotionEvent.ACTION_CANCEL) releaseAll();
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float rad = 6 * density;
        for (List<K> r : rows) for (K k : r) {
            boolean down = latched.contains(k.id) || pressed.indexOfValue(k) >= 0;
            fill.setColor(down ? Ui.ACCENT : Ui.PANEL2);
            canvas.drawRoundRect(k.rect, rad, rad, fill);
            canvas.drawRoundRect(k.rect, rad, rad, stroke);
            boolean fn = k.label.length() > 2;
            text.setTextSize((fn ? 11 : 14) * density);
            text.setColor(down ? 0xFF000000 : (fn ? Ui.DIM : Ui.TEXT));
            Paint.FontMetrics fm = text.getFontMetrics();
            canvas.drawText(k.label, k.rect.centerX(), k.rect.centerY() - (fm.ascent + fm.descent) / 2, text);
        }
    }
}
