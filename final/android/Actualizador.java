package com.mundocubos.hermes;

// Actualizador: pieza comun a todas las apps (Mundo Cubos, CENESPHE, Hermes).
// No sabe nada de la app: se le pasan la direccion del manifiesto de la pagina
// publicada, el nombre que se muestra y la version que trae este APK.
//
// De ese mismo manifiesto sale todo:
//   ver / version  -> la version publicada
//   nota           -> lo que trae la version nueva
//   apk            -> el enlace del APK (absoluto, o relativo al manifiesto)
//
// Si el manifiesto no dice donde esta el APK, la app lo dice y no adivina.

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

public class Actualizador {

    private static final String TAG = "Actualizador";
    private static final int PERMISO_INSTALAR = 0xAC70;

    private final Activity act;
    private final ViewGroup contenedor;
    private final String urlManifiesto;
    private final String nombre;
    private final String version;

    private TextView franja;
    private boolean mostrado = false;
    private boolean revisando = false;
    private String apkUrl = "";

    public Actualizador(Activity act, ViewGroup contenedor, String urlManifiesto,
                        String nombre, String versionInstalada) {
        this.act = act;
        this.contenedor = contenedor;
        this.urlManifiesto = urlManifiesto;
        this.nombre = nombre;
        this.version = versionInstalada == null ? "" : versionInstalada;
    }

    /** Usa una franja que la app ya tiene en pantalla, en vez de crear otra. */
    public void usarFranja(TextView t) {
        this.franja = t;
        if (t != null) t.setOnClickListener(null);
    }

    /** La franja donde se avisa. Se crea la primera vez que hace falta. */
    private TextView franja() {
        if (franja != null) return franja;
        franja = new TextView(act);
        franja.setTextColor(Color.WHITE);
        franja.setTextSize(15);
        franja.setGravity(Gravity.CENTER_VERTICAL);
        franja.setBackgroundColor(Color.rgb(13, 24, 42));
        franja.setPadding(24, 14, 24, 14);
        franja.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        contenedor.addView(franja, lp);
        return franja;
    }

    private void di(final String texto) {
        act.runOnUiThread(new Runnable() { public void run() {
            TextView f = franja();
            f.setText(texto);
            f.setVisibility(View.VISIBLE);
        }});
    }

    public void ocultar() {
        act.runOnUiThread(new Runnable() { public void run() {
            if (franja != null) franja.setVisibility(View.GONE);
        }});
    }

    /** Se llama al abrir y cada vez que la app vuelve a primer plano. */
    public void onResume() {
        revisar();
    }

