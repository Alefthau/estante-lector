package com.alefthau.estante;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ConsoleMessage;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Estante · contenedor Android.
 *
 * Carga la app web (carpeta assets/www, copia de /app) dentro de un WebView
 * desde un origen HTTPS virtual (https://appassets.androidplatform.net/)
 * interceptando las peticiones con shouldInterceptRequest. Así IndexedDB
 * funciona (origen seguro) y no hace falta red para abrir la app.
 */
public class MainActivity extends Activity {

    private static final String TAG = "Estante";
    /** Host virtual reservado por Android para servir assets locales por HTTPS. */
    private static final String HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + HOST + "/index.html";
    private static final String ASSET_ROOT = "www";
    private static final String UA_MARCA = " EstanteAndroid/2.0";
    private static final int REQ_FILE = 1001;
    private static final int REQ_DIR = 1002;
    private static final int REQ_DL_DIR = 1003;
    /** Extensiones que la app sabe leer (v2.0 añade TXT, MD, RTF y AZW3 sin DRM; los Kindle .azw/.kfx y los AZW3 con DRM quedan fuera). */
    private static final String[] BOOK_EXT = { ".epub", ".pdf", ".cbz", ".cbr", ".docx", ".doc", ".mobi", ".fb2", ".txt", ".md", ".markdown", ".rtf", ".azw3" };
    private static final int MAX_DEPTH = 12;
    private static final int MAX_FILES = 3000;
    private static final int MAX_CHUNK = 1024 * 1024;

    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private boolean backPending;

    /** Un libro encontrado al recorrer la carpeta elegida. */
    private static final class FolderFile {
        final String name;
        final String path;
        final long size;
        final Uri uri;
        FolderFile(String name, String path, long size, Uri uri) {
            this.name = name; this.path = path; this.size = size; this.uri = uri;
        }
    }

    private final Object folderLock = new Object();
    private List<FolderFile> folderFiles = new ArrayList<FolderFile>();
    private final Map<Integer, FileInputStream> openStreams = new HashMap<Integer, FileInputStream>();

    /** Flujos abiertos por URI (lectura perezosa de los libros guardados en su carpeta). */
    private final Object uriLock = new Object();
    private final Map<String, FileInputStream> uriStreams = new HashMap<String, FileInputStream>();

    /** Carpeta elegida para copias de seguridad y libros descargados de la nube. */
    private SharedPreferences prefs;
    private Uri dlTree;
    private String dlName = "";
    private boolean dlEnabled = true;

    /** Orden pendiente del widget («book:<id>» o «notes») para cuando la página esté lista. */
    private String pendingOpen;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window w = getWindow();
        w.setStatusBarColor(getResources().getColor(R.color.paper));
        w.setNavigationBarColor(getResources().getColor(R.color.paper));
        if (Build.VERSION.SDK_INT >= 26) {
            int flags = w.getDecorView().getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(flags);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(getResources().getColor(R.color.paper));
        root.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        webView = new WebView(this);
        webView.setBackgroundColor(getResources().getColor(R.color.paper));
        root.addView(webView, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(false);
        s.setUserAgentString(s.getUserAgentString() + UA_MARCA);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return intercept(request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                deliverPendingOpen();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (u == null) return true;
                if (HOST.equals(u.getHost())) return false;
                String scheme = u.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme) || "mailto".equals(scheme) || "tel".equals(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, u));
                    } catch (Exception e) {
                        Log.w(TAG, "No se pudo abrir el enlace: " + u, e);
                    }
                }
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                return openFileChooser(callback, params);
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                Log.d(TAG, "JS " + cm.messageLevel() + ": " + cm.message() + " (" + cm.sourceId() + ":" + cm.lineNumber() + ")");
                return true;
            }
        });

        // Puente para importar una carpeta entera (con sus subcarpetas) desde el selector nativo,
        // leer libros desde su carpeta, guardar copias/descargas y actualizar el widget.
        webView.addJavascriptInterface(new FolderBridge(), "EstanteAndroid");

        prefs = getSharedPreferences("estante", MODE_PRIVATE);
        String savedUri = prefs.getString("dl_uri", "");
        if (savedUri != null && savedUri.length() > 0) {
            try { dlTree = Uri.parse(savedUri); } catch (Exception ignore) { dlTree = null; }
        }
        dlName = prefs.getString("dl_name", "");
        dlEnabled = prefs.getBoolean("dl_enabled", true);
        handleOpenIntent(getIntent());

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(START_URL);
        }
    }

    /* ---------- abrir un libro o las notas desde el widget ---------- */

    private void handleOpenIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri u = intent.getData();
        if (!"estante".equals(u.getScheme())) return;
        String host = u.getHost();
        if ("notes".equals(host)) {
            pendingOpen = "notes";
        } else if ("book".equals(host)) {
            String seg = u.getLastPathSegment();
            if (seg != null && seg.length() > 0) pendingOpen = "book:" + seg;
        }
    }

    private void deliverPendingOpen() {
        final String p = pendingOpen;
        if (p == null || webView == null) return;
        pendingOpen = null;
        String js;
        if ("notes".equals(p)) {
            js = "window.__estanteOpen && window.__estanteOpen('notes','');";
        } else if (p.startsWith("book:")) {
            String id = p.substring(5);
            js = "window.__estanteOpen && window.__estanteOpen('book'," + JSONObject.quote(id) + ");";
        } else return;
        webView.evaluateJavascript(js, null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOpenIntent(intent);
        if (webView != null) deliverPendingOpen();
    }

    /* ---------- assets servidos como https://appassets.androidplatform.net ---------- */

    private WebResourceResponse intercept(WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (uri == null || !HOST.equals(uri.getHost())) return null;
        String method = request.getMethod();
        if (method != null && !"GET".equals(method) && !"HEAD".equals(method)) {
            return error(405, "Method Not Allowed", "Sólo GET");
        }
        String path = AssetMap.normalizePath(uri.getPath());
        if (path == null) return error(404, "Not Found", "No encontrado");
        try {
            InputStream in = getAssets().open(ASSET_ROOT + "/" + path);
            String mime = AssetMap.mimeOf(path);
            String charset = AssetMap.charsetOf(mime);
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Cache-Control", "no-cache");
            return new WebResourceResponse(mime, charset, 200, "OK", headers, in);
        } catch (IOException e) {
            Log.w(TAG, "404 " + path);
            return error(404, "Not Found", "No encontrado");
        }
    }

    private static WebResourceResponse error(int code, String reason, String body) {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("text/plain", "utf-8", code, reason, headers,
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    /* ---------- selector de archivos para <input type="file"> ---------- */

    private boolean openFileChooser(ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        fileCallback = callback;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        // No se restringe por MIME: algunos gestores de archivos no declaran
        // application/epub+zip o application/x-cbr y los libros saldrían en gris.
        // La app web valida la extensión (EPUB, PDF, CBZ, CBR, DOC, DOCX, MOBI, FB2).
        try {
            startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_files)), REQ_FILE);
            return true;
        } catch (ActivityNotFoundException e) {
            fileCallback = null;
            callback.onReceiveValue(null);
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            if (fileCallback == null) return;
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                ClipData clip = data.getClipData();
                if (clip != null && clip.getItemCount() > 0) {
                    result = new Uri[clip.getItemCount()];
                    for (int i = 0; i < clip.getItemCount(); i++) result[i] = clip.getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{ data.getData() };
                }
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
            return;
        }
        if (requestCode == REQ_DL_DIR) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                notifyDlFolder(false, true, null, null);
                return;
            }
            Uri tree = data.getData();
            try {
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if (flags == 0) flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                getContentResolver().takePersistableUriPermission(tree, flags);
            } catch (Exception e) {
                Log.w(TAG, "No se pudo guardar el permiso de la carpeta de copias", e);
            }
            dlTree = tree;
            dlName = displayName(tree);
            dlEnabled = true;
            if (prefs != null) {
                prefs.edit().putString("dl_uri", tree.toString()).putString("dl_name", dlName).putBoolean("dl_enabled", true).apply();
            }
            notifyDlFolder(true, false, tree.toString(), dlName);
            return;
        }
        if (requestCode == REQ_DIR) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                notifyFolder(false, null, true, null); // el usuario cerró el selector
                return;
            }
            final Uri tree = data.getData();
            try {
                int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                getContentResolver().takePersistableUriPermission(tree, flags != 0 ? flags : Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) {
                Log.w(TAG, "No se pudo guardar el permiso de lectura de la carpeta", e);
            }
            // el recorrido se hace fuera del hilo principal para no congelar la interfaz
            new Thread(new Runnable() {
                @Override
                public void run() { scanTree(tree); }
            }, "EstanteCarpeta").start();
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /* ---------- importar una carpeta con sus subcarpetas ---------- */

    /** Abre el selector nativo de carpetas (DocumentsUI). */
    private void openFolderPicker() {
        closeFolderFiles();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_DIR);
        } catch (ActivityNotFoundException e) {
            notifyFolder(false, "Este móvil no tiene un selector de carpetas", false, null);
        } catch (Exception e) {
            Log.w(TAG, "No se pudo abrir el selector de carpetas", e);
            notifyFolder(false, "No se pudo abrir el selector de carpetas", false, null);
        }
    }

    /** Recorre la carpeta elegida (todas las subcarpetas) y avisa a la página. */
    private void scanTree(Uri tree) {
        List<FolderFile> found = new ArrayList<FolderFile>();
        String folder = "";
        try {
            folder = displayName(tree);
            String rootId = DocumentsContract.getTreeDocumentId(tree);
            walk(tree, rootId, "", 0, found);
        } catch (Exception e) {
            Log.w(TAG, "No se pudo leer la carpeta", e);
            notifyFolder(false, "No se pudo leer la carpeta elegida", false, null);
            return;
        }
        synchronized (folderLock) {
            folderFiles = found;
        }
        Log.d(TAG, "Carpeta «" + folder + "»: " + found.size() + " libros");
        notifyFolder(true, null, false, folder);
    }

    private String displayName(Uri tree) {
        Cursor c = null;
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            c = getContentResolver().query(doc, new String[]{ DocumentsContract.Document.COLUMN_DISPLAY_NAME }, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) return n;
            }
        } catch (Exception e) { /* sin nombre */ } finally { if (c != null) try { c.close(); } catch (Exception ignore) {} }
        return "Carpeta";
    }

    /** Recorrido recursivo: una carpeta puede contener otras carpetas a cualquier profundidad. */
    private void walk(Uri tree, String dirId, String rel, int depth, List<FolderFile> out) {
        if (depth > MAX_DEPTH || out.size() >= MAX_FILES) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId);
        Cursor c = null;
        try {
            c = getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE }, null, null, null);
            if (c == null) return;
            while (c.moveToNext() && out.size() < MAX_FILES) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0 : c.getLong(3);
                if (id == null) continue;
                if (name == null) name = "";
                String childRel = rel.isEmpty() ? name : rel + "/" + name;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walk(tree, id, childRel, depth + 1, out);
                } else if (isBookName(name)) {
                    out.add(new FolderFile(name, childRel, size, DocumentsContract.buildDocumentUriUsingTree(tree, id)));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo leer la subcarpeta " + rel, e);
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignore) {}
        }
    }

    /** ¿Es un libro en un formato admitido? (EPUB, PDF, CBZ, CBR, DOC, DOCX, MOBI, FB2, TXT, MD, RTF, AZW3) */
    static boolean isBookName(String name) {
        if (name == null) return false;
        String n = name.trim().toLowerCase();
        if (n.isEmpty() || n.startsWith(".")) return false; // ocultos y recursos «._libro.epub»
        for (String ext : BOOK_EXT) {
            if (n.endsWith(ext) && n.length() > ext.length()) return true;
        }
        return false;
    }

    /** Avisa a la página: window.__estanteFolderPicked({ok, canceled, folder, files, error}) */
    private void notifyFolder(boolean ok, String error, boolean canceled, String folder) {
        String js;
        try {
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            if (canceled) o.put("canceled", true);
            if (error != null) o.put("error", error);
            if (folder != null) o.put("folder", folder);
            if (ok) {
                JSONArray arr = new JSONArray();
                synchronized (folderLock) {
                    for (FolderFile f : folderFiles) {
                        JSONObject fo = new JSONObject();
                        fo.put("name", f.name);
                        fo.put("path", f.path);
                        fo.put("size", f.size);
                        fo.put("uri", f.uri == null ? "" : f.uri.toString());
                        arr.put(fo);
                    }
                }
                o.put("files", arr);
            }
            js = "window.__estanteFolderPicked && window.__estanteFolderPicked(" + o.toString() + ");";
            js = js.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        } catch (JSONException e) {
            Log.w(TAG, "No se pudo preparar el aviso de carpeta", e);
            js = "window.__estanteFolderPicked && window.__estanteFolderPicked({ok:false,error:'No se pudo leer la carpeta'});";
        }
        final String code = js;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView != null) webView.evaluateJavascript(code, null);
            }
        });
    }

    /** Cierra los archivos abiertos y olvida la carpeta anterior. */
    private void closeFolderFiles() {
        synchronized (folderLock) {
            for (FileInputStream s : openStreams.values()) {
                try { s.close(); } catch (Exception ignore) {}
            }
            openStreams.clear();
            folderFiles = new ArrayList<FolderFile>();
        }
    }

    /**
     * Devuelve un trozo del archivo `index` en base64 (cadena vacía al terminar).
     * La página pide 256 KB cada vez, así los libros grandes no llenan la memoria.
     */
    private String readChunk(int index, long offset, int len) {
        FolderFile ff;
        synchronized (folderLock) {
            if (index < 0 || index >= folderFiles.size()) return "";
            ff = folderFiles.get(index);
        }
        if (len <= 0) len = 256 * 1024;
        if (len > MAX_CHUNK) len = MAX_CHUNK;
        if (offset < 0) offset = 0;
        try {
            FileInputStream fis;
            synchronized (folderLock) {
                fis = openStreams.get(index);
                if (fis == null) {
                    ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(ff.uri, "r");
                    if (pfd == null) return "";
                    fis = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
                    openStreams.put(index, fis);
                }
            }
            synchronized (fis) {
                fis.getChannel().position(offset);
                byte[] buf = new byte[len];
                int total = 0;
                while (total < len) {
                    int n = fis.read(buf, total, len - total);
                    if (n < 0) break;
                    total += n;
                }
                if (total <= 0) return "";
                byte[] data = total == len ? buf : Arrays.copyOf(buf, total);
                return Base64.encodeToString(data, Base64.NO_WRAP);
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo leer " + ff.name, e);
            return "";
        }
    }

    /* ---------- carpeta de copias y descargas ---------- */

    private void openDlFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_DL_DIR);
        } catch (ActivityNotFoundException e) {
            notifyDlFolder(false, false, null, "Este móvil no tiene un selector de carpetas");
        } catch (Exception e) {
            Log.w(TAG, "No se pudo abrir el selector de carpeta de copias", e);
            notifyDlFolder(false, false, null, "No se pudo abrir el selector de carpetas");
        }
    }

    /** Avisa a la página: window.__estanteDlFolderPicked({ok, canceled, uri, name, error}) */
    private void notifyDlFolder(boolean ok, boolean canceled, String uri, String nameOrError) {
        String js;
        try {
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            if (canceled) o.put("canceled", true);
            if (ok) {
                o.put("uri", uri == null ? "" : uri);
                o.put("name", nameOrError == null ? "" : nameOrError);
                o.put("enabled", true);
            } else if (nameOrError != null) {
                o.put("error", nameOrError);
            }
            js = "window.__estanteDlFolderPicked && window.__estanteDlFolderPicked(" + o.toString() + ");";
            js = js.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        } catch (JSONException e) {
            js = "window.__estanteDlFolderPicked && window.__estanteDlFolderPicked({ok:false,error:'No se pudo preparar la carpeta'});";
        }
        final String code = js;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView != null) webView.evaluateJavascript(code, null);
            }
        });
    }

    private String dlInfoJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("uri", dlTree == null ? "" : dlTree.toString());
            o.put("name", dlName == null ? "" : dlName);
            o.put("enabled", dlEnabled && dlTree != null);
        } catch (JSONException e) { /* nada */ }
        return o.toString();
    }

    private static String safeName(String name) {
        String safe = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safe.length() == 0 || safe.startsWith(".")) safe = "archivo";
        if (safe.length() > 120) safe = safe.substring(0, 120);
        return safe;
    }

    private static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.endsWith(".epub")) return "application/epub+zip";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".cbz")) return "application/vnd.comicbook+zip";
        if (n.endsWith(".cbr")) return "application/x-cbr";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".doc")) return "application/msword";
        if (n.endsWith(".mobi")) return "application/x-mobipocket-ebook";
        if (n.endsWith(".fb2")) return "application/x-fictionbook+xml";
        if (n.endsWith(".azw3")) return "application/vnd.amazon.ebook";
        if (n.endsWith(".txt")) return "text/plain";
        if (n.endsWith(".md") || n.endsWith(".markdown")) return "text/markdown";
        if (n.endsWith(".rtf")) return "application/rtf";
        if (n.endsWith(".json") || n.endsWith(".estante")) return "application/json";
        return "application/octet-stream";
    }

    private static boolean isListable(String name) {
        if (name == null) return false;
        String n = name.toLowerCase();
        return isBookName(name) || n.endsWith(".estante") || n.endsWith(".json");
    }

    /** Busca un archivo con ese nombre en la raíz de la carpeta elegida. */
    private Uri findChild(Uri tree, String name) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Cursor c = null;
        try {
            c = getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME }, null, null, null);
            if (c == null) return null;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String nm = c.getString(1);
                if (id != null && name.equals(nm)) return DocumentsContract.buildDocumentUriUsingTree(tree, id);
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo buscar en la carpeta", e);
        } finally { if (c != null) try { c.close(); } catch (Exception ignore) {} }
        return null;
    }

    /** Escribe un archivo en la carpeta elegida (sustituye si ya existía). Devuelve JSON o error. */
    private String writeToDlFolder(String name, byte[] data) {
        if (dlTree == null) return "error:No hay carpeta de copias elegida";
        String safe = safeName(name);
        try {
            Uri old = findChild(dlTree, safe);
            if (old != null) {
                try { DocumentsContract.deleteDocument(getContentResolver(), old); } catch (Exception ignore) {}
            }
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(dlTree, DocumentsContract.getTreeDocumentId(dlTree));
            Uri doc = DocumentsContract.createDocument(getContentResolver(), parent, mimeOf(safe), safe);
            if (doc == null) return "error:No se pudo crear el archivo en la carpeta";
            OutputStream os = null;
            try {
                os = getContentResolver().openOutputStream(doc, "wt");
                if (os == null) throw new IOException("No se pudo abrir el archivo");
                os.write(data);
                os.flush();
            } finally {
                if (os != null) { try { os.close(); } catch (Exception ignore) {} }
            }
            JSONObject o = new JSONObject();
            o.put("uri", doc.toString());
            o.put("name", safe);
            o.put("size", data.length);
            o.put("modified", System.currentTimeMillis());
            return "ok:" + o.toString();
        } catch (Exception e) {
            Log.w(TAG, "No se pudo guardar " + safe + " en la carpeta", e);
            return "error:" + (e.getMessage() == null ? "No se pudo guardar el archivo en la carpeta" : e.getMessage());
        }
    }

    private String listDlFolder() {
        if (dlTree == null) return "[]";
        JSONArray arr = new JSONArray();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(dlTree, DocumentsContract.getTreeDocumentId(dlTree));
        Cursor c = null;
        try {
            c = getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED }, null, null, null);
            if (c == null) return "[]";
            while (c.moveToNext()) {
                String id = c.getString(0);
                String nm = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0 : c.getLong(3);
                long mod = c.isNull(4) ? 0 : c.getLong(4);
                if (id == null || nm == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                if (!isListable(nm)) continue;
                String lower = nm.toLowerCase();
                JSONObject o = new JSONObject();
                o.put("name", nm);
                o.put("uri", DocumentsContract.buildDocumentUriUsingTree(dlTree, id).toString());
                o.put("size", size);
                o.put("modified", mod);
                o.put("kind", (lower.endsWith(".estante") || lower.endsWith(".json")) ? "backup" : "book");
                arr.put(o);
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo listar la carpeta", e);
        } finally { if (c != null) try { c.close(); } catch (Exception ignore) {} }
        return arr.toString();
    }

    /** Lee un trozo de cualquier content:// (libros en su carpeta, copias de seguridad de la carpeta elegida). */
    private String readUriChunk(String uri, long offset, int len) {
        if (uri == null || uri.length() == 0) return "error:Falta la dirección del archivo";
        if (len <= 0) len = 256 * 1024;
        if (len > MAX_CHUNK) len = MAX_CHUNK;
        if (offset < 0) offset = 0;
        try {
            FileInputStream fis;
            synchronized (uriLock) {
                fis = uriStreams.get(uri);
                if (fis == null) {
                    ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(uri), "r");
                    if (pfd == null) return "error:No se pudo abrir el archivo";
                    fis = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
                    uriStreams.put(uri, fis);
                }
            }
            synchronized (fis) {
                boolean positioned = false;
                try { fis.getChannel().position(offset); positioned = true; } catch (Exception ignore) { positioned = false; }
                if (!positioned) {
                    // proveedores que no permiten saltar (flujos por tubería): se descartan bytes leyendo
                    long left = offset;
                    byte[] skip = new byte[8192];
                    while (left > 0) {
                        int n = fis.read(skip, 0, (int) Math.min(skip.length, left));
                        if (n < 0) return "";
                        left -= n;
                    }
                }
                byte[] buf = new byte[len];
                int total = 0;
                while (total < len) {
                    int n = fis.read(buf, total, len - total);
                    if (n < 0) break;
                    total += n;
                }
                if (total <= 0) return "";
                byte[] data = total == len ? buf : Arrays.copyOf(buf, total);
                return Base64.encodeToString(data, Base64.NO_WRAP);
            }
        } catch (Exception e) {
            closeUriStream(uri);
            Log.w(TAG, "No se pudo leer " + uri, e);
            return "error:" + (e.getMessage() == null ? "No se pudo leer el archivo" : e.getMessage());
        }
    }

    private void closeUriStream(String uri) {
        synchronized (uriLock) {
            FileInputStream fis = uriStreams.remove(uri);
            if (fis != null) try { fis.close(); } catch (Exception ignore) {}
        }
    }

    private void closeAllUriStreams() {
        synchronized (uriLock) {
            for (FileInputStream s : uriStreams.values()) {
                try { s.close(); } catch (Exception ignore) {}
            }
            uriStreams.clear();
        }
    }

    /* ---------- descargas nativas: Google Drive, Box y listados que el navegador no puede leer por CORS ----------
       La página pide la descarga con netOpen(url); la app la hace por su cuenta (sin CORS y sin las cabeceras
       Sec-Fetch que Google rechaza), la guarda en un archivo temporal de la caché y se la pasa a la página
       por trozos en base64 con netRead(id, offset, len); netClose(id) borra el temporal. */
    private static final long NET_MAX = 400L * 1024 * 1024;
    private final ConcurrentHashMap<String, File> netFiles = new ConcurrentHashMap<String, File>();
    private int netSeq = 0;

    private String netOpen(String url) {
        JSONObject o = new JSONObject();
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            String proto = u.getProtocol();
            if (!"https".equalsIgnoreCase(proto) && !"http".equalsIgnoreCase(proto)) throw new IOException("Dirección no válida");
            c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Estante/2.0");
            int status = c.getResponseCode();
            o.put("status", status);
            if (status != 200) { o.put("ok", false); return o.toString(); }
            String type = c.getContentType();
            int seq;
            synchronized (this) { netSeq++; seq = netSeq; }
            File f = new File(getCacheDir(), "net_" + seq + ".tmp");
            InputStream in = c.getInputStream();
            FileOutputStream fos = new FileOutputStream(f);
            long total = 0;
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > NET_MAX) throw new IOException("El archivo es demasiado grande");
                    fos.write(buf, 0, n);
                }
                fos.flush();
            } finally {
                try { fos.close(); } catch (Exception ignore) {}
                try { in.close(); } catch (Exception ignore) {}
            }
            String id = "n" + seq;
            netFiles.put(id, f);
            o.put("ok", true);
            o.put("id", id);
            o.put("len", total);
            o.put("type", type == null ? "" : type);
            return o.toString();
        } catch (Exception e) {
            try {
                o.put("ok", false);
                o.put("error", e.getMessage() == null ? "sin conexión" : e.getMessage());
            } catch (Exception ignore) {}
            return o.toString();
        } finally {
            if (c != null) { try { c.disconnect(); } catch (Exception ignore) {} }
        }
    }

    private String netRead(String id, long offset, int len) {
        File f = id == null ? null : netFiles.get(id);
        if (f == null) return "error:descarga cerrada";
        int n = Math.max(1, Math.min(len, 256 * 1024));
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            if (offset >= raf.length()) return "";
            raf.seek(offset);
            int want = (int) Math.min((long) n, raf.length() - offset);
            byte[] buf = new byte[want];
            int got = raf.read(buf);
            if (got <= 0) return "";
            if (got < buf.length) buf = Arrays.copyOf(buf, got);
            return Base64.encodeToString(buf, Base64.NO_WRAP);
        } catch (Exception e) {
            return "error:" + (e.getMessage() == null ? "no se pudo leer" : e.getMessage());
        } finally {
            if (raf != null) { try { raf.close(); } catch (Exception ignore) {} }
        }
    }

    private void netClose(String id) {
        File f = id == null ? null : netFiles.remove(id);
        if (f != null) { try { f.delete(); } catch (Exception ignore) {} }
    }

    /* ---------- v2.0: almacén seguro de secretos (clave de OpenRouter) ----------
       El valor se cifra con AES-GCM con una clave que genera Android Keystore y no se puede exportar.
       En SharedPreferences sólo quedan el IV y el texto cifrado en base64; el valor en claro no se
       escribe en disco ni en el log, y estante_secrets.xml queda excluido de las copias de Android. */
    private static final String SECRET_PREFS = "estante_secrets";
    private static final String SECRET_ALIAS = "estante_secret_v1";
    private static SecretKey secretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(SECRET_ALIAS)) {
            java.security.Key k = ks.getKey(SECRET_ALIAS, null);
            if (k instanceof SecretKey) return (SecretKey) k;
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(SECRET_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build());
        return kg.generateKey();
    }
    private static String secretName(String name) { return "s_" + (name == null ? "" : name.replaceAll("[^A-Za-z0-9_.-]", "_")); }
    private boolean secretSave(String name, String value) {
        try {
            if (name == null || name.length() == 0) return false;
            if (value == null || value.length() == 0) return secretDelete(name);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, secretKey());
            byte[] ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            String rec = Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
            return getSharedPreferences(SECRET_PREFS, MODE_PRIVATE).edit().putString(secretName(name), rec).commit();
        } catch (Exception e) {
            Log.w(TAG, "No se pudo guardar el secreto (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }
    private String secretGet(String name) {
        try {
            String rec = getSharedPreferences(SECRET_PREFS, MODE_PRIVATE).getString(secretName(name), null);
            if (rec == null) return "";
            int i = rec.indexOf(':');
            if (i <= 0) return "";
            byte[] iv = Base64.decode(rec.substring(0, i), Base64.NO_WRAP);
            byte[] ct = Base64.decode(rec.substring(i + 1), Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.w(TAG, "No se pudo leer el secreto (" + e.getClass().getSimpleName() + ")");
            return "";
        }
    }
    private boolean secretDelete(String name) {
        try {
            return getSharedPreferences(SECRET_PREFS, MODE_PRIVATE).edit().remove(secretName(name)).commit();
        } catch (Exception e) { return false; }
    }
    /** Objeto que ve la página como window.EstanteAndroid. */
    private final class FolderBridge {
        @JavascriptInterface
        public void pickFolder() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() { openFolderPicker(); }
            });
        }
        @JavascriptInterface
        public String readChunk(int index, long offset, int len) {
            return MainActivity.this.readChunk(index, offset, len);
        }
        @JavascriptInterface
        public void closeFolder() {
            closeFolderFiles();
        }
        /** Lee un trozo de un archivo content:// (libro en su carpeta o copia de la carpeta elegida). */
        @JavascriptInterface
        public String readUriChunk(String uri, long offset, int len) {
            return MainActivity.this.readUriChunk(uri, offset, len);
        }
        @JavascriptInterface
        public void closeUri(String uri) {
            closeUriStream(uri);
        }
        /** Abre una descarga HTTP en la app (Drive, Box, listados sin CORS). Devuelve JSON con id, len y tipo. */
        @JavascriptInterface
        public String netOpen(String url) {
            return MainActivity.this.netOpen(url);
        }
        /** Trozo de la descarga en base64. */
        @JavascriptInterface
        public String netRead(String id, long offset, int len) {
            return MainActivity.this.netRead(id, offset, len);
        }
        /** Cierra y borra la descarga temporal. */
        @JavascriptInterface
        public void netClose(String id) {
            MainActivity.this.netClose(id);
        }
        /** Guarda la instantánea del widget (libros en curso y últimas notas) y lo actualiza. */
        @JavascriptInterface
        public void updateWidget(String json) {
            try { WidgetProvider.saveSnapshot(MainActivity.this, json); }
            catch (Exception e) { Log.w(TAG, "No se pudo actualizar el widget", e); }
        }
        /** Abre el selector de carpeta para copias de seguridad y libros de la nube. */
        @JavascriptInterface
        public void pickDownloadFolder() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() { openDlFolderPicker(); }
            });
        }
        @JavascriptInterface
        public String getDownloadFolder() {
            return dlInfoJson();
        }
        @JavascriptInterface
        public void setDownloadFolderEnabled(boolean on) {
            dlEnabled = on;
            if (prefs != null) prefs.edit().putBoolean("dl_enabled", on).apply();
        }
        /** Escribe un archivo (base64) en la carpeta elegida: copias de seguridad y libros de la nube. */
        @JavascriptInterface
        public String writeDownloadFile(String name, String base64) {
            try {
                byte[] data = Base64.decode(base64 == null ? "" : base64, Base64.DEFAULT);
                return writeToDlFolder(name, data);
            } catch (Exception e) {
                Log.w(TAG, "No se pudo guardar el archivo en la carpeta", e);
                return "error:" + (e.getMessage() == null ? "No se pudo guardar el archivo" : e.getMessage());
            }
        }
        @JavascriptInterface
        public String listDownloadFiles() {
            return listDlFolder();
        }
        @JavascriptInterface
        public String deleteDownloadFile(String uri) {
            if (uri == null || uri.length() == 0) return "error:Falta el archivo";
            try {
                closeUriStream(uri);
                boolean ok = DocumentsContract.deleteDocument(getContentResolver(), Uri.parse(uri));
                return ok ? "ok" : "error:No se pudo borrar el archivo";
            } catch (Exception e) {
                Log.w(TAG, "No se pudo borrar " + uri, e);
                return "error:" + (e.getMessage() == null ? "No se pudo borrar el archivo" : e.getMessage());
            }
        }
        /**
         * Guarda la copia de seguridad (el archivo llega en base64 desde la página) en Descargas/Estante.
         * Devuelve "ok:<dónde>" o "error:<motivo>".
         */
        @JavascriptInterface
        public String saveBackup(String name, String base64) {
            try {
                String safe = name == null ? "" : name.replaceAll("[^A-Za-z0-9._-]", "_");
                if (safe.length() == 0 || safe.startsWith(".")) safe = "Estante-copia.estante";
                byte[] data = Base64.decode(base64 == null ? "" : base64, Base64.DEFAULT);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, safe);
                    v.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Estante");
                    v.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) return "error:No se pudo crear el archivo en Descargas";
                    OutputStream os = null;
                    try {
                        os = getContentResolver().openOutputStream(uri);
                        if (os == null) throw new IOException("No se pudo abrir el archivo");
                        os.write(data);
                        os.flush();
                    } finally {
                        if (os != null) { try { os.close(); } catch (Exception ignore) {} }
                    }
                    v.clear();
                    v.put(MediaStore.Downloads.IS_PENDING, 0);
                    getContentResolver().update(uri, v, null, null);
                    return "ok:Descargas/Estante/" + safe;
                }
                File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Estante");
                if (!dir.exists() && !dir.mkdirs()) return "error:No se pudo crear la carpeta de la copia";
                File out = new File(dir, safe);
                FileOutputStream fos = new FileOutputStream(out);
                try { fos.write(data); fos.flush(); } finally { try { fos.close(); } catch (Exception ignore) {} }
                try {
                    sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(out)));
                } catch (Exception ignore) {}
                return "ok:" + out.getAbsolutePath();
            } catch (Exception e) {
                Log.w(TAG, "No se pudo guardar la copia", e);
                return "error:" + (e.getMessage() == null ? "No se pudo guardar el archivo" : e.getMessage());
            }
        }
        /* ---- v2.0: clave de OpenRouter en el almacén seguro (Android Keystore + AES-GCM) ---- */
        @JavascriptInterface
        public boolean secretSave(String name, String value) {
            return MainActivity.this.secretSave(name, value);
        }
        @JavascriptInterface
        public String secretGet(String name) {
            return MainActivity.this.secretGet(name);
        }
        @JavascriptInterface
        public boolean secretDelete(String name) {
            return MainActivity.this.secretDelete(name);
        }
    }

    /* ---------- botón atrás: la app web decide ---------- */

    @Override
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        if (backPending) return;
        backPending = true;
        // Se despacha el evento; si app.js lo atiende llama a preventDefault()
        // y dispatchEvent devuelve false. Así sabemos si la app ha navegado atrás.
        String js = "(function(){try{var e=new CustomEvent('estante:back',{cancelable:true});"
                + "return !window.dispatchEvent(e);}catch(err){return null;}})()";
        webView.evaluateJavascript(js, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                backPending = false;
                if ("true".equals(value)) return;             // la app ha vuelto a la pantalla anterior
                if ("false".equals(value)) { finish(); return; } // ya está en la pantalla inicial
                if (webView != null && webView.canGoBack()) webView.goBack(); else finish();
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) webView.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        closeFolderFiles();
        closeAllUriStreams();
        for (String k : new ArrayList<String>(netFiles.keySet())) netClose(k);
        if (webView != null) {
            webView.setWebChromeClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
