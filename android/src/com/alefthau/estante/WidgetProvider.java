package com.alefthau.estante;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Estante · widget de la pantalla de inicio (4×3, redimensionable).
 *
 * La app web envía una instantánea JSON con los libros que se están leyendo
 * (portada, título, autor, valoración y progreso) y las dos últimas notas.
 * Aquí se guardan las portadas como archivos en filesDir/widget y se pintan
 * con RemoteViews; al tocar un libro se abre la app en ese libro, al tocar una
 * nota se abre Notas y al tocar el fondo se abre la app.
 */
public class WidgetProvider extends AppWidgetProvider {
    private static final String TAG = "EstanteWidget";
    private static final int MAX_BOOKS = 4;
    private static final int MAX_NOTES = 2;

    private static final int[] SLOT_IDS = { R.id.w_slot0, R.id.w_slot1, R.id.w_slot2, R.id.w_slot3 };
    private static final int[] COVER_IDS = { R.id.w_cover0, R.id.w_cover1, R.id.w_cover2, R.id.w_cover3 };
    private static final int[] TITLE_IDS = { R.id.w_title0, R.id.w_title1, R.id.w_title2, R.id.w_title3 };
    private static final int[] AUTHOR_IDS = { R.id.w_author0, R.id.w_author1, R.id.w_author2, R.id.w_author3 };
    private static final int[] STARS_IDS = { R.id.w_stars0, R.id.w_stars1, R.id.w_stars2, R.id.w_stars3 };
    private static final int[] PROG_IDS = { R.id.w_prog0, R.id.w_prog1, R.id.w_prog2, R.id.w_prog3 };
    private static final int[] PCT_IDS = { R.id.w_pct0, R.id.w_pct1, R.id.w_pct2, R.id.w_pct3 };

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) updateWidget(context, mgr, id);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager mgr, int id, Bundle newOptions) {
        updateWidget(context, mgr, id);
    }

    /* ---------- guardar la instantánea que envía la app ---------- */

    /** Guarda la instantánea (JSON) y las portadas (dataURL → archivo) y repinta todos los widgets. */
    public static void saveSnapshot(Context context, String json) {
        File dir = new File(context.getFilesDir(), "widget");
        if (!dir.exists() && !dir.mkdirs()) return;
        JSONObject snap;
        try { snap = new JSONObject(json == null ? "{}" : json); }
        catch (Exception e) { Log.w(TAG, "Instantánea no válida", e); return; }

        List<String> keep = new ArrayList<String>();
        JSONArray books = snap.optJSONArray("books");
        if (books != null) {
            for (int i = 0; i < books.length(); i++) {
                JSONObject b = books.optJSONObject(i);
                if (b == null) continue;
                String cover = b.optString("cover", "");
                String id = b.optString("id", "b" + i);
                String safe = id.replaceAll("[^A-Za-z0-9_-]", "_");
                if (safe.length() == 0) safe = "b" + i;
                b.remove("cover");
                if (cover.startsWith("data:image/")) {
                    int comma = cover.indexOf(',');
                    String head = cover.substring(0, comma);
                    String ext = head.indexOf("png") >= 0 ? ".png" : ".jpg";
                    String fname = "cover_" + safe + ext;
                    try {
                        byte[] data = android.util.Base64.decode(cover.substring(comma + 1), android.util.Base64.DEFAULT);
                        File f = new File(dir, fname);
                        FileOutputStream fos = new FileOutputStream(f);
                        try { fos.write(data); fos.flush(); } finally { try { fos.close(); } catch (Exception ignore) {} }
                        b.put("coverFile", fname);
                        keep.add(fname);
                    } catch (Exception e) { Log.w(TAG, "No se pudo guardar la portada de " + id, e); }
                }
            }
        }
        try {
            File snapFile = new File(dir, "snapshot.json");
            FileOutputStream fos = new FileOutputStream(snapFile);
            try { fos.write(snap.toString().getBytes(StandardCharsets.UTF_8)); fos.flush(); } finally { try { fos.close(); } catch (Exception ignore) {} }
        } catch (Exception e) { Log.w(TAG, "No se pudo guardar la instantánea", e); return; }

        // portadas viejas que ya no se usan
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                String n = f.getName();
                if (n.startsWith("cover_") && !keep.contains(n)) {
                    try { f.delete(); } catch (Exception ignore) {}
                }
            }
        }

        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, WidgetProvider.class));
        for (int id : ids) updateWidget(context, mgr, id);
    }

    /* ---------- pintar el widget ---------- */

    static void updateWidget(Context context, AppWidgetManager mgr, int id) {
        Bundle opts = mgr.getAppWidgetOptions(id);
        int minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250);
        int minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180);
        int maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, minW);
        int maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minH);
        int w = Math.max(minW, maxW);
        int h = Math.max(minH, maxH);

        // tamaño: 1–2 libros cuando es pequeño, hasta 3–4 cuando se agranda
        int slots;
        if (w < 200) slots = 1;
        else if (w >= 360 && h >= 230) slots = 4;
        else if (w >= 300 && h >= 190) slots = 3;
        else slots = 2;
        // el alto manda: las notas solo se pintan si caben enteras (mejor sin notas que recortadas)
        int noteSlots = h >= 232 ? MAX_NOTES : (h >= 196 ? 1 : 0);
        boolean compact = h < 150; // una fila de alto: sin rótulo, autor ni porcentaje

        File dir = new File(context.getFilesDir(), "widget");
        JSONObject snap = null;
        try {
            File f = new File(dir, "snapshot.json");
            if (f.exists()) {
                byte[] buf = new byte[(int) f.length()];
                java.io.FileInputStream fis = new java.io.FileInputStream(f);
                try {
                    int off = 0;
                    while (off < buf.length) {
                        int n = fis.read(buf, off, buf.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                } finally { try { fis.close(); } catch (Exception ignore) {} }
                snap = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            }
        } catch (Exception e) { Log.w(TAG, "No se pudo leer la instantánea", e); }

        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.widget_estante);
        rv.setOnClickPendingIntent(R.id.w_root, openApp(context, "estante://open", 0));

        JSONArray books = snap == null ? null : snap.optJSONArray("books");
        int n = books == null ? 0 : Math.min(books.length(), Math.min(slots, MAX_BOOKS));
        for (int i = 0; i < MAX_BOOKS; i++) {
            if (i < n) {
                JSONObject b = books.optJSONObject(i);
                String bid = b == null ? "" : b.optString("id", "");
                rv.setViewVisibility(SLOT_IDS[i], View.VISIBLE);
                rv.setTextViewText(TITLE_IDS[i], b == null ? "Sin título" : b.optString("title", "Sin título"));
                rv.setTextViewText(AUTHOR_IDS[i], b == null ? "" : b.optString("author", ""));
                int rating = b == null ? 0 : b.optInt("rating", 0);
                rv.setTextViewText(STARS_IDS[i], stars(rating));
                int pct = b == null ? 0 : Math.max(0, Math.min(100, b.optInt("percent", 0)));
                rv.setProgressBar(PROG_IDS[i], 100, pct, false);
                rv.setTextViewText(PCT_IDS[i], pct + " %");
                String cf = b == null ? "" : b.optString("coverFile", "");
                Bitmap bmp = null;
                if (cf.length() > 0) {
                    try { bmp = BitmapFactory.decodeFile(new File(dir, cf).getAbsolutePath()); } catch (Exception ignore) { bmp = null; }
                }
                if (bmp != null) rv.setImageViewBitmap(COVER_IDS[i], bmp);
                else rv.setImageViewResource(COVER_IDS[i], R.drawable.widget_cover);
                if (bid.length() > 0) rv.setOnClickPendingIntent(SLOT_IDS[i], openApp(context, "estante://book/" + Uri.encode(bid), 10 + i));
            } else {
                rv.setViewVisibility(SLOT_IDS[i], View.GONE);
            }
        }
        rv.setViewVisibility(R.id.w_empty, n == 0 ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.w_books, n == 0 ? View.GONE : View.VISIBLE);
        rv.setViewVisibility(R.id.w_eyebrow, compact ? View.GONE : View.VISIBLE);
        for (int i = 0; i < MAX_BOOKS; i++) {
            rv.setViewVisibility(AUTHOR_IDS[i], compact ? View.GONE : View.VISIBLE);
            rv.setViewVisibility(PCT_IDS[i], compact ? View.GONE : View.VISIBLE);
        }

        JSONArray notes = snap == null ? null : snap.optJSONArray("notes");
        int nn = notes == null ? 0 : Math.min(notes.length(), noteSlots);
        int[] noteIds = { R.id.w_note0, R.id.w_note1 };
        int[] noteTitleIds = { R.id.w_note0_title, R.id.w_note1_title };
        int[] noteTextIds = { R.id.w_note0_text, R.id.w_note1_text };
        int[] noteDateIds = { R.id.w_note0_date, R.id.w_note1_date };
        for (int i = 0; i < MAX_NOTES; i++) {
            if (i < nn) {
                JSONObject no = notes.optJSONObject(i);
                rv.setViewVisibility(noteIds[i], View.VISIBLE);
                rv.setTextViewText(noteTitleIds[i], no == null ? "Nota" : no.optString("title", "Nota"));
                rv.setTextViewText(noteTextIds[i], no == null ? "" : no.optString("text", ""));
                rv.setTextViewText(noteDateIds[i], no == null ? "" : no.optString("date", ""));
                rv.setOnClickPendingIntent(noteIds[i], openApp(context, "estante://notes", 30 + i));
            } else {
                rv.setViewVisibility(noteIds[i], View.GONE);
            }
        }
        rv.setViewVisibility(R.id.w_noteempty, nn == 0 ? View.VISIBLE : View.GONE);
        int notesVis = noteSlots > 0 ? View.VISIBLE : View.GONE;
        rv.setViewVisibility(R.id.w_divider, notesVis);
        rv.setViewVisibility(R.id.w_notes_head, notesVis);
        if (noteSlots == 0) rv.setViewVisibility(R.id.w_noteempty, View.GONE);

        mgr.updateAppWidget(id, rv);
    }

    private static String stars(int rating) {
        int r = Math.max(0, Math.min(5, rating));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) sb.append(i < r ? '\u2605' : '\u2606');
        return sb.toString();
    }

    private static PendingIntent openApp(Context c, String uri, int req) {
        Intent i = new Intent(c, MainActivity.class);
        i.setAction(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setData(Uri.parse(uri));
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(c, req, i, flags);
    }
}
