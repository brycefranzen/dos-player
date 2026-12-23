package com.dosemulator;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Small helpers for building the (programmatic, no-XML) UI in the app's DOS palette. */
final class Ui {
    static final int BG = 0xFF0B0D1A, PANEL = 0xFF161A33, PANEL2 = 0xFF1F2547, LINE = 0xFF2E3566;
    static final int TEXT = 0xFFE8EAF6, DIM = 0xFF9AA3C7, ACCENT = 0xFF55FF55, BLUE = 0xFF3D5AFE, DANGER = 0xFFFF5C5C;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable rounded(int fill, int stroke, float radiusPx, int strokePx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        if (strokePx > 0) g.setStroke(strokePx, stroke);
        return g;
    }

    enum Style { NORMAL, PRIMARY, DANGER, GHOST }

    static Button button(Context c, String text, Style style, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        int fill = PANEL2, stroke = LINE, text_ = TEXT;
        if (style == Style.PRIMARY) { fill = BLUE; stroke = BLUE; }
        if (style == Style.DANGER) { fill = Color.TRANSPARENT; stroke = DANGER; text_ = DANGER; }
        if (style == Style.GHOST) { fill = Color.TRANSPARENT; }
        b.setTextColor(text_);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),
                rounded(fill, stroke, dp(c, 10), dp(c, 1)), null));
        b.setStateListAnimator(null);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    static TextView text(Context c, String s, float sizeSp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        return t;
    }

    static TextView heading(Context c, String s) {
        TextView t = text(c, s, 19, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(c, 8));
        return t;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** Adds views to a row with equal weights and a gap. */
    static LinearLayout actions(Context c, View... views) {
        LinearLayout r = row(c);
        r.setPadding(0, dp(c, 6), 0, dp(c, 6));
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) lp.leftMargin = dp(c, 8);
            r.addView(views[i], lp);
        }
        return r;
    }

    /** A label above a control. */
    static LinearLayout field(Context c, String label, View control) {
        LinearLayout l = column(c);
        l.setPadding(0, dp(c, 6), 0, dp(c, 6));
        TextView t = text(c, label, 13, DIM);
        t.setPadding(0, 0, 0, dp(c, 4));
        l.addView(t);
        l.addView(control, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    static EditText input(Context c, String value, String hint) {
        EditText e = new EditText(c);
        e.setText(value);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xFF5D6590);
        e.setTextSize(15);
        e.setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 9));
        e.setBackground(rounded(BG, LINE, dp(c, 8), dp(c, 1)));
        return e;
    }

    /** A dropdown over [value, label] pairs. */
    static Spinner spinner(Context c, String[][] options, String selected, OnPick onPick) {
        Spinner s = new Spinner(c, Spinner.MODE_DROPDOWN);
        String[] labels = new String[options.length];
        int sel = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i][1];
            if (options[i][0].equals(selected)) sel = i;
        }
        ArrayAdapter<String> a = new ArrayAdapter<String>(c, android.R.layout.simple_spinner_item, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                t.setTextColor(TEXT);
                t.setTextSize(15);
                return t;
            }
        };
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(sel);
        s.setBackground(rounded(BG, LINE, dp(c, 8), dp(c, 1)));
        s.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));
        s.setPopupBackgroundDrawable(rounded(PANEL2, LINE, dp(c, 8), dp(c, 1)));
        if (onPick != null) {
            s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                boolean first = true;
                @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                    if (first) { first = false; return; }
                    onPick.pick(options[pos][0]);
                }
                @Override public void onNothingSelected(AdapterView<?> p) { }
            });
        }
        return s;
    }

    static String spinnerValue(Spinner s, String[][] options) {
        int i = s.getSelectedItemPosition();
        return i >= 0 && i < options.length ? options[i][0] : options[0][0];
    }

    interface OnPick { void pick(String value); }

    static String[][] pairs(List<String[]> list) { return list.toArray(new String[0][]); }

    static CheckBox check(Context c, String label, boolean checked) {
        CheckBox b = new CheckBox(c);
        b.setText(label);
        b.setTextColor(TEXT);
        b.setTextSize(15);
        b.setChecked(checked);
        b.setButtonTintList(ColorStateList.valueOf(ACCENT));
        return b;
    }

    static SeekBar seek(Context c, int min, int max, int value, SeekListener l) {
        SeekBar s = new SeekBar(c);
        s.setMax(max - min);
        s.setProgress(value - min);
        s.setProgressTintList(ColorStateList.valueOf(ACCENT));
        s.setThumbTintList(ColorStateList.valueOf(ACCENT));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { if (fromUser) l.change(p + min); }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        return s;
    }

    interface SeekListener { void change(int value); }

    /** A dark dialog with a scrollable custom body. */
    static AlertDialog sheet(Context c, View body) {
        ScrollView sv = new ScrollView(c);
        body.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 12));
        sv.addView(body);
        AlertDialog d = new AlertDialog.Builder(c, android.R.style.Theme_Material_Dialog).setView(sv).create();
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(rounded(PANEL, LINE, dp(c, 14), dp(c, 1)));
        return d;
    }

    static void confirm(Context c, String msg, String yes, Runnable onYes) {
        new AlertDialog.Builder(c, android.R.style.Theme_Material_Dialog_Alert)
                .setMessage(msg)
                .setPositiveButton(yes, (d, w) -> onYes.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static Toast lastToast;

    static void toast(Context c, String msg, boolean longer) {
        if (lastToast != null) lastToast.cancel();
        lastToast = Toast.makeText(c, msg, longer ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT);
        lastToast.show();
    }

    static String timeAgo(long t) {
        long s = Math.round((System.currentTimeMillis() - t) / 1000.0);
        if (s < 60) return "just now";
        if (s < 3600) return Math.round(s / 60.0) + " min ago";
        if (s < 86400) return Math.round(s / 3600.0) + " h ago";
        return java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(new java.util.Date(t));
    }

    private Ui() { }
}
