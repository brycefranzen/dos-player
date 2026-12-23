package com.dosemulator;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Game library: import, per-game settings, launch. */
public class LibraryActivity extends Activity {
    private static final int REQ_TREE = 1, REQ_FILES = 2;

    static final String[][] CPU = {
            {"auto", "Auto (recommended)"}, {"max", "Max (fast games)"},
            {"2750", "~286 (12 MHz)"}, {"7800", "~386 (33 MHz)"}, {"26800", "~486 (66 MHz)"},
            {"36000", "Fast 486 (36k cycles)"}, {"46000", "Faster 486 (46k cycles)"},
            {"56000", "Slow Pentium (56k cycles)"}, {"66000", "Pentium-ish (66k cycles)"},
            {"77000", "Pentium (100 MHz)"},
    };
    static final String[][] ASPECT = {{"4:3", "Classic 4:3"}, {"stretch", "Stretch to screen"}, {"native", "Square pixels"}};
    static final String[][] MOUSE = {{"off", "Off (keyboard only)"}, {"tap", "Touch = point & click"}, {"trackpad", "Trackpad (drag moves, tap clicks)"}};
    static final String[][] FILTER = {{"sharp", "Sharp pixels"}, {"smooth", "Smooth"}};

    private GameStore store;
    private final List<JSONObject> games = new ArrayList<>();
    private Adapter adapter;
    private View busy;
    private TextView busyText, empty;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new GameStore(this);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout col = Ui.column(this);
        root.addView(col);

