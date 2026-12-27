package com.alefthau.estante;

import java.util.HashMap;
import java.util.Map;

/**
 * Mapeo de rutas y tipos MIME para los archivos de la app web (assets/www).
 * Sin dependencias de Android: se usa igual desde MainActivity y desde las
 * herramientas de comprobación en un JVM de escritorio.
 */
public final class AssetMap {

    private static final Map<String, String> MIME = new HashMap<String, String>();

    static {
        MIME.put("html", "text/html");
        MIME.put("htm", "text/html");
        MIME.put("js", "text/javascript");
        MIME.put("mjs", "text/javascript");
        MIME.put("css", "text/css");
        MIME.put("json", "application/json");
        MIME.put("webmanifest", "application/manifest+json");
        MIME.put("xml", "application/xml");
        MIME.put("txt", "text/plain");
        MIME.put("md", "text/plain");
        MIME.put("csv", "text/csv");
        MIME.put("svg", "image/svg+xml");
        MIME.put("png", "image/png");
        MIME.put("jpg", "image/jpeg");
        MIME.put("jpeg", "image/jpeg");
        MIME.put("webp", "image/webp");
        MIME.put("gif", "image/gif");
        MIME.put("ico", "image/x-icon");
        MIME.put("woff2", "font/woff2");
        MIME.put("woff", "font/woff");
        MIME.put("ttf", "font/ttf");
        MIME.put("otf", "font/otf");
        MIME.put("wasm", "application/wasm");
        MIME.put("pdf", "application/pdf");
        MIME.put("epub", "application/epub+zip");
        MIME.put("mp3", "audio/mpeg");
        MIME.put("mp4", "video/mp4");
        MIME.put("webm", "video/webm");
        MIME.put("ogg", "audio/ogg");
    }

    private AssetMap() { }

    /**
     * Convierte la ruta de una URL (ya decodificada) en una ruta relativa
     * dentro de assets/www. "/" y "/carpeta/" se resuelven a index.html.
     * Devuelve null si la ruta intenta salirse de la carpeta de assets.
     */
    public static String normalizePath(String raw) {
        String p = raw == null ? "" : raw;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int h = p.indexOf('#');
        if (h >= 0) p = p.substring(0, h);
        while (p.startsWith("/")) p = p.substring(1);
        if (p.isEmpty()) p = "index.html";
        if (p.endsWith("/")) p = p + "index.html";
        String[] parts = p.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) return null;
            if (part.indexOf('\\') >= 0 || part.indexOf('\0') >= 0) return null;
            if (sb.length() > 0) sb.append('/');
            sb.append(part);
        }
        if (sb.length() == 0) return null;
        return sb.toString();
    }

    /** Tipo MIME según la extensión del archivo. */
    public static String mimeOf(String path) {
        String ext = "";
        int dot = path == null ? -1 : path.lastIndexOf('.');
        int slash = path == null ? -1 : path.lastIndexOf('/');
        if (dot > slash && dot < path.length() - 1) {
            ext = path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        }
        String m = MIME.get(ext);
        return m != null ? m : "application/octet-stream";
    }

    /** Juego de caracteres para los tipos de texto; null para los binarios. */
    public static String charsetOf(String mime) {
        if (mime == null) return null;
        if (mime.startsWith("text/")) return "utf-8";
        if (mime.equals("application/javascript")) return "utf-8";
        if (mime.equals("application/json")) return "utf-8";
        if (mime.equals("application/manifest+json")) return "utf-8";
        if (mime.equals("application/xml")) return "utf-8";
        if (mime.equals("image/svg+xml")) return "utf-8";
        return null;
    }
}