    public void revisar() {
        if (revisando) return;
        revisando = true;
        new Thread(new Runnable() { public void run() {
            try {
                JSONObject j = new JSONObject(bajarTexto(urlManifiesto, 10000));
                String publicada = versionPublicada(j.optString("ver", ""),
                        j.optString("version", ""), j.optString("nombre", ""));
                String nota = j.optString("nota", "").trim();
                if (nota.length() > 120) nota = nota.substring(0, 117) + "...";
                String apk = j.optString("apk", "").trim();
                if (apk.length() == 0) apk = j.optString("apkUrl", "").trim();
                Log.i(TAG, nombre + ": instalada " + version + ", publicada " + publicada
                        + ", apk " + apk);
                if (publicada.length() == 0) {
                    if (!mostrado) di("No pude revisar si hay versión nueva: la página de "
                            + nombre + " no dice qué versión es.");
                    return;
                }
                if (!masNueva(publicada, version)) return;
                if (apk.length() == 0) {
                    if (!mostrado) di("Hay una versión nueva de " + nombre
                            + ", pero la página no dice dónde está el APK. No lo puedo bajar.");
                    return;
                }
                apkUrl = resuelve(urlManifiesto, apk);
                final String texto = "Hay una versión nueva de " + nombre + " (" + publicada + ")"
                        + (nota.length() > 0 ? ": " + nota.replace('\n', ' ') : "");
                mostrado = true;
                di(texto);
                act.runOnUiThread(new Runnable() { public void run() {
                    franja().setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { bajarEInstalar(); }
                    });
                }});
            } catch (Throwable e) {
                Log.i(TAG, "no pude revisar la version: " + e);
                if (!mostrado) di("No pude revisar si hay versión nueva. Sigue usando " + nombre + ".");
            } finally {
                revisando = false;
            }
        } }, "actualizador").start();
    }

    /** Resuelve un enlace relativo contra la direccion del manifiesto. */
    static String resuelve(String base, String enlace) {
        if (enlace == null) return "";
        enlace = enlace.trim();
        if (enlace.length() == 0) return "";
        if (enlace.matches("(?i)https?://.*")) return enlace;
        try {
            return new URL(new URL(base), enlace).toString();
        } catch (Throwable e) {
            return enlace;
        }
    }

    private String bajarTexto(String url, int ms) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(ms);
        c.setReadTimeout(ms);
        c.setRequestProperty("Cache-Control", "no-cache");
        InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        in.close();
        c.disconnect();
        return new String(o.toByteArray(), "UTF-8");
    }

    /** Compara lo publicado con lo instalado usando el primer numero que aparezca.
     *  Sirve para valores como 850, "v850", "847-4" o "1.2.847". */
    static boolean masNueva(String publicado, String actual) {
        String na = numero(publicado), nb = numero(actual);
        if (na.length() == 0) return false;
        if (nb.length() == 0) return true;
        String[] pa = na.split("\\."), pb = nb.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            long x = i < pa.length ? Long.parseLong(pa[i]) : 0;
            long y = i < pb.length ? Long.parseLong(pb[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    /** La version que dice el manifiesto: la de "ver" (o "version") y la de
     *  "nombre", la que tenga el numero mas alto. Asi, si quien publica sube el
     *  nombre del release ("hermes-13") y se olvida de "ver", el aviso sale
     *  igual; y si "ver" va por delante, tambien. */
    static String versionPublicada(String ver, String version, String nombre) {
        String a = ver == null ? "" : ver.trim();
        if (a.length() == 0) a = version == null ? "" : version.trim();
        return masAlta(a, nombre == null ? "" : nombre.trim());
    }

    /** De dos textos con numero ("13", "hermes-13"), devuelve el del numero mas
     *  alto (el texto tal cual, no solo el numero). */
    static String masAlta(String a, String b) {
        String na = numero(a), nb = numero(b);
        if (na.length() == 0) return b == null ? "" : b;
        if (nb.length() == 0) return a;
        return masNueva(na, nb) ? a : b;
    }

    /** El primer numero (con puntos si los tiene) que aparece en el texto, o "". */
    static String numero(String s) {
        if (s == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[0-9]+(?:\\.[0-9]+)*").matcher(s);
        return m.find() ? m.group() : "";
    }

    private void bajarEInstalar() {
        if (apkUrl.length() == 0) {
            di("No sé de dónde bajar la versión nueva.");
            return;
        }
        di("Bajando la versión nueva…");
        new Thread(new Runnable() { public void run() {
            File destino = new File(act.getCacheDir(), "actualizacion.apk");
            File parcial = new File(act.getCacheDir(), "actualizacion.apk.parcial");
            try {
                if (parcial.isFile()) parcial.delete();
                HttpURLConnection c = (HttpURLConnection) new URL(apkUrl).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setInstanceFollowRedirects(true);
                int total = c.getContentLength();
                // Un APK de estos pesa mas de un giga: si no cabe, se dice antes
                // de empezar (si no, se llena el telefono y el error parece de red).
                if (total > 0) {
                    long libre = act.getCacheDir().getUsableSpace();
                    if (libre < total + 200L * 1024 * 1024) {
                        di("No hay espacio para la version nueva: hacen falta "
                                + ((total + 200L * 1024 * 1024) / 1048576) + " MB libres y hay "
                                + (libre / 1048576) + " MB.");
                        return;
                    }
                }
                InputStream in = c.getInputStream();
                OutputStream out = new FileOutputStream(parcial);
                byte[] buf = new byte[16384];
                long leido = 0;
                int n, ultimo = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    leido += n;
                    int pct = total > 0 ? (int) (leido * 100 / total) : -1;
                    if (pct != ultimo) {
                        ultimo = pct;
                        di(pct >= 0
                            ? "Bajando la versión nueva… " + pct + "% ("
                              + (leido / 1048576) + " de " + (total / 1048576) + " MB)"
                            : "Bajando la versión nueva… " + (leido / 1048576) + " MB");
                    }
                }
                out.close();
                in.close();
                c.disconnect();
                if (destino.isFile()) destino.delete();
                if (!parcial.renameTo(destino)) throw new Exception("no pude guardar el archivo");
                int suyo = versionCodeDe(destino), mio = versionCodeInstalada();
                if (suyo > 0 && mio > 0 && suyo <= mio) {
                    destino.delete();
                    di("El archivo que hay en la página no es más nuevo que el que ya tienes. "
                            + "No lo instalo.");
                    return;
                }
                instalar(destino);
            } catch (Throwable e) {
                Log.i(TAG, "fallo la descarga: " + e);
                if (parcial.isFile()) parcial.delete();
                di("No pude bajar la versión nueva. Revisa la conexión y toca aquí para reintentar.");
            }
        } }, "descarga").start();
    }

    /** versionCode que trae un APK en disco, o 0 si no se puede leer. */
    private int versionCodeDe(File apk) {
        try {
            android.content.pm.PackageInfo pi = act.getPackageManager()
                    .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            return pi == null ? 0 : pi.versionCode;
        } catch (Throwable e) {
            Log.i(TAG, "no pude leer el versionCode del archivo: " + e);
            return 0;
        }
    }

    /** versionCode de la app instalada, o 0 si no se puede leer. */
    private int versionCodeInstalada() {
        try {
            return act.getPackageManager()
                    .getPackageInfo(act.getPackageName(), 0).versionCode;
        } catch (Throwable e) {
            return 0;
        }
    }

    private void instalar(File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            di("Para instalar la versión nueva, Android necesita tu permiso. Te llevo a activarlo.");
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName()));
                act.startActivityForResult(i, PERMISO_INSTALAR);
                return;
            } catch (Throwable e) {
                Log.i(TAG, "no pude abrir el permiso: " + e);
            }
        }
        abrirInstalador(apk);
    }

    private void abrirInstalador(File apk) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse("content://" + act.getPackageName() + ".actualizador/"
                    + apk.getName()), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            di("Sigue los pasos de Android para instalar la versión nueva.");
        } catch (Throwable e) {
            Log.i(TAG, "no pude abrir el instalador: " + e);
            di("Bajé la versión nueva pero Android no abrió el instalador. "
                    + "Toca aquí para reintentar.");
        }
    }

    public void onActivityResult(int codigo, int resultado, Intent datos) {
        if (codigo != PERMISO_INSTALAR) return;
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            di("Sin ese permiso Android no deja instalar la versión nueva. "
                    + "Actívalo en Ajustes > Apps > " + nombre + " > Instalar apps desconocidas.");
            return;
        }
        File apk = new File(act.getCacheDir(), "actualizacion.apk");
        if (apk.isFile()) abrirInstalador(apk);
        else di("Ya está el permiso. Toca el aviso para bajar la versión nueva.");
    }
}