        LinearLayout header = Ui.column(this);
        header.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 12));
        TextView title = Ui.text(this, "", 20, Ui.TEXT);
        SpannableString t = new SpannableString("C:\\> DOS EMULATOR_");
        t.setSpan(new ForegroundColorSpan(Ui.ACCENT), 9, 17, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        title.setText(t);
        title.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        title.setPadding(0, 0, 0, Ui.dp(this, 10));
        header.addView(title);
        header.addView(Ui.actions(this,
                Ui.button(this, "＋ Game folder", Ui.Style.PRIMARY, v -> pickFolder()),
                Ui.button(this, "＋ EXE / ZIP", Ui.Style.NORMAL, v -> pickFiles())));
        col.addView(header);
        View line = new View(this);
        line.setBackgroundColor(Ui.LINE);
        col.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));

        FrameLayout listWrap = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 40));
        list.setClipToPadding(false);
        list.setSelector(android.R.color.transparent);
        adapter = new Adapter();
        list.setAdapter(adapter);
        listWrap.addView(list);
        empty = Ui.text(this, "C:\\> _\n\nNo games yet.\n\nTap “Game folder” and pick the folder that holds the game’s .EXE and its data files (recommended), or pick a single .EXE / .ZIP.", 14, Ui.DIM);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(Ui.dp(this, 30), 0, Ui.dp(this, 30), 0);
        listWrap.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(listWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout busyBox = Ui.column(this);
        busyBox.setGravity(Gravity.CENTER);
        busyBox.setBackgroundColor(0xB0000000);
        busyBox.setClickable(true);
        busyBox.addView(new ProgressBar(this));
        busyText = Ui.text(this, "Importing…", 15, Ui.TEXT);
        busyText.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), 0);
        busyText.setGravity(Gravity.CENTER);
        busyBox.addView(busyText);
        busyBox.setVisibility(View.GONE);
        busy = busyBox;
        root.addView(busyBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        games.clear();
        games.addAll(store.listGames());
        adapter.notifyDataSetChanged();
        empty.setVisibility(games.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------ list

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return games.size(); }
        @Override public Object getItem(int i) { return games.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            JSONObject g = games.get(i);
            String id = g.optString("id");
            JSONObject s = store.settings(id);
            LinearLayout card = Ui.row(LibraryActivity.this);
            card.setPadding(Ui.dp(parent.getContext(), 14), Ui.dp(parent.getContext(), 12), Ui.dp(parent.getContext(), 10), Ui.dp(parent.getContext(), 12));
            card.setBackground(Ui.rounded(Ui.PANEL, Ui.LINE, Ui.dp(parent.getContext(), 12), Ui.dp(parent.getContext(), 1)));
            LinearLayout info = Ui.column(LibraryActivity.this);
            TextView name = Ui.text(LibraryActivity.this, g.optString("name"), 16, Ui.TEXT);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setSingleLine(true);
            String exe = s.optString("exe", "");
            TextView exeView = Ui.text(LibraryActivity.this, "C:\\" + (exe.isEmpty() ? "(choose program)" : exe.replace('/', '\\')), 12, Ui.DIM);
            exeView.setTypeface(Typeface.MONOSPACE);
            exeView.setSingleLine(true);
            info.addView(name);
            info.addView(exeView);
            info.setOnClickListener(v -> play(g));
            card.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button more = Ui.button(LibraryActivity.this, "⋮", Ui.Style.NORMAL, v -> gameMenu(g));
            Button play = Ui.button(LibraryActivity.this, "▶", Ui.Style.NORMAL, v -> play(g));
            play.setBackground(Ui.rounded(Ui.ACCENT, Ui.ACCENT, Ui.dp(parent.getContext(), 10), 0));
            play.setTextColor(0xFF000000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(parent.getContext(), 48), Ui.dp(parent.getContext(), 44));
            lp.leftMargin = Ui.dp(parent.getContext(), 8);
            card.addView(more, lp);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(Ui.dp(parent.getContext(), 56), Ui.dp(parent.getContext(), 44));
            lp2.leftMargin = Ui.dp(parent.getContext(), 8);
            card.addView(play, lp2);
            FrameLayout wrap = new FrameLayout(LibraryActivity.this);
            wrap.setPadding(0, Ui.dp(parent.getContext(), 5), 0, Ui.dp(parent.getContext(), 5));
            wrap.addView(card);
            return wrap;
        }
    }

    private void play(JSONObject g) {
        String id = g.optString("id");
        JSONObject s = store.settings(id);
        List<String> exes = GameStore.exes(g);
        String exe = s.optString("exe", "");
        if (exe.isEmpty() || !exes.contains(exe)) {
            if (exes.size() == 1) {
                try { s.put("exe", exes.get(0)); } catch (Exception ignored) { }
                store.saveSettings(id, s);
            } else {
                chooseExe(g, () -> play(g));
                return;
            }
        }
        Intent i = new Intent(this, PlayActivity.class);
        i.putExtra("id", id);
        startActivity(i);
    }

    private void chooseExe(JSONObject g, Runnable then) {
        String id = g.optString("id");
        LinearLayout body = Ui.column(this);
        body.addView(Ui.heading(this, "Which program starts the game?"));
        TextView hint = Ui.text(this, "Usually the game’s name. Use SETUP / INSTALL / SOUND programs to configure sound first if the game needs it.", 13, Ui.DIM);
        hint.setPadding(0, 0, 0, Ui.dp(this, 8));
        body.addView(hint);
        AlertDialog d = Ui.sheet(this, body);
        for (String exe : GameStore.exes(g)) {
            Button b = Ui.button(this, "C:\\" + exe.replace('/', '\\'), Ui.Style.NORMAL, v -> {
                JSONObject s = store.settings(id);
                try { s.put("exe", exe); } catch (Exception ignored) { }
                store.saveSettings(id, s);
                d.dismiss();
                reload();
                if (then != null) then.run();
            });
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setTypeface(Typeface.MONOSPACE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 6);
            body.addView(b, lp);
        }
        d.show();
    }

    private void gameMenu(JSONObject g) {
        String id = g.optString("id");
        JSONObject s = store.settings(id);
        List<String[]> exeOpts = new ArrayList<>();
        for (String x : GameStore.exes(g)) exeOpts.add(new String[]{x, "C:\\" + x.replace('/', '\\')});
        String[][] exes = Ui.pairs(exeOpts);

        LinearLayout body = Ui.column(this);
        body.addView(Ui.heading(this, g.optString("name")));
        EditText name = Ui.input(this, g.optString("name"), "");
        Spinner exe = Ui.spinner(this, exes, s.optString("exe"), null);
        EditText args = Ui.input(this, s.optString("args"), "e.g. -nosound");
        Spinner cycles = Ui.spinner(this, CPU, s.optString("cycles"), null);
        Spinner aspect = Ui.spinner(this, ASPECT, s.optString("aspect"), null);
        Spinner filter = Ui.spinner(this, FILTER, s.optString("filter"), null);
        Spinner mouse = Ui.spinner(this, MOUSE, s.optString("mouse"), null);
        body.addView(Ui.field(this, "Name", name));
        body.addView(Ui.field(this, "Program to run", exe));
        body.addView(Ui.field(this, "Command-line arguments", args));
        body.addView(Ui.field(this, "CPU speed", cycles));
        body.addView(Ui.field(this, "Screen", aspect));
        body.addView(Ui.field(this, "Scaling", filter));
        body.addView(Ui.field(this, "Touch mouse", mouse));
        AlertDialog d = Ui.sheet(this, body);
        body.addView(Ui.actions(this, Ui.button(this, "Save", Ui.Style.PRIMARY, v -> {
            try {
                s.put("exe", Ui.spinnerValue(exe, exes));
                s.put("args", args.getText().toString().trim());
                s.put("cycles", Ui.spinnerValue(cycles, CPU));
                s.put("aspect", Ui.spinnerValue(aspect, ASPECT));
                s.put("filter", Ui.spinnerValue(filter, FILTER));
                s.put("mouse", Ui.spinnerValue(mouse, MOUSE));
            } catch (Exception ignored) { }
            store.saveSettings(id, s);
            String n = name.getText().toString().trim();
            if (!n.isEmpty() && !n.equals(g.optString("name"))) store.renameGame(id, n);
            d.dismiss();
            reload();
        })));
        body.addView(Ui.actions(this,
                Ui.button(this, "Reset controls", Ui.Style.GHOST, v -> {
                    store.saveLayout(id, null);
                    d.dismiss();
                    Ui.toast(this, "On-screen controls reset", false);
                }),
                Ui.button(this, "Delete", Ui.Style.DANGER, v -> Ui.confirm(this,
                        "Delete “" + g.optString("name") + "” and its saved games from this device?", "Delete", () -> {
                            store.deleteGame(id);
                            d.dismiss();
                            reload();
                        }))));
        d.show();
    }

    // ------------------------------------------------------------ import

    private void pickFolder() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE);
    }

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_FILES);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        busy.setVisibility(View.VISIBLE);
        busyText.setText("Importing…");
        GameStore.Progress p = msg -> ui.post(() -> busyText.setText(msg));
        if (requestCode == REQ_TREE) {
            Uri tree = data.getData();
            io.execute(() -> runImport(() -> store.importTree(tree, p)));
        } else if (requestCode == REQ_FILES) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            io.execute(() -> runImport(() -> store.importUris(uris, p)));
        }
    }

    private interface Importer { JSONObject run() throws Exception; }

    private void runImport(Importer imp) {
        try {
            JSONObject meta = imp.run();
            ui.post(() -> {
                busy.setVisibility(View.GONE);
                reload();
                Ui.toast(this, "Added " + meta.optString("name"), false);
                if (GameStore.exes(meta).size() > 1) chooseExe(meta, null);
            });
        } catch (Exception e) {
            ui.post(() -> {
                busy.setVisibility(View.GONE);
                new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setMessage("Import failed: " + e.getMessage())
                        .setPositiveButton("OK", null).show();
            });
        }
    }
}
