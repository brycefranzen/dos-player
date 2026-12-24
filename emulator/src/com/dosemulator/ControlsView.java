package com.dosemulator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Full-screen overlay that draws the on-screen controls and receives every touch.
 * Touches on a control press keys (a finger can slide between buttons; the D-pad is 8-way).
 * Touches elsewhere go to the host as mouse input. In edit mode, controls are dragged and tapped to edit.
 */
final class ControlsView extends View {
    interface Host {
        void keyDown(String id);
        void keyUp(String id);
        void haptic();
        String labelFor(Layout.Ctl c);
        void editControl(Layout.Ctl c);
        /** Mouse touch outside the controls. action: 0 down, 1 move, 2 up. */
        void screenTouch(int pointerId, int action, float x, float y, int fingers);
    }

    private final Host host;
    private Layout layout;
    private boolean editing, suppressed;
    Layout.Ctl selected;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float density;

    private static final class Ptr {
        Layout.Ctl ctl;          // control the finger started on (null = mouse)
        Layout.Ctl hit;          // button currently under the finger
        Set<String> keys = new HashSet<>();
        int dpadDirs;            // bitmask of lit arms: 1 up, 2 down, 4 left, 8 right
        // edit-mode drag
        float sx, sy, ox, oy;
        boolean moved;
    }

    private final SparseArray<Ptr> ptrs = new SparseArray<>();
    private int mouseFingers;

