package com.dosemulator;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The player. Runs in its own process (":emu") so every game starts from a clean native state;
 * quitting kills that process. Video goes straight from the native renderer into the SurfaceView.
 */
public class PlayActivity extends Activity implements Emu.Listener, ControlsView.Host, KeyboardView.Host {
    private GameStore store;
    private String gameId;
    private JSONObject meta, settings;
    private Layout layout;

    private FrameLayout root;
    private SurfaceView screen;
    private ControlsView controls;
    private KeyboardView keyboard;
    private LinearLayout topbar, editbar;
    private TextView loading;
    private Button kbdButton;

    private boolean started, kbdOpen, quitting, menuOpen;
    private int videoW = 640, videoH = 400;
    private int slot = 1;
    private boolean stateBusy;
    private final Map<Integer, Integer> keyRef = new HashMap<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    // ================================================================ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        store = new GameStore(this);
        gameId = getIntent().getStringExtra("id");
        meta = gameId == null ? null : store.readMeta(gameId);
        if (meta == null) { finishAndExit("Game not found"); return; }
        settings = store.settings(gameId);
        layout = Layout.fromJson(store.layout(gameId));
        slot = Math.max(1, Math.min(10, settings.optInt("slot", 1)));

        buildUi();
        hideSystemUi();
        Emu.setListener(this);
        Emu.nativeSetScale("smooth".equals(settings.optString("filter")) ? 1 : 2);
        startEmulator();
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        screen = new SurfaceView(this);
        screen.getHolder().setFormat(android.graphics.PixelFormat.RGBX_8888);
        screen.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) { }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { Emu.nativeSetSurface(h.getSurface()); }
            @Override public void surfaceDestroyed(SurfaceHolder h) { Emu.nativeSetSurface(null); }
        });
        root.addView(screen, new FrameLayout.LayoutParams(1, 1));

        controls = new ControlsView(this, this);
        controls.setLayout(layout);
        root.addView(controls, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        keyboard = new KeyboardView(this, this);
        keyboard.setVisibility(View.GONE);
        root.addView(keyboard, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM));

        topbar = Ui.row(this);
        topbar.setAlpha(0.55f);
        kbdButton = smallButton("⌨", v -> setKeyboard(!kbdOpen));
        topbar.addView(kbdButton);
        Button menu = smallButton("☰", v -> openMenu());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42));
        mlp.leftMargin = Ui.dp(this, 6);
        topbar.addView(menu, mlp);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        tlp.topMargin = tlp.rightMargin = Ui.dp(this, 6);
        root.addView(topbar, tlp);

        editbar = buildEditBar();
        editbar.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(Math.min(Ui.dp(this, 560), (int) (getResources().getDisplayMetrics().widthPixels * 0.96f)),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        elp.topMargin = Ui.dp(this, 6);
        root.addView(editbar, elp);

        loading = Ui.text(this, "Starting DOSBox…", 15, Ui.DIM);
        loading.setGravity(Gravity.CENTER);
        loading.setBackgroundColor(Ui.BG);
        root.addView(loading, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            if (r - l != or - ol || bt - t != ob - ot) { sizeKeyboard(); fitScreen(); }
        });
        setContentView(root);
    }

    private Button smallButton(String label, View.OnClickListener l) {
        Button b = Ui.button(this, label, Ui.Style.NORMAL, l);
        b.setTextSize(20);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setBackground(Ui.rounded(0xBF141832, Ui.LINE, Ui.dp(this, 10), Ui.dp(this, 1)));
        b.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));
        return b;
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseAllInput();
        if (started) Emu.nativePause(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        if (started && !menuOpen) Emu.nativePause(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Emu.setListener(null);
        if (started && !quitting) Emu.nativeStop();
        // The emulator process holds one game's native state; never reuse it.
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (controls.isEditing()) setEditing(false);
        else if (kbdOpen) setKeyboard(false);
        else openMenu();
    }

    // ================================================================ emulator

    private void startEmulator() {
        String exe = settings.optString("exe", "");
        if (exe.isEmpty()) { finishAndExit("No program selected for this game"); return; }
        File conf = new File(store.gameDir(gameId), "run.conf");
        String[] parts = exe.split("/");
        StringBuilder dir = new StringBuilder();
        for (int i = 0; i < parts.length - 1; i++) dir.append('\\').append(parts[i]);
        String args = settings.optString("args", "").trim();
        String cmd = parts[parts.length - 1] + (args.isEmpty() ? "" : " " + args);
        String text = "[autoexec]\n"
                + "@echo off\n"
                + "mount c \"" + store.filesDir(gameId).getAbsolutePath() + "\"\n"
                + "c:\n"
                + "cd " + (dir.length() == 0 ? "\\" : dir.toString()) + "\n"
                + (cmd.toLowerCase(Locale.ROOT).contains(".bat") ? "call " : "") + cmd + "\n";
        try (OutputStream out = new FileOutputStream(conf)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            finishAndExit("Cannot write the start-up config: " + e.getMessage());
            return;
        }
        File system = new File(getFilesDir(), "system"), saves = new File(getFilesDir(), "saves");
        system.mkdirs();
        saves.mkdirs();
        started = Emu.nativeStart(conf.getAbsolutePath(), system.getAbsolutePath(), saves.getAbsolutePath(), coreOptions());
        if (!started) finishAndExit("The emulator is already running");
    }

    private String[] coreOptions() {
        String rate = "48000";
        try {
            String r = ((AudioManager) getSystemService(AUDIO_SERVICE)).getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
            if ("44100".equals(r)) rate = r;
        } catch (Exception ignored) { }
        return new String[]{
                "dosbox_pure_cycles", settings.optString("cycles", "auto"),
                "dosbox_pure_mouse_input", "tap".equals(settings.optString("mouse")) ? "direct" : "virtual",
                "dosbox_pure_savestate", "on",
                "dosbox_pure_menu_time", "0",          // typing EXIT at the prompt returns to the library
                "dosbox_pure_on_screen_keyboard", "false",
                "dosbox_pure_auto_mapping", "false",
                "dosbox_pure_conf", "false",
                "dosbox_pure_audiorate", rate,
                "dosbox_pure_perfstats", "none",
        };
    }

    @Override
    public void onVideo(int w, int h, float aspect) {
        videoW = w;
        videoH = h;
        if (loading.getVisibility() == View.VISIBLE) loading.setVisibility(View.GONE);
        fitScreen();
    }

    @Override
    public void onMessage(String msg, int level) {
        if (msg == null || msg.isEmpty()) return;
        Ui.toast(this, msg, level >= 2);
    }

    @Override
    public void onExit(String reason) {
        started = false;
        if (quitting) return;
        if (reason == null || reason.isEmpty() || "exit".equals(reason)) {
            quitting = true;
            finish();
        } else {
            finishAndExit(reason);
        }
    }

    private void finishAndExit(String msg) {
        quitting = true;
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setMessage(msg)
                .setPositiveButton("Back to library", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void quitToLibrary() {
        if (quitting) return;
        quitting = true;
        releaseAllInput();
        Ui.toast(this, "Closing…", false);
        new Thread(() -> {
            if (started) Emu.nativeStop();
            started = false;
            ui.post(this::finish);
        }).start();
    }

    // ================================================================ layout

    private void sizeKeyboard() {
        int h = root.getHeight();
        boolean portrait = root.getHeight() > root.getWidth();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) keyboard.getLayoutParams();
        int kh = Math.round(h * (portrait ? 0.38f : 0.52f));
        if (lp.height != kh) { lp.height = kh; keyboard.setLayoutParams(lp); }
    }

    private void fitScreen() {
        int W = root.getWidth(), H = root.getHeight();
        if (W == 0 || H == 0) return;
        int kbH = kbdOpen ? ((FrameLayout.LayoutParams) keyboard.getLayoutParams()).height : 0;
        int availH = Math.max(50, H - kbH);
        boolean portrait = H > W;
        float w = W, h = availH;
        String aspect = settings.optString("aspect", "4:3");
        if (!"stretch".equals(aspect)) {
            float ratio = "native".equals(aspect) && videoH > 0 ? (float) videoW / videoH : 4f / 3f;
            if (w / h > ratio) w = h * ratio; else h = w / ratio;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) screen.getLayoutParams();
        lp.width = Math.round(w);
        lp.height = Math.round(h);
        lp.leftMargin = Math.round((W - w) / 2);
        lp.topMargin = (portrait || kbdOpen) ? 0 : Math.round((availH - h) / 2);
        lp.gravity = Gravity.TOP | Gravity.START;
        screen.setLayoutParams(lp);
    }

    // ================================================================ input

    @Override
    public void keyDown(String id) {
        Keys.Key k = Keys.get(id);
        if (k == null) return;
        if (k.code <= -10) { stateAction(k.code); return; }
        if (k.code < 0) { mouseButton(k.code == Keys.MOUSE_LEFT ? Emu.MOUSE_LEFT : Emu.MOUSE_RIGHT, true); return; }
        int n = keyRef.containsKey(k.code) ? keyRef.get(k.code) : 0;
        keyRef.put(k.code, n + 1);
        if (n == 0) Emu.nativeKey(k.code, true);
    }

    @Override
    public void keyUp(String id) {
        Keys.Key k = Keys.get(id);
        if (k == null || k.code <= -10) return;
        if (k.code < 0) { mouseButton(k.code == Keys.MOUSE_LEFT ? Emu.MOUSE_LEFT : Emu.MOUSE_RIGHT, false); return; }
        Integer n = keyRef.get(k.code);
        if (n == null || n == 0) return;
        if (n == 1) { keyRef.remove(k.code); Emu.nativeKey(k.code, false); }
        else keyRef.put(k.code, n - 1);
    }

    private void releaseAllInput() {
        if (controls != null) controls.releaseAll();
        if (keyboard != null) keyboard.releaseAll();
        keyRef.clear();
        mouseButtons = 0;
        Emu.nativeReleaseAll();
    }

    @Override
    public void haptic() {
        if (layout.haptics) controls.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN
                || kc == KeyEvent.KEYCODE_VOLUME_MUTE || menuOpen) {
            return super.dispatchKeyEvent(e);
        }
        int code = Keys.fromAndroid(kc);
        if (code == 0) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) Emu.nativeKey(code, true);
        else if (e.getAction() == KeyEvent.ACTION_UP) Emu.nativeKey(code, false);
        return true;
    }

    // ---- touch mouse
    private int mouseButtons;
    private float mouseLastX, mouseLastY, mouseMoved, fracX, fracY;
    private long mouseDownTime;
    private boolean twoFingerTap;
    private int trackPointer = -1;

    private void mouseButton(int btn, boolean down) {
        int bit = 1 << btn;
        if (down == ((mouseButtons & bit) != 0)) return;
        if (down) mouseButtons |= bit; else mouseButtons &= ~bit;
        Emu.nativeMouseButton(btn, down);
    }

    private void pointerAt(float x, float y, boolean pressed) {
        float sx = screen.getLeft(), sy = screen.getTop(), sw = Math.max(1, screen.getWidth()), sh = Math.max(1, screen.getHeight());
        int nx = Math.round(Math.max(-1, Math.min(1, (x - sx) / sw * 2 - 1)) * 32767);
        int ny = Math.round(Math.max(-1, Math.min(1, (y - sy) / sh * 2 - 1)) * 32767);
        Emu.nativePointer(nx, ny, pressed);
    }

    @Override
    public void screenTouch(int pointerId, int action, float x, float y, int fingers) {
        String mode = settings.optString("mouse", "off");
        if ("off".equals(mode)) return;
        float density = getResources().getDisplayMetrics().density;
        if ("tap".equals(mode)) {
            if (action == 0) {
                if (fingers == 1) { pointerAt(x, y, true); mouseButton(Emu.MOUSE_LEFT, true); }
                else if (fingers == 2) { mouseButton(Emu.MOUSE_LEFT, false); mouseButton(Emu.MOUSE_RIGHT, true); }
            } else if (action == 1) {
                if (fingers == 1) pointerAt(x, y, true);
            } else if (fingers <= 1) {
                mouseButton(Emu.MOUSE_RIGHT, false);
                mouseButton(Emu.MOUSE_LEFT, false);
            }
            return;
        }
        // trackpad: drag moves, quick tap clicks, two-finger tap right-clicks
        if (action == 0) {
            if (fingers == 1) {
                trackPointer = pointerId;
                mouseLastX = x; mouseLastY = y; mouseMoved = 0;
                mouseDownTime = System.currentTimeMillis();
                twoFingerTap = false;
            } else if (fingers == 2) {
                twoFingerTap = true;
            }
        } else if (action == 1) {
            if (pointerId != trackPointer || fingers > 1) return;
            float dx = x - mouseLastX, dy = y - mouseLastY;
            mouseLastX = x; mouseLastY = y;
            mouseMoved += (Math.abs(dx) + Math.abs(dy)) / density;
            // 1.6x the finger's travel, relative to the picture (DOS mouse space is ~640 units wide)
            float k = 1.6f * 640f / Math.max(1, screen.getWidth());
            fracX += dx * k; fracY += dy * k;
            int ix = (int) fracX, iy = (int) fracY;
            fracX -= ix; fracY -= iy;
            if (ix != 0 || iy != 0) Emu.nativeMouseMove(ix, iy);
        } else if (fingers <= 1) {
            boolean quick = System.currentTimeMillis() - mouseDownTime < 280 && mouseMoved < 14;
            if (quick) {
                int btn = twoFingerTap ? Emu.MOUSE_RIGHT : Emu.MOUSE_LEFT;
                mouseButton(btn, true);
                ui.postDelayed(() -> mouseButton(btn, false), 60);
            }
            trackPointer = -1;
            twoFingerTap = false;
        }
    }

    // ================================================================ controls / keyboard / edit mode

    @Override
    public String labelFor(Layout.Ctl c) {
        if (c.label != null && !c.label.isEmpty()) return c.label;
        String first = c.keys.isEmpty() ? "" : c.keys.get(0);
        if ("SlotNext".equals(first)) return "Slot " + slot + " ▶";
        if ("SlotPrev".equals(first)) return "◀ Slot " + slot;
        StringBuilder sb = new StringBuilder();
        for (String k : c.keys) { if (sb.length() > 0) sb.append('+'); sb.append(Keys.label(k)); }
        return sb.toString();
    }

    private void setKeyboard(boolean on) {
        if (on && controls.isEditing()) return;
        kbdOpen = on;
        if (!on) keyboard.releaseAll();
        sizeKeyboard();
        keyboard.setVisibility(on ? View.VISIBLE : View.GONE);
        kbdButton.setBackground(Ui.rounded(on ? Ui.BLUE : 0xBF141832, Ui.LINE, Ui.dp(this, 10), Ui.dp(this, 1)));
        controls.setSuppressed(on);
        fitScreen();
    }

    private void setEditing(boolean on) {
        if (on && kbdOpen) setKeyboard(false);
        controls.setEditing(on);
        editbar.setVisibility(on ? View.VISIBLE : View.GONE);
        topbar.setVisibility(on ? View.GONE : View.VISIBLE);
        if (on) {
            opacitySeek.setProgress(Math.round(layout.opacity * 100) - 10);
            hapticsCheck.setChecked(layout.haptics);
        } else {
            saveLayout();
        }
    }

    private void saveLayout() { store.saveLayout(gameId, layout.toJson()); }

    private SeekBar opacitySeek;
    private CheckBox hapticsCheck;

    private LinearLayout buildEditBar() {
        LinearLayout bar = Ui.column(this);
        bar.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        bar.setBackground(Ui.rounded(0xF2161A33, Ui.LINE, Ui.dp(this, 12), Ui.dp(this, 1)));
        bar.addView(Ui.actions(this,
                Ui.button(this, "＋ Button", Ui.Style.NORMAL, v -> {
                    Layout.Ctl c = Layout.Ctl.button(0.5f, 0.5f, 15, "circle", "Space");
                    controls.controls().add(c);
                    controls.selected = c;
                    controls.invalidate();
                    editControl(c);
                }),
                Ui.button(this, "＋ D-pad", Ui.Style.NORMAL, v -> {
                    controls.controls().add(Layout.Ctl.dpad(0.5f, 0.5f, 38));
                    controls.invalidate();
                }),
                Ui.button(this, "＋ Save/Load", Ui.Style.NORMAL, v -> {
                    boolean land = root.getWidth() > root.getHeight();
                    float y = land ? 0.09f : 0.45f;
                    float[] xs = land ? new float[]{0.33f, 0.45f, 0.57f} : new float[]{0.42f, 0.62f, 0.82f};
                    float size = land ? 9 : 12;
                    List<Layout.Ctl> list = controls.controls();
                    list.add(Layout.Ctl.button(xs[0], y, size, "pill", "SlotNext"));
                    list.add(Layout.Ctl.button(xs[1], y, size, "square", "StateSave"));
                    list.add(Layout.Ctl.button(xs[2], y, size, "square", "StateLoad"));
                    controls.invalidate();
                    Ui.toast(this, "Added Slot / Save / Load buttons", false);
                })));
        bar.addView(Ui.actions(this,
                Ui.button(this, "Reset", Ui.Style.GHOST, v -> Ui.confirm(this,
                        "Reset the controls for this screen orientation to the defaults?", "Reset", () -> {
                            layout.reset(root.getWidth() > root.getHeight());
                            controls.selected = null;
                            controls.invalidate();
                        })),
                Ui.button(this, "Done", Ui.Style.PRIMARY, v -> setEditing(false))));
        LinearLayout slim = Ui.row(this);
        slim.addView(Ui.text(this, "Opacity", 13, Ui.DIM));
        opacitySeek = Ui.seek(this, 10, 100, Math.round(layout.opacity * 100), v -> { layout.opacity = v / 100f; controls.invalidate(); });
        slim.addView(opacitySeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hapticsCheck = Ui.check(this, "Vibrate", layout.haptics);
        hapticsCheck.setOnCheckedChangeListener((cb, on) -> layout.haptics = on);
        slim.addView(hapticsCheck);
        bar.addView(slim);
        TextView tip = Ui.text(this, "Drag to move · tap a control to change its key, size or shape", 12, Ui.DIM);
        tip.setGravity(Gravity.CENTER);
        bar.addView(tip);
        return bar;
    }

    @Override
    public void editControl(Layout.Ctl c) {
        LinearLayout body = Ui.column(this);
        AlertDialog[] dlg = new AlertDialog[1];
        Button del = Ui.button(this, "Delete", Ui.Style.DANGER, v -> {
            controls.controls().remove(c);
            controls.selected = null;
            controls.invalidate();
            dlg[0].dismiss();
        });
        Button done = Ui.button(this, "Done", Ui.Style.PRIMARY, v -> dlg[0].dismiss());
        if (c.isDpad()) {
            String[][] schemes = new String[Keys.DPAD_SCHEMES.length][];
            for (int i = 0; i < schemes.length; i++) schemes[i] = new String[]{Keys.DPAD_SCHEMES[i][0], Keys.DPAD_SCHEMES[i][1]};
            body.addView(Ui.heading(this, "D-pad"));
            body.addView(Ui.field(this, "Sends", Ui.spinner(this, schemes, c.scheme, v -> { c.scheme = v; controls.invalidate(); })));
            body.addView(Ui.field(this, "Size", Ui.seek(this, 20, 70, Math.round(c.size), v -> { c.size = v; controls.invalidate(); })));
            CheckBox diag = Ui.check(this, "Allow diagonals (8-way)", c.diag);
            diag.setOnCheckedChangeListener((cb, on) -> c.diag = on);
            body.addView(diag);
        } else {
            String[][] keys = Ui.pairs(Keys.pickerEntries());
            String[][] keysNone = new String[keys.length + 1][];
            keysNone[0] = new String[]{"", "— none —"};
            System.arraycopy(keys, 0, keysNone, 1, keys.length);
            String[] cur = {c.keys.size() > 0 ? c.keys.get(0) : "Space", c.keys.size() > 1 ? c.keys.get(1) : "", c.keys.size() > 2 ? c.keys.get(2) : ""};
            Runnable sync = () -> {
                c.keys.clear();
                for (String k : cur) if (!k.isEmpty()) c.keys.add(k);
                controls.invalidate();
            };
            body.addView(Ui.heading(this, "Button"));
            body.addView(Ui.field(this, "Key", Ui.spinner(this, keys, cur[0], v -> { cur[0] = v; sync.run(); })));
            body.addView(Ui.actions(this,
                    Ui.field(this, "+ key (combo)", Ui.spinner(this, keysNone, cur[1], v -> { cur[1] = v; sync.run(); })),
                    Ui.field(this, "+ key", Ui.spinner(this, keysNone, cur[2], v -> { cur[2] = v; sync.run(); }))));
            EditText label = Ui.input(this, c.label, "Automatic");
            label.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int d) { c.label = s.toString(); controls.invalidate(); }
                @Override public void afterTextChanged(android.text.Editable s) { }
            });
            body.addView(Ui.field(this, "Label", label));
            String[][] shapes = {{"circle", "Round"}, {"square", "Square"}, {"pill", "Wide"}};
            body.addView(Ui.actions(this,
                    Ui.field(this, "Shape", Ui.spinner(this, shapes, c.shape, v -> { c.shape = v; controls.invalidate(); })),
                    Ui.field(this, "Size", Ui.seek(this, 6, 34, Math.round(c.size), v -> { c.size = v; controls.invalidate(); }))));
            CheckBox toggle = Ui.check(this, "Toggle (tap to hold, tap again to release)", c.toggle);
            toggle.setOnCheckedChangeListener((cb, on) -> { c.toggle = on; c.latched = false; });
            body.addView(toggle);
        }
        body.addView(Ui.actions(this, del, done));
        dlg[0] = Ui.sheet(this, body);
        dlg[0].setOnDismissListener(d -> { controls.selected = null; controls.invalidate(); hideSystemUi(); });
        if (dlg[0].getWindow() != null) {
            dlg[0].getWindow().setGravity(Gravity.END);
            dlg[0].getWindow().setDimAmount(0.2f);
        }
        dlg[0].show();
    }

    // ================================================================ save states

    private void selectSlot(int n) {
        slot = ((n - 1 + 10) % 10) + 1;
        try { settings.put("slot", slot); } catch (Exception ignored) { }
        store.saveSettings(gameId, settings);
        controls.invalidate();
        long t = store.stateTime(gameId, slot);
        Ui.toast(this, "Slot " + slot + (t > 0 ? " · saved " + Ui.timeAgo(t) : " · empty"), false);
    }

    private void stateAction(int code) {
        if (code == Keys.STATE_SAVE) saveState(slot);
        else if (code == Keys.STATE_LOAD) loadState(slot);
        else if (code == Keys.SLOT_NEXT) selectSlot(slot + 1);
        else if (code == Keys.SLOT_PREV) selectSlot(slot - 1);
        else if (code <= Keys.SLOT_BASE - 1 && code >= Keys.SLOT_BASE - 10) selectSlot(Keys.SLOT_BASE - code);
    }

    private void saveState(int n) {
        if (!started || stateBusy) return;
        stateBusy = true;
        store.statesDir(gameId).mkdirs();
        Emu.nativeState(Emu.STATE_SAVE, n, store.stateFile(gameId, n).getAbsolutePath());
    }

    private void loadState(int n) {
        if (!started || stateBusy) return;
        if (!store.stateFile(gameId, n).isFile()) { Ui.toast(this, "Slot " + n + " is empty", false); return; }
        stateBusy = true;
        releaseAllInput();
        Emu.nativeState(Emu.STATE_LOAD, n, store.stateFile(gameId, n).getAbsolutePath());
    }

    @Override
    public void onStateDone(int op, int n, boolean ok, String error, int[] thumb) {
        stateBusy = false;
        if (!ok) {
            Ui.toast(this, (op == Emu.STATE_SAVE ? "Save failed: " : "Load failed: ") + error, true);
            return;
        }
        if (op == Emu.STATE_SAVE) {
            try {
                JSONObject info = new JSONObject();
                info.put("time", System.currentTimeMillis());
                info.put("size", store.stateFile(gameId, n).length());
                GameStore.writeJson(store.stateInfo(gameId, n), info);
                if (thumb != null) {
                    Bitmap bm = Bitmap.createBitmap(thumb, 160, 120, Bitmap.Config.ARGB_8888);
                    try (OutputStream out = new FileOutputStream(store.stateThumb(gameId, n))) {
                        bm.compress(Bitmap.CompressFormat.JPEG, 75, out);
                    }
                }
            } catch (Exception ignored) { }
            haptic();
            Ui.toast(this, "Saved to slot " + n, false);
        } else {
            haptic();
            Ui.toast(this, "Loaded slot " + n, false);
        }
    }

    // ================================================================ menu

    private void openMenu() {
        if (menuOpen || quitting) return;
        menuOpen = true;
        releaseAllInput();
        if (started) Emu.nativePause(true);

        LinearLayout body = Ui.column(this);
        AlertDialog[] dlg = new AlertDialog[1];
        Runnable close = () -> dlg[0].dismiss();
        body.addView(Ui.heading(this, meta.optString("name")));
        body.addView(Ui.actions(this,
                Ui.button(this, "Resume", Ui.Style.PRIMARY, v -> close.run()),
                Ui.button(this, "Edit controls", Ui.Style.NORMAL, v -> { close.run(); setEditing(true); })));

        // save states
        body.addView(Ui.text(this, "Save states", 13, Ui.DIM));
        LinearLayout grid = Ui.column(this);
        Button saveBtn = Ui.button(this, "", Ui.Style.PRIMARY, null);
        Button loadBtn = Ui.button(this, "", Ui.Style.NORMAL, null);
        View[] cells = new View[10];
        Runnable refresh = () -> {
            for (int i = 0; i < 10; i++) cells[i].setBackground(Ui.rounded(Ui.BG, i + 1 == slot ? Ui.ACCENT : Ui.LINE, Ui.dp(this, 8), Ui.dp(this, 2)));
            saveBtn.setText("Save to slot " + slot);
            loadBtn.setText("Load slot " + slot);
            boolean has = store.stateFile(gameId, slot).isFile();
            loadBtn.setEnabled(has);
            loadBtn.setAlpha(has ? 1f : 0.4f);
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(this);
            for (int c = 0; c < 5; c++) {
                int n = r * 5 + c + 1;
                LinearLayout cell = Ui.column(this);
                cell.setPadding(Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
                long t = store.stateTime(gameId, n);
                File thumbFile = store.stateThumb(gameId, n);
                View img;
                if (t > 0 && thumbFile.isFile()) {
                    ImageView iv = new ImageView(this);
                    iv.setImageBitmap(BitmapFactory.decodeFile(thumbFile.getAbsolutePath()));
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    img = iv;
                } else {
                    TextView tv = Ui.text(this, t > 0 ? "saved" : "empty", 11, Ui.DIM);
                    tv.setGravity(Gravity.CENTER);
                    img = tv;
                }
                cell.addView(img, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
                TextView cap = Ui.text(this, n + (t > 0 ? " " + Ui.timeAgo(t) : ""), 10, Ui.DIM);
                cap.setSingleLine(true);
                cap.setTypeface(Typeface.DEFAULT_BOLD);
                cell.addView(cap);
                cell.setOnClickListener(v -> {
                    slot = n;
                    try { settings.put("slot", slot); } catch (Exception ignored) { }
                    store.saveSettings(gameId, settings);
                    refresh.run();
                });
                cells[n - 1] = cell;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
                row.addView(cell, lp);
            }
            grid.addView(row);
        }
        body.addView(grid);
        saveBtn.setOnClickListener(v -> {
            int n = slot;
            if (store.stateFile(gameId, n).isFile()) {
                Ui.confirm(this, "Overwrite slot " + n + "?", "Overwrite", () -> { close.run(); saveState(n); });
            } else {
                close.run();
                saveState(n);
            }
        });
        loadBtn.setOnClickListener(v -> { close.run(); loadState(slot); });
        body.addView(Ui.actions(this, saveBtn, loadBtn));
        refresh.run();

        body.addView(Ui.actions(this,
                Ui.button(this, kbdOpen ? "Hide keyboard" : "Show keyboard", Ui.Style.NORMAL, v -> { close.run(); setKeyboard(!kbdOpen); })));
        body.addView(Ui.field(this, "CPU speed", Ui.spinner(this, LibraryActivity.CPU, settings.optString("cycles"), v -> {
            putSetting("cycles", v);
            Emu.nativeSetOption("dosbox_pure_cycles", v);
        })));
        body.addView(Ui.field(this, "Touch mouse", Ui.spinner(this, LibraryActivity.MOUSE, settings.optString("mouse"), v -> {
            putSetting("mouse", v);
            Emu.nativeSetOption("dosbox_pure_mouse_input", "tap".equals(v) ? "direct" : "virtual");
        })));
        body.addView(Ui.field(this, "Screen", Ui.spinner(this, LibraryActivity.ASPECT, settings.optString("aspect"), v -> {
            putSetting("aspect", v);
            fitScreen();
        })));
        body.addView(Ui.field(this, "Scaling", Ui.spinner(this, LibraryActivity.FILTER, settings.optString("filter"), v -> {
            putSetting("filter", v);
            Emu.nativeSetScale("smooth".equals(v) ? 1 : 2);
        })));
        CheckBox hide = Ui.check(this, "Hide on-screen controls", layout.hidden);
        hide.setOnCheckedChangeListener((cb, on) -> { layout.hidden = on; saveLayout(); controls.invalidate(); });
        body.addView(hide);
        body.addView(Ui.actions(this, Ui.button(this, "Quit to library", Ui.Style.DANGER, v -> { close.run(); quitToLibrary(); })));

        dlg[0] = Ui.sheet(this, body);
        dlg[0].setOnDismissListener(d -> {
            menuOpen = false;
            hideSystemUi();
            if (started && !quitting) Emu.nativePause(false);
        });
        dlg[0].show();
    }

    private void putSetting(String k, String v) {
        try { settings.put(k, v); } catch (Exception ignored) { }
        store.saveSettings(gameId, settings);
    }
}
