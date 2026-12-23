package com.dosemulator;

import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

/** JNI bridge to libdosemu.so (DOSBox Pure core + native frontend). Callbacks arrive on the UI thread. */
public final class Emu {
    static { System.loadLibrary("dosemu"); }

    public static final int STATE_SAVE = 1, STATE_LOAD = 2;
    public static final int MOUSE_LEFT = 0, MOUSE_RIGHT = 1, MOUSE_MIDDLE = 2;

    public interface Listener {
        void onMessage(String msg, int level);
        void onVideo(int width, int height, float aspect);
        void onStateDone(int op, int slot, boolean ok, String error, int[] thumb);
        void onExit(String reason);
    }

    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static volatile Listener listener;

    public static void setListener(Listener l) { listener = l; }

    // ---- natives
    public static native boolean nativeStart(String contentPath, String systemDir, String saveDir, String[] options);
    public static native void nativeStop();
    public static native void nativeSetSurface(Surface surface);
    public static native void nativeSetScale(int scale);
    public static native void nativePause(boolean paused);
    public static native void nativeKey(int retroKey, boolean down);
    public static native void nativeMouseMove(int dx, int dy);
    public static native void nativeMouseButton(int button, boolean down);
    public static native void nativePointer(int x, int y, boolean pressed);
    public static native void nativeReleaseAll();
    public static native void nativeSetOption(String key, String value);
    public static native void nativeState(int op, int slot, String path);

    // ---- callbacks from native threads
    @SuppressWarnings("unused")
    private static void onMessage(String msg, int level) {
        ui.post(() -> { Listener l = listener; if (l != null) l.onMessage(msg, level); });
    }

    @SuppressWarnings("unused")
    private static void onVideo(int w, int h, float aspect) {
        ui.post(() -> { Listener l = listener; if (l != null) l.onVideo(w, h, aspect); });
    }

    @SuppressWarnings("unused")
    private static void onStateDone(int op, int slot, boolean ok, String error, int[] thumb) {
        ui.post(() -> { Listener l = listener; if (l != null) l.onStateDone(op, slot, ok, error, thumb); });
    }

    @SuppressWarnings("unused")
    private static void onExit(String reason) {
        ui.post(() -> { Listener l = listener; if (l != null) l.onExit(reason); });
    }

    private Emu() { }
}
