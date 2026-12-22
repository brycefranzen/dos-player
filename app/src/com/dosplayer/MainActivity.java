package com.dosplayer;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends Activity {
    private static final String TAG = "DosPlayer";
    private static final String HOST = "appassets.androidplatform.net";
    private static final String BASE = "https://" + HOST;
    private static final int REQ_TREE = 1;
    private static final int REQ_FILES = 2;

    private WebView web;
    private File gamesDir;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER);

        gamesDir = new File(getFilesDir(), "games");
        gamesDir.mkdirs();

        web = new WebView(this);
        web.setBackgroundColor(0xFF000000);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.d(TAG, m.message() + " (" + m.sourceId() + ":" + m.lineNumber() + ")");
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        hideSystemUi();
        web.requestFocus();
        web.loadUrl(BASE + "/web/index.html");
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    protected void onPause() {
        // Let the page flush save files before the WebView gets paused.
        web.evaluateJavascript("window.onAppPause && window.onAppPause()", v -> web.onPause());
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        hideSystemUi();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.handleBack ? window.handleBack() : false", v -> {
            if (!"true".equals(v)) finish();
        });
    }

    private void js(String code) {
        ui.post(() -> web.evaluateJavascript(code, null));
    }

    // ---------------------------------------------------------------- asset/game server

    private class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (!HOST.equals(u.getHost())) return null;
            String path = u.getPath();
            if (path == null) return notFound();
            try {
                if (path.startsWith("/web/")) {
                    return ok(path, getAssets().open(path.substring(1)));
                }
                if (path.startsWith("/games/")) {
                    File f = new File(gamesDir, path.substring("/games/".length()));
                    if (!isInside(gamesDir, f) || !f.isFile()) return notFound();
                    return ok(path, new FileInputStream(f));
                }
            } catch (IOException e) {
                return notFound();
            }
            return notFound();
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            return !HOST.equals(req.getUrl().getHost());
        }
    }

    private static Map<String, String> headers() {
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-cache");
        h.put("Access-Control-Allow-Origin", "*");
        return h;
    }

    private static WebResourceResponse ok(String path, InputStream in) {
        return new WebResourceResponse(mime(path), null, 200, "OK", headers(), in);
    }

    private static WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers(),
                new ByteArrayInputStream(new byte[0]));
    }

    private static String mime(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".wasm")) return "application/wasm";
        if (p.endsWith(".js") && !p.endsWith(".wasm.js")) return "application/javascript";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    private static boolean isInside(File dir, File f) {
        try {
            String d = dir.getCanonicalPath() + File.separator;
            return f.getCanonicalPath().startsWith(d);
        } catch (IOException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- JS bridge

    private class Bridge {
        @JavascriptInterface
        public String listGames() {
            JSONArray arr = new JSONArray();
            File[] dirs = gamesDir.listFiles();
            if (dirs == null) return "[]";
            List<JSONObject> list = new ArrayList<>();
            for (File d : dirs) {
                JSONObject m = readMeta(d.getName());
                if (m != null) list.add(m);
            }
            Collections.sort(list, (a, b) -> a.optString("name").compareToIgnoreCase(b.optString("name")));
            for (JSONObject m : list) arr.put(m);
            return arr.toString();
        }

        @JavascriptInterface
        public String getManifest(String id) {
            File root = new File(gamesDir, id + "/files");
            if (!isInside(gamesDir, root)) return "[]";
            JSONArray arr = new JSONArray();
            walk(root, "", (rel, f) -> {
                try {
                    arr.put(new JSONObject().put("p", rel).put("s", f.length()));
                } catch (Exception ignored) {
                }
            });
            return arr.toString();
        }

        @JavascriptInterface
        public void importFolder() {
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                startActivityForResult(i, REQ_TREE);
            });
        }

        @JavascriptInterface
        public void importFiles() {
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, REQ_FILES);
            });
        }

        @JavascriptInterface
        public boolean deleteGame(String id) {
            File d = new File(gamesDir, id);
            if (!isInside(gamesDir, d)) return false;
            deleteRecursive(d);
            return true;
        }

        @JavascriptInterface
        public boolean renameGame(String id, String name) {
            JSONObject m = readMeta(id);
            if (m == null) return false;
            try {
                m.put("name", name);
                writeMeta(id, m);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        /** Writes a file produced by the game (e.g. a save) back into the game's folder. */
        @JavascriptInterface
        public boolean writeFile(String id, String rel, String b64) {
            File f = new File(gamesDir, id + "/files/" + rel);
            if (!isInside(new File(gamesDir, id + "/files"), f)) return false;
            try {
                f.getParentFile().mkdirs();
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                try (OutputStream out = new FileOutputStream(f)) {
                    out.write(data);
                }
                return true;
            } catch (Exception e) {
                Log.e(TAG, "writeFile " + rel, e);
                return false;
            }
        }

        // ---- save states: games/<id>/states/slotN.dps (+ slotN.json with time + thumbnail)
        private OutputStream stateOut;
        private File stateTmp, stateFinal;

        @JavascriptInterface
        public boolean beginState(String id, int slot) {
            abortState();
            File dir = new File(gamesDir, id + "/states");
            if (!isInside(gamesDir, dir) || slot < 1 || slot > 10) return false;
            dir.mkdirs();
            stateFinal = new File(dir, "slot" + slot + ".dps");
            stateTmp = new File(dir, "slot" + slot + ".tmp");
            try {
                stateOut = new FileOutputStream(stateTmp);
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean appendState(String b64) {
            if (stateOut == null) return false;
            try {
                stateOut.write(Base64.decode(b64, Base64.DEFAULT));
                return true;
            } catch (IOException e) {
                abortState();
                return false;
            }
        }

        @JavascriptInterface
        public boolean endState(String infoJson) {
            if (stateOut == null) return false;
            try {
                stateOut.close();
                stateOut = null;
                if (!stateTmp.renameTo(stateFinal)) return false;
                File info = new File(stateFinal.getParentFile(), stateFinal.getName().replace(".dps", ".json"));
                try (OutputStream out = new FileOutputStream(info)) {
                    out.write(infoJson.getBytes(StandardCharsets.UTF_8));
                }
                return true;
            } catch (IOException e) {
                abortState();
                return false;
            }
        }

        private void abortState() {
            if (stateOut != null) {
                try { stateOut.close(); } catch (IOException ignored) { }
                stateOut = null;
            }
            if (stateTmp != null) stateTmp.delete();
        }

        @JavascriptInterface
        public String listStates(String id) {
            JSONArray arr = new JSONArray();
            File dir = new File(gamesDir, id + "/states");
            if (!isInside(gamesDir, dir)) return "[]";
            for (int slot = 1; slot <= 10; slot++) {
                File info = new File(dir, "slot" + slot + ".json");
                if (!info.isFile() || !new File(dir, "slot" + slot + ".dps").isFile()) continue;
                try (InputStream in = new FileInputStream(info)) {
                    byte[] b = new byte[(int) info.length()];
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
                    arr.put(new JSONObject(new String(b, StandardCharsets.UTF_8)).put("slot", slot));
                } catch (Exception ignored) {
                }
            }
            return arr.toString();
        }

        @JavascriptInterface
        public boolean deleteState(String id, int slot) {
            File dir = new File(gamesDir, id + "/states");
            if (!isInside(gamesDir, dir)) return false;
            new File(dir, "slot" + slot + ".json").delete();
            return new File(dir, "slot" + slot + ".dps").delete();
        }

        @JavascriptInterface
        public void haptic() {
            ui.post(() -> web.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING));
        }
    }

    // ---------------------------------------------------------------- import

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            js("window.onImportCancel && onImportCancel()");
            return;
        }
        if (requestCode == REQ_TREE) {
            Uri tree = data.getData();
            io.execute(() -> runImport(() -> importTree(tree)));
        } else if (requestCode == REQ_FILES) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            io.execute(() -> runImport(() -> importUris(uris)));
        }
    }

    private interface Importer {
        JSONObject run() throws Exception;
    }

    private void runImport(Importer imp) {
        try {
            JSONObject meta = imp.run();
            js("onImportDone(" + meta.toString() + ")");
        } catch (Exception e) {
            Log.e(TAG, "import failed", e);
            js("onImportError(" + JSONObject.quote(String.valueOf(e.getMessage())) + ")");
        }
    }

    private void progress(String msg) {
        js("window.onImportProgress && onImportProgress(" + JSONObject.quote(msg) + ")");
    }

    private JSONObject importTree(Uri tree) throws Exception {
        ContentResolver cr = getContentResolver();
        String rootDocId = DocumentsContract.getTreeDocumentId(tree);
        String name = queryName(DocumentsContract.buildDocumentUriUsingTree(tree, rootDocId));
        if (name == null) name = "GAME";
        String id = newId();
        String root = dosName(name);
        File dest = new File(gamesDir, id + "/files/" + root);
        dest.mkdirs();
        try {
            copyTree(cr, tree, rootDocId, dest, new int[]{0});
            return finishImport(id, name, root);
        } catch (Exception e) {
            deleteRecursive(new File(gamesDir, id));
            throw e;
        }
    }

    private void copyTree(ContentResolver cr, Uri tree, String docId, File dest, int[] count) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = cr.query(children, cols, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String childId = c.getString(0);
                String childName = safeName(c.getString(1));
                String mimeType = c.getString(2);
                if (childName == null) continue;
                File out = new File(dest, childName);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType)) {
                    out.mkdirs();
                    copyTree(cr, tree, childId, out, count);
                } else {
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, childId);
                    try (InputStream in = cr.openInputStream(doc)) {
                        copy(in, out);
                    }
                    count[0]++;
                    progress("Copied " + count[0] + " files… " + childName);
                }
            }
        }
    }

    private JSONObject importUris(List<Uri> uris) throws Exception {
        if (uris.isEmpty()) throw new IOException("No files selected");
        ContentResolver cr = getContentResolver();
        List<String> names = new ArrayList<>();
        for (Uri u : uris) {
            String n = safeName(queryName(u));
            names.add(n == null ? "FILE" + names.size() : n);
        }
        String id = newId();
        try {
            if (uris.size() == 1 && names.get(0).toLowerCase(Locale.ROOT).endsWith(".zip")) {
                String zipName = names.get(0).replaceAll("(?i)\\.zip$", "");
                File tmp = new File(gamesDir, id + "/tmp");
                tmp.mkdirs();
                try (InputStream in = cr.openInputStream(uris.get(0))) {
                    unzip(in, tmp);
                }
                // If the archive holds a single top-level folder, use it as the game folder.
                File[] top = tmp.listFiles();
                File src = tmp;
                String display = zipName;
                if (top != null && top.length == 1 && top[0].isDirectory()) {
                    src = top[0];
                    display = top[0].getName();
                }
                String root = dosName(display);
                File dest = new File(gamesDir, id + "/files/" + root);
                dest.getParentFile().mkdirs();
                if (!src.renameTo(dest)) throw new IOException("Could not move extracted files");
                deleteRecursive(tmp);
                return finishImport(id, zipName, root);
            }
            String base = names.get(0);
            for (String n : names) {
                String l = n.toLowerCase(Locale.ROOT);
                if (l.endsWith(".exe") || l.endsWith(".com") || l.endsWith(".bat")) {
                    base = n;
                    break;
                }
            }
            String display = base.replaceAll("\\.[^.]*$", "");
            String root = dosName(display);
            File dest = new File(gamesDir, id + "/files/" + root);
            dest.mkdirs();
            for (int i = 0; i < uris.size(); i++) {
                progress("Copying " + names.get(i));
                try (InputStream in = cr.openInputStream(uris.get(i))) {
                    copy(in, new File(dest, names.get(i)));
                }
            }
            return finishImport(id, display, root);
        } catch (Exception e) {
            deleteRecursive(new File(gamesDir, id));
            throw e;
        }
    }

    private void unzip(InputStream in, File dest) throws IOException {
        int count = 0;
        try (ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                File out = new File(dest, e.getName());
                if (!isInside(dest, out)) continue;
                if (e.isDirectory()) {
                    out.mkdirs();
                } else {
                    out.getParentFile().mkdirs();
                    try (OutputStream os = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = z.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    count++;
                    progress("Extracted " + count + " files…");
                }
            }
        }
    }

    private JSONObject finishImport(String id, String name, String root) throws Exception {
        File files = new File(gamesDir, id + "/files");
        List<String> exes = new ArrayList<>();
        walk(files, "", (rel, f) -> {
            String l = rel.toLowerCase(Locale.ROOT);
            if (l.endsWith(".exe") || l.endsWith(".com") || l.endsWith(".bat")) exes.add(rel);
        });
        if (exes.isEmpty()) throw new IOException("No .EXE, .COM or .BAT file found in the selection");
        Collections.sort(exes, (a, b) -> {
            int da = a.split("/").length, db = b.split("/").length;
            return da != db ? da - db : a.compareToIgnoreCase(b);
        });
        JSONObject m = new JSONObject();
        m.put("id", id);
        m.put("name", name);
        m.put("root", root);
        m.put("exes", new JSONArray(exes));
        m.put("added", System.currentTimeMillis());
        writeMeta(id, m);
        return m;
    }

    // ---------------------------------------------------------------- helpers

    private interface FileVisitor {
        void visit(String rel, File f);
    }

    private static void walk(File dir, String prefix, FileVisitor v) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (f.isDirectory()) walk(f, rel, v);
            else v.visit(rel, f);
        }
    }

    private JSONObject readMeta(String id) {
        File f = new File(gamesDir, id + "/meta.json");
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return new JSONObject(new String(b, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private void writeMeta(String id, JSONObject m) throws IOException {
        try (OutputStream out = new FileOutputStream(new File(gamesDir, id + "/meta.json"))) {
            out.write(m.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private String queryName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        String last = u.getLastPathSegment();
        if (last == null) return null;
        int slash = last.lastIndexOf('/');
        return slash >= 0 ? last.substring(slash + 1) : last;
    }

    private static String safeName(String n) {
        if (n == null) return null;
        n = n.replace('/', '_').replace('\\', '_').trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) return null;
        return n;
    }

    /** An 8-character, DOS-safe folder name used as the game's directory on drive C:. */
    private static String dosName(String n) {
        String s = n.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (s.isEmpty()) s = "GAME";
        return s.length() > 8 ? s.substring(0, 8) : s;
    }

    private static String newId() {
        return "g" + System.currentTimeMillis();
    }

    private static void copy(InputStream in, File out) throws IOException {
        if (in == null) throw new IOException("Cannot open " + out.getName());
        try (OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
