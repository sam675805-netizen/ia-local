package com.mundocubos.ia;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;

/**
 * IA local: la página, el motor (ONNX Runtime Web) y los modelos viajan dentro del
 * APK, en assets/. No se pide nada a internet.
 *
 * La vista web carga desde http://127.0.0.1 (no file://) porque el motor necesita
 * un origen normal para usar WebAssembly con varios hilos (aislamiento COOP/COEP).
 * Los archivos se sirven directo desde assets: los modelos NO se extraen, así el
 * teléfono no guarda una segunda copia de 2 GB.
 */
public class MainActivity extends Activity {

    private static final String TAG = "MCIA";
    private WebView web;
    private Servidor servidor;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            servidor = new Servidor(this);
            servidor.arrancar();
        } catch (IOException e) {
            Log.e(TAG, "no se pudo abrir el servidor local", e);
            Toast.makeText(this, "No pude abrir los archivos de la app", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        web.addJavascriptInterface(new Puente(this), "AndroidIA");
        setContentView(web);
        web.loadUrl("http://127.0.0.1:" + servidor.puerto() + "/index.html");
    }

    @Override
    protected void onDestroy() {
        if (web != null) { web.loadUrl("about:blank"); web.destroy(); web = null; }
        if (servidor != null) { servidor.parar(); servidor = null; }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    /** Lo que la página puede pedirle a Android. */
    public static class Puente {
        private final Activity act;
        Puente(Activity a) { act = a; }

        /** Comparte una imagen PNG (en base64) por el menú de Android, con el texto como leyenda.
         *  WhatsApp pone ese texto como pie de la imagen cuando va una sola. */
        @JavascriptInterface
        public void compartirImagen(String base64Png, String texto) {
            try {
                byte[] datos = Base64.decode(base64Png, Base64.DEFAULT);
                File dir = new File(act.getCacheDir(), "compartir");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("sin carpeta de caché");
                File f = new File(dir, "imagen-" + System.currentTimeMillis() + ".png");
                FileOutputStream out = new FileOutputStream(f);
                try { out.write(datos); } finally { out.close(); }

                Uri uri = Uri.parse("content://" + act.getPackageName() + ".archivos/" + f.getName());
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("image/png");
                i.putExtra(Intent.EXTRA_STREAM, uri);
                if (texto != null && texto.length() > 0) i.putExtra(Intent.EXTRA_TEXT, texto);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                act.startActivity(Intent.createChooser(i, "Compartir imagen"));
            } catch (Exception e) {
                Log.e(TAG, "no se pudo compartir", e);
            }
        }

        /** Guarda un PNG en la carpeta de imágenes del teléfono y avisa. */
        @JavascriptInterface
        public String guardarImagen(String base64Png, String nombre) {
            try {
                byte[] datos = Base64.decode(base64Png, Base64.DEFAULT);
                File dir = new File(act.getExternalFilesDir(null), "imagenes");
                if (!dir.isDirectory() && !dir.mkdirs()) return "";
                File f = new File(dir, nombre == null || nombre.length() == 0 ? "imagen.png" : nombre);
                FileOutputStream out = new FileOutputStream(f);
                try { out.write(datos); } finally { out.close(); }
                return f.getAbsolutePath();
            } catch (Exception e) {
                Log.e(TAG, "no se pudo guardar", e);
                return "";
            }
        }
    }

    /** Servidor mínimo en 127.0.0.1 que sirve assets/ como raíz. */
    static class Servidor {
        private final Activity act;
        private ServerSocket ss;
        private Thread hilo;

        Servidor(Activity a) { act = a; }

        int puerto() { return ss.getLocalPort(); }

        void arrancar() throws IOException {
            ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            hilo = new Thread(new Runnable() {
                public void run() {
                    while (!ss.isClosed()) {
                        Socket c = null;
                        try {
                            c = ss.accept();
                            atender(c);
                        } catch (IOException e) {
                            // se cierra y se sigue
                        } finally {
                            if (c != null) try { c.close(); } catch (IOException ignored) {}
                        }
                    }
                }
            }, "servidor-ia");
            hilo.setDaemon(true);
            hilo.start();
        }

        void parar() {
            try { if (ss != null) ss.close(); } catch (IOException ignored) {}
            ss = null;
        }

        private void atender(Socket c) throws IOException {
            InputStream in = new BufferedInputStream(c.getInputStream());
            StringBuilder cabeza = new StringBuilder();
            int prev = 0, cur;
            while ((cur = in.read()) != -1) {
                cabeza.append((char) cur);
                if (cabeza.length() > 8192) break;
                if (prev == '\n' && cur == '\n') break;
                prev = cur;
            }
            String primera = cabeza.toString().split("\r?\n")[0];
            String[] partes = primera.split(" ");
            OutputStream out = c.getOutputStream();
            if (partes.length < 2 || !"GET".equals(partes[0])) {
                responderTexto(out, 400, "pedido no válido");
                return;
            }
            String ruta = partes[1];
            int q = ruta.indexOf('?');
            if (q >= 0) ruta = ruta.substring(0, q);
            if (ruta.equals("/") || ruta.isEmpty()) ruta = "/index.html";
            if (ruta.contains("..")) { responderTexto(out, 403, "no"); return; }
            String asset = ruta.substring(1);

            InputStream f = null;
            try { f = act.getAssets().open(asset); } catch (IOException e) { f = null; }
            if (f == null) { responderTexto(out, 404, "no está"); return; }

            int largo = f.available();
            String tipo = tipo(asset);
            StringBuilder h = new StringBuilder();
            h.append("HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: ").append(tipo).append("\r\n");
            h.append("Content-Length: ").append(largo).append("\r\n");
            h.append("Cache-Control: max-age=31536000\r\n");
            /* aislamiento: permite varios hilos en WebAssembly */
            h.append("Cross-Origin-Opener-Policy: same-origin\r\n");
            h.append("Cross-Origin-Embedder-Policy: require-corp\r\n");
            h.append("Cross-Origin-Resource-Policy: cross-origin\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes("UTF-8"));
            byte[] buf = new byte[65536];
            int n;
            try {
                while ((n = f.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                try { f.close(); } catch (IOException ignored) {}
            }
            out.flush();
        }

        private static void responderTexto(OutputStream out, int codigo, String msg) throws IOException {
            byte[] cuerpo = msg.getBytes("UTF-8");
            String h = "HTTP/1.1 " + codigo + " Error\r\nContent-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + cuerpo.length + "\r\nConnection: close\r\n\r\n";
            out.write(h.getBytes("UTF-8"));
            out.write(cuerpo);
            out.flush();
        }

        private static String tipo(String nombre) {
            String n = nombre.toLowerCase(Locale.US);
            if (n.endsWith(".html")) return "text/html; charset=utf-8";
            if (n.endsWith(".js") || n.endsWith(".mjs")) return "text/javascript; charset=utf-8";
            if (n.endsWith(".json") || n.endsWith(".jinja")) return "application/json; charset=utf-8";
            if (n.endsWith(".wasm")) return "application/wasm";
            if (n.endsWith(".onnx")) return "application/octet-stream";
            if (n.endsWith(".css")) return "text/css; charset=utf-8";
            if (n.endsWith(".png")) return "image/png";
            if (n.endsWith(".txt")) return "text/plain; charset=utf-8";
            return "application/octet-stream";
        }
    }
}
