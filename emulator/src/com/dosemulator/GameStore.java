package com.dosemulator;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * On-device game storage, the same layout as the old app:
 * <pre>
 * filesDir/games/&lt;id&gt;/meta.json      {id, name, root, exes[], added}
 *                     settings.json  {exe, args, cycles, aspect, mouse, filter, slot}
 *                     layout.json    on-screen controls
 *                     files/&lt;ROOT&gt;/   the game; mounted as C:, so it is C:\&lt;ROOT&gt;
 *                     states/slotN.dst (+ slotN.json, slotN.jpg)
 * </pre>
 * Files are plain JSON (not SharedPreferences) because the player runs in its own process.
 */
public final class GameStore {
    public interface Progress { void update(String msg); }

    public final File gamesDir;
    private final Context ctx;

    public GameStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        gamesDir = new File(ctx.getFilesDir(), "games");
        gamesDir.mkdirs();
    }

    public File gameDir(String id) { return new File(gamesDir, id); }
    public File filesDir(String id) { return new File(gameDir(id), "files"); }
    public File statesDir(String id) { return new File(gameDir(id), "states"); }

    // ------------------------------------------------------------ games

    public List<JSONObject> listGames() {
        List<JSONObject> list = new ArrayList<>();
        File[] dirs = gamesDir.listFiles();
        if (dirs != null) for (File d : dirs) {
            JSONObject m = readMeta(d.getName());
            if (m != null) list.add(m);
        }
        Collections.sort(list, (a, b) -> a.optString("name").compareToIgnoreCase(b.optString("name")));
        return list;
    }

    public JSONObject readMeta(String id) { return readJson(new File(gameDir(id), "meta.json")); }

    public boolean renameGame(String id, String name) {
        JSONObject m = readMeta(id);
        if (m == null) return false;
        try {
            m.put("name", name);
            writeJson(new File(gameDir(id), "meta.json"), m);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void deleteGame(String id) {
        File d = gameDir(id);
        if (isInside(gamesDir, d)) deleteRecursive(d);
    }

    public static List<String> exes(JSONObject meta) {
        List<String> out = new ArrayList<>();
        JSONArray a = meta.optJSONArray("exes");
        if (a != null) for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    // ------------------------------------------------------------ settings / layout

    public JSONObject settings(String id) {
        JSONObject s = readJson(new File(gameDir(id), "settings.json"));
        if (s == null) s = new JSONObject();
        try {
            if (!s.has("args")) s.put("args", "");
            if (!s.has("cycles")) s.put("cycles", "auto");
            if (!s.has("aspect")) s.put("aspect", "4:3");
            if (!s.has("mouse")) s.put("mouse", "off");
            if (!s.has("filter")) s.put("filter", "sharp");
            if (!s.has("slot")) s.put("slot", 1);
        } catch (Exception ignored) {
        }
        return s;
    }

    public void saveSettings(String id, JSONObject s) {
        try { writeJson(new File(gameDir(id), "settings.json"), s); } catch (IOException ignored) { }
    }

    public JSONObject layout(String id) { return readJson(new File(gameDir(id), "layout.json")); }

    public void saveLayout(String id, JSONObject layout) {
        File f = new File(gameDir(id), "layout.json");
        if (layout == null) { f.delete(); return; }
        try { writeJson(f, layout); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------ save states

    public File stateFile(String id, int slot) { return new File(statesDir(id), "slot" + slot + ".dst"); }
    public File stateInfo(String id, int slot) { return new File(statesDir(id), "slot" + slot + ".json"); }
    public File stateThumb(String id, int slot) { return new File(statesDir(id), "slot" + slot + ".jpg"); }

    /** Saved-at time in ms, or 0 if the slot is empty. */
    public long stateTime(String id, int slot) {
        if (!stateFile(id, slot).isFile()) return 0;
        JSONObject info = readJson(stateInfo(id, slot));
        return info != null ? info.optLong("time", stateFile(id, slot).lastModified()) : stateFile(id, slot).lastModified();
    }

    // ------------------------------------------------------------ import

    public JSONObject importTree(Uri tree, Progress p) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        String rootDocId = DocumentsContract.getTreeDocumentId(tree);
        String name = queryName(DocumentsContract.buildDocumentUriUsingTree(tree, rootDocId));
        if (name == null) name = "GAME";
        String id = newId();
        String root = dosName(name);
        File dest = new File(filesDir(id), root);
        dest.mkdirs();
        try {
            copyTree(cr, tree, rootDocId, dest, new int[]{0}, p);
            return finishImport(id, name, root);
        } catch (Exception e) {
            deleteRecursive(gameDir(id));
            throw e;
        }
    }

    private void copyTree(ContentResolver cr, Uri tree, String docId, File dest, int[] count, Progress p) throws IOException {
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
                    copyTree(cr, tree, childId, out, count, p);
                } else {
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, childId);
                    try (InputStream in = cr.openInputStream(doc)) {
                        copy(in, out);
                    }
                    count[0]++;
                    p.update("Copied " + count[0] + " files… " + childName);
                }
            }
        }
    }

    public JSONObject importUris(List<Uri> uris, Progress p) throws Exception {
        if (uris.isEmpty()) throw new IOException("No files selected");
        ContentResolver cr = ctx.getContentResolver();
        List<String> names = new ArrayList<>();
        for (Uri u : uris) {
            String n = safeName(queryName(u));
            names.add(n == null ? "FILE" + names.size() : n);
        }
        String id = newId();
        try {
            if (uris.size() == 1 && names.get(0).toLowerCase(Locale.ROOT).endsWith(".zip")) {
                String zipName = names.get(0).replaceAll("(?i)\\.zip$", "");
                File tmp = new File(gameDir(id), "tmp");
                tmp.mkdirs();
                try (InputStream in = cr.openInputStream(uris.get(0))) {
                    unzip(in, tmp, p);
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
                File dest = new File(filesDir(id), root);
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
            File dest = new File(filesDir(id), root);
            dest.mkdirs();
            for (int i = 0; i < uris.size(); i++) {
                p.update("Copying " + names.get(i));
                try (InputStream in = cr.openInputStream(uris.get(i))) {
                    copy(in, new File(dest, names.get(i)));
                }
            }
            return finishImport(id, display, root);
        } catch (Exception e) {
            deleteRecursive(gameDir(id));
            throw e;
        }
    }

    private void unzip(InputStream in, File dest, Progress p) throws IOException {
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
                    p.update("Extracted " + count + " files…");
                }
            }
        }
    }

    private JSONObject finishImport(String id, String name, String root) throws Exception {
        List<String> exes = new ArrayList<>();
        walk(filesDir(id), "", (rel, f) -> {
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
        writeJson(new File(gameDir(id), "meta.json"), m);
        if (exes.size() == 1) {
            JSONObject s = settings(id);
            s.put("exe", exes.get(0));
            saveSettings(id, s);
        }
        return m;
    }

    // ------------------------------------------------------------ helpers

    private interface FileVisitor { void visit(String rel, File f); }

    private static void walk(File dir, String prefix, FileVisitor v) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (f.isDirectory()) walk(f, rel, v);
            else v.visit(rel, f);
        }
    }

    public static JSONObject readJson(File f) {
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

    public static void writeJson(File f, JSONObject o) throws IOException {
        f.getParentFile().mkdirs();
        File tmp = new File(f.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(o.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IOException("rename failed");
    }

    private String queryName(Uri u) {
        try (Cursor c = ctx.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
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
    static String dosName(String n) {
        String s = n.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (s.isEmpty()) s = "GAME";
        return s.length() > 8 ? s.substring(0, 8) : s;
    }

    private static String newId() { return "g" + System.currentTimeMillis(); }

    static boolean isInside(File dir, File f) {
        try {
            String d = dir.getCanonicalPath() + File.separator;
            return f.getCanonicalPath().startsWith(d);
        } catch (IOException e) {
            return false;
        }
    }

    private static void copy(InputStream in, File out) throws IOException {
        if (in == null) throw new IOException("Cannot open " + out.getName());
        try (OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