    ControlsView(Context c, Host host) {
        super(c);
        this.host = host;
        density = c.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2 * density);
        text.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        text.setTextAlign(Paint.Align.CENTER);
        text.setShadowLayer(2 * density, 0, density, 0xFF000000);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(2 * density);
        outline.setPathEffect(new DashPathEffect(new float[]{6 * density, 4 * density}, 0));
    }

    void setLayout(Layout l) { layout = l; releaseAll(); invalidate(); }
    void setEditing(boolean on) { editing = on; selected = null; releaseAll(); invalidate(); }
    boolean isEditing() { return editing; }
    /** Hide controls (keyboard open); touches still reach the mouse. */
    void setSuppressed(boolean s) { suppressed = s; releaseAll(); invalidate(); }

    private boolean landscape() { return getWidth() > getHeight(); }

    List<Layout.Ctl> controls() { return layout.controls(landscape()); }

    private boolean visible() { return editing || (!layout.hidden && !suppressed); }

    void releaseAll() {
        if (layout != null) {
            for (int i = 0; i < ptrs.size(); i++) {
                Ptr p = ptrs.valueAt(i);
                for (String k : p.keys) host.keyUp(k);
                if (p.ctl == null) host.screenTouch(ptrs.keyAt(i), 2, 0, 0, 0);
            }
            for (Layout.Ctl c : layout.controls(true)) if (c.latched) { c.latched = false; for (String k : c.keys) host.keyUp(k); }
            for (Layout.Ctl c : layout.controls(false)) if (c.latched) { c.latched = false; for (String k : c.keys) host.keyUp(k); }
        }
        ptrs.clear();
        mouseFingers = 0;
    }

    // ------------------------------------------------------------ geometry

    private float vmin() { return Math.min(getWidth(), getHeight()) / 100f; }

    private void bounds(Layout.Ctl c, RectF out) {
        float px = c.size * vmin();
        float w = !c.isDpad() && "pill".equals(c.shape) ? px * 1.7f : px;
        float cx = c.x * getWidth(), cy = c.y * getHeight();
        out.set(cx - w / 2, cy - px / 2, cx + w / 2, cy + px / 2);
    }

    private Layout.Ctl hitTest(float x, float y, boolean buttonsOnly) {
        List<Layout.Ctl> list = controls();
        for (int i = list.size() - 1; i >= 0; i--) {
            Layout.Ctl c = list.get(i);
            if (buttonsOnly && c.isDpad()) continue;
            bounds(c, r);
            if (c.isDpad()) {
                float dx = x - r.centerX(), dy = y - r.centerY(), rad = r.width() / 2 * 1.08f;
                if (dx * dx + dy * dy <= rad * rad) return c;
            } else if (r.contains(x, y)) {
                return c;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (layout == null) return false;
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                down(e.getPointerId(idx), e.getX(idx), e.getY(idx));
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) move(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = e.getActionIndex();
                up(e.getPointerId(idx), e.getX(idx), e.getY(idx));
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                invalidate();
                break;
        }
        return true;
    }

    private void down(int id, float x, float y) {
        Ptr p = new Ptr();
        Layout.Ctl c = visible() ? hitTest(x, y, false) : null;
        if (editing) {
            if (c == null) return;
            p.ctl = c; p.sx = x; p.sy = y; p.ox = c.x; p.oy = c.y;
            ptrs.put(id, p);
            return;
        }
        if (c == null) {
            ptrs.put(id, p);
            mouseFingers++;
            host.screenTouch(id, 0, x, y, mouseFingers);
            return;
        }
        if (!c.isDpad() && c.toggle) {
            c.latched = !c.latched;
            for (String k : c.keys) { if (c.latched) host.keyDown(k); else host.keyUp(k); }
            host.haptic();
            invalidate();
            return; // not tracked: the latch holds the keys
        }
        p.ctl = c;
        ptrs.put(id, p);
        update(p, x, y);
    }

    private void move(int id, float x, float y) {
        Ptr p = ptrs.get(id);
        if (p == null) return;
        if (editing) {
            float dx = x - p.sx, dy = y - p.sy;
            if (!p.moved && Math.hypot(dx, dy) < 8 * density) return;
            p.moved = true;
            p.ctl.x = Math.min(1, Math.max(0, p.ox + dx / getWidth()));
            p.ctl.y = Math.min(1, Math.max(0, p.oy + dy / getHeight()));
            invalidate();
            return;
        }
        if (p.ctl == null) { host.screenTouch(id, 1, x, y, mouseFingers); return; }
        update(p, x, y);
    }

    private void up(int id, float x, float y) {
        Ptr p = ptrs.get(id);
        if (p == null) return;
        ptrs.remove(id);
        if (editing) {
            if (!p.moved) { selected = p.ctl; invalidate(); host.editControl(p.ctl); }
            return;
        }
        if (p.ctl == null) {
            host.screenTouch(id, 2, x, y, mouseFingers);
            mouseFingers = Math.max(0, mouseFingers - 1);
            return;
        }
        for (String k : p.keys) host.keyUp(k);
        p.keys.clear();
        invalidate();
    }

    private void update(Ptr p, float x, float y) {
        Set<String> keys = new HashSet<>();
        if (p.ctl.isDpad()) {
            p.dpadDirs = dpad(p.ctl, x, y, keys);
        } else {
            Layout.Ctl hit = hitTest(x, y, true);
            if (hit != null && hit.toggle) hit = null;
            p.hit = hit;
            if (hit != null) keys.addAll(hit.keys);
        }
        boolean pressedNew = false;
        for (String k : p.keys) if (!keys.contains(k)) host.keyUp(k);
        for (String k : keys) if (!p.keys.contains(k)) { host.keyDown(k); pressedNew = true; }
        boolean changed = !keys.equals(p.keys);
        p.keys = keys;
        if (pressedNew) host.haptic();
        if (changed) invalidate();
    }

    /** Keys for a D-pad touch; returns the lit-arm mask. */
    private int dpad(Layout.Ctl c, float x, float y, Set<String> out) {
        bounds(c, r);
        float dx = x - r.centerX(), dy = y - r.centerY();
        if (Math.hypot(dx, dy) < r.width() * 0.12f) return 0;
        String[] s = Keys.scheme(c.scheme);
        double a = Math.toDegrees(Math.atan2(dy, dx)); // 0 = right, 90 = down
        if (a < 0) a += 360;
        int sectors = c.diag ? 8 : 4;
        int idx = (int) Math.round(a / (360.0 / sectors)) % sectors;
        // dirs bits: 1 up, 2 down, 4 left, 8 right
        int[] dirs8 = {8, 8 | 2, 2, 2 | 4, 4, 4 | 1, 1, 1 | 8};
        int[] dirs4 = {8, 2, 4, 1};
        int d = (sectors == 8 ? dirs8 : dirs4)[idx];
        if ((d & 1) != 0) out.add(s[2]);
        if ((d & 2) != 0) out.add(s[3]);
        if ((d & 4) != 0) out.add(s[4]);
        if ((d & 8) != 0) out.add(s[5]);
        return d;
    }

    // ------------------------------------------------------------ drawing

    private int alpha(int argb, float mul) {
        int a = Math.round(((argb >>> 24) & 0xFF) * mul);
        return (a << 24) | (argb & 0xFFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (layout == null || !visible()) return;
        float op = editing ? Math.max(layout.opacity, 0.6f) : layout.opacity;
        Set<Layout.Ctl> down = new HashSet<>();
        SparseArray<Integer> dpadLit = new SparseArray<>();
        for (int i = 0; i < ptrs.size(); i++) {
            Ptr p = ptrs.valueAt(i);
            if (p.hit != null) down.add(p.hit);
            if (p.ctl != null && p.ctl.isDpad()) dpadLit.put(System.identityHashCode(p.ctl), p.dpadDirs);
        }
        for (Layout.Ctl c : controls()) {
            bounds(c, r);
            if (c.isDpad()) {
                Integer lit = dpadLit.get(System.identityHashCode(c));
                drawDpad(canvas, c, op, lit == null ? 0 : lit);
            } else {
                drawButton(canvas, c, op, down.contains(c) || c.latched);
            }
            if (editing) {
                outline.setColor(c == selected ? Ui.ACCENT : 0xFFFFCC33);
                float pad = 3 * density;
                canvas.drawRect(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad, outline);
            }
        }
    }

    private void drawButton(Canvas canvas, Layout.Ctl c, float op, boolean pressed) {
        float rad = "square".equals(c.shape) ? r.height() * 0.14f : r.height() / 2;
        fill.setColor(alpha(pressed ? 0x8C55FF55 : 0x8C282E5A, op));
        stroke.setColor(alpha(pressed ? 0xFF55FF55 : 0x8CFFFFFF, op));
        canvas.drawRoundRect(r, rad, rad, fill);
        canvas.drawRoundRect(r, rad, rad, stroke);
        String label = host.labelFor(c);
        float pxDp = r.height() / density;
        float sizeDp = Math.max(10, Math.min(22, pxDp / (label.length() > 3 ? 4.2f : 2.8f)));
        text.setTextSize(sizeDp * density);
        text.setColor(alpha(pressed ? 0xFF000000 : 0xFFFFFFFF, Math.min(1, op + 0.2f)));
        float maxW = r.width() * 0.9f;
        String shown = label;
        while (shown.length() > 1 && text.measureText(shown) > maxW) shown = shown.substring(0, shown.length() - 1);
        Paint.FontMetrics fm = text.getFontMetrics();
        canvas.drawText(shown, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, text);
    }

    private void drawDpad(Canvas canvas, Layout.Ctl c, float op, int lit) {
        float w = r.width();
        fill.setColor(alpha(0x59282E5A, op));
        stroke.setColor(alpha(0x8CFFFFFF, op));
        canvas.drawOval(r, fill);
        canvas.drawOval(r, stroke);
        float arm = w * 0.34f, rad = arm * 0.18f;
        float[][] pos = {
                {0.33f, 0.03f, 1}, {0.33f, 0.63f, 2}, {0.03f, 0.33f, 4}, {0.63f, 0.33f, 8}
        };
        String[] glyph = {"▲", "▼", "◀", "▶"};
        text.setTextSize(arm * 0.5f);
        for (int i = 0; i < 4; i++) {
            boolean on = (lit & (int) pos[i][2]) != 0;
            RectF a = new RectF(r.left + pos[i][0] * w, r.top + pos[i][1] * w, r.left + pos[i][0] * w + arm, r.top + pos[i][1] * w + arm);
            fill.setColor(alpha(on ? 0xB355FF55 : 0x1FFFFFFF, op));
            canvas.drawRoundRect(a, rad, rad, fill);
            text.setColor(alpha(on ? 0xFF000000 : 0xD9FFFFFF, Math.min(1, op + 0.2f)));
            Paint.FontMetrics fm = text.getFontMetrics();
            canvas.drawText(glyph[i], a.centerX(), a.centerY() - (fm.ascent + fm.descent) / 2, text);
        }
        fill.setColor(alpha(0x40FFFFFF, op));
        canvas.drawCircle(r.centerX(), r.centerY(), w * 0.09f, fill);
    }
}
