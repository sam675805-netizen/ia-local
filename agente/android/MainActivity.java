package com.mundocubos.agente;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Mundo Cubos Agente: PicoClaw dentro del APK, con un modelo local servido en
 * 127.0.0.1. Sin Termux, sin cuentas, sin internet.
 *
 * Modelos:
 * - Qwen3 1.7B viene DENTRO de la app (assets). Se copia una vez a su carpeta.
 * - Qwen3 4B se baja desde la app la primera vez y se comprueba el sha256
 *   antes de usarlo; si no cuadra, se borra y no se usa.
 *
 * Cómo se ejecuta sin pelear con Android: los binarios van en lib/arm64-v8a/
 * (nombre de librería, como los publica PicoClaw) y el sistema los extrae al
 * instalar a nativeLibraryDir, que es la única carpeta con permiso de ejecución
 * para una app (desde Android 10 la carpeta de datos no lo tiene).
 */
public class MainActivity extends Activity {

    static final String TAG = "MCAgente";
    static final int PUERTO_MODELO = 8765;
    static final int[] PUERTOS_PANEL = {3001, 8080, 18800, 8000};

    /** Un modelo que la app sabe usar. */
    static class Modelo {
        final String id, nombre, url, sha256, nota;
        final long bytes;
        final boolean incluido;
        Modelo(String id, String nombre, String url, String sha256, long bytes,
               boolean incluido, String nota) {
            this.id = id; this.nombre = nombre; this.url = url;
            this.sha256 = sha256; this.bytes = bytes; this.incluido = incluido;
            this.nota = nota;
        }
        String peso() { return String.format("%.2f GB", bytes / 1e9); }
    }

    static final Modelo M_1_7 = new Modelo(
            "qwen3-1.7b", "Qwen3 1.7B",
            "", "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
            1107409472L, true, "va cómodo en este teléfono");

    static final Modelo M_3 = new Modelo(
            "qwen2.5-3b", "Qwen2.5 3B",
            "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            "626b4a6678b86442240e33df819e00132d3ba7dddfe1cdc4fbb18e0a9615c62d",
            2104932768L, false, "va lento, pero usable");

    static final Modelo M_4 = new Modelo(
            "qwen3-4b", "Qwen3 4B",
            "https://huggingface.co/unsloth/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
            "f6f851777709861056efcdad3af01da38b31223a3ba26e61a4f8bf3a2195813a",
            2497281312L, false,
            "va al límite: puede cerrarse por falta de memoria en un teléfono de 8 GB");

    static final Modelo[] MODELOS = {M_1_7, M_3, M_4};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView estado;
    private TextView barra;
    private TextView registro;
    private TextView cual;
    private LinearLayout raiz;
    private ProgressBar progreso;
    private WebView web;
    private Process procesoModelo;
    private Process procesoAgente;
    private final StringBuilder bitacora = new StringBuilder();
    private volatile boolean cancelado = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        construirInterfaz();
        arrancar();
    }

    // ---------------------------------------------------------------- interfaz

    private void construirInterfaz() {
        raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);

        LinearLayout cabecera = new LinearLayout(this);
        cabecera.setOrientation(LinearLayout.HORIZONTAL);
        cabecera.setPadding(24, 18, 12, 6);

        cual = new TextView(this);
        cual.setTextSize(14);
        LinearLayout.LayoutParams w = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cabecera.addView(cual, w);

        Button cambiar = new Button(this);
        cambiar.setText("Cambiar");
        cambiar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { elegirModelo(); }
        });
        cabecera.addView(cambiar);

        estado = new TextView(this);
        estado.setPadding(24, 6, 24, 6);
        estado.setTextSize(15);

        progreso = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progreso.setMax(100);

        registro = new TextView(this);
        registro.setTextSize(11);
        registro.setPadding(24, 8, 24, 24);
        registro.setTextIsSelectable(true);

        ScrollView sc = new ScrollView(this);
        sc.addView(registro);

        raiz.addView(cabecera);
        raiz.addView(estado);
        raiz.addView(progreso);
        raiz.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(raiz);
    }

    private Modelo modeloElegido() {
        SharedPreferences p = getSharedPreferences("agente", MODE_PRIVATE);
        String id = p.getString("modelo", M_1_7.id);
        for (Modelo m : MODELOS) if (m.id.equals(id)) return m;
        return M_1_7;
    }

    private void elegirModelo() {
        final Modelo actual = modeloElegido();
        String[] nombres = new String[MODELOS.length];
        for (int i = 0; i < MODELOS.length; i++) {
            Modelo m = MODELOS[i];
            File f = archivoDe(m);
            String donde = m.incluido ? "viene dentro de la app" : (f.isFile() ? "ya descargado" : "se descarga al elegirlo");
            nombres[i] = m.nombre + " · " + m.peso() + " · " + donde + " — " + m.nota;
        }
        new AlertDialog.Builder(this)
            .setTitle("Modelo")
            .setSingleChoiceItems(nombres, indiceDe(actual), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int cual) {
                    d.dismiss();
                    SharedPreferences.Editor e = getSharedPreferences("agente", MODE_PRIVATE).edit();
                    e.putString("modelo", MODELOS[cual].id);
                    e.apply();
                    reiniciar();
                }
            })
            .setNegativeButton("Cancelar", null)
            .setMessage("Este teléfono tiene 8 GB de memoria. Lo medido hasta ahora: "
                      + "1.7B va cómodo, 3B va lento pero usable, 4B va al límite y "
                      + "puede cerrarse por falta de memoria. 7B u 8B no caben.")
            .show();
    }

    private static int indiceDe(Modelo m) {
        for (int i = 0; i < MODELOS.length; i++) if (MODELOS[i].id.equals(m.id)) return i;
        return 0;
    }

    private void pon(final String texto) {
        Log.i(TAG, texto);
        ui.post(new Runnable() { public void run() { estado.setText(texto); } });
    }

    private void log(final String linea) {
        Log.i(TAG, linea);
        ui.post(new Runnable() {
            public void run() {
                bitacora.append(linea).append('\n');
                if (bitacora.length() > 12000) bitacora.delete(0, bitacora.length() - 12000);
                registro.setText(bitacora.toString());
            }
        });
    }

    private void pct(final int p) {
        ui.post(new Runnable() { public void run() { progreso.setProgress(p); } });
    }

    private void pintarCabecera(final Modelo m) {
        ui.post(new Runnable() {
            public void run() { cual.setText("Modelo: " + m.nombre + " · " + m.peso()); }
        });
    }

    // ---------------------------------------------------------------- arranque

    private File carpetaModelos() {
        File d = new File(getFilesDir(), "modelos");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    private File archivoDe(Modelo m) { return new File(carpetaModelos(), m.id + ".gguf"); }

    private void reiniciar() {
        cancelado = true;
        matar(procesoAgente); matar(procesoModelo);
        procesoAgente = null; procesoModelo = null;
        bitacora.setLength(0);
        ui.post(new Runnable() { public void run() {
            if (web != null) { raiz.removeView(web); web.destroy(); web = null; }
            registro.setText("");
        }});
        arrancar();
    }

    private void arrancar() {
        final Modelo m = modeloElegido();
        pintarCabecera(m);
        new Thread(new Runnable() { public void run() { ciclo(m); } }, "arranque").start();
    }

    private void ciclo(Modelo m) {
        cancelado = false;
        try {
            File modelo = archivoDe(m);

            if (m.incluido) {
                pon("Preparando el modelo la primera vez…");
                copiarDeAssets(m, modelo);
            } else if (!modelo.isFile()) {
                pon("Este modelo no está descargado.");
                log("falta " + modelo.getName() + " (" + m.peso() + ")");
                if (!bajar(m, modelo)) return;
            } else {
                pon("Comprobando el modelo descargado…");
                if (!hashCuadra(modelo, m.sha256)) {
                    log("el archivo no cuadra con su sha256: se borra y no se usa");
                    modelo.delete();
                    pon("El archivo descargado no cuadraba. Se borró; vuelve a elegir el modelo.");
                    return;
                }
            }
            if (cancelado) return;

            File config = escribirConfig(m, modelo);
            log("modelo: " + modelo.getAbsolutePath() + " (" + modelo.length() + " bytes)");
            log("config: " + config.getAbsolutePath());

            pon("Arrancando el modelo local (" + m.nombre + ")…");
            procesoModelo = lanzar("libllama-server.so", new String[]{
                    "--model", modelo.getAbsolutePath(),
                    "--host", "127.0.0.1",
                    "--port", String.valueOf(PUERTO_MODELO),
                    "--ctx-size", "4096",
                    "--threads", "4",
                    "--jinja"
            }, "modelo.log");
            if (!esperarPuerto(PUERTO_MODELO, 240000)) {
                pon("El modelo no abrió el puerto " + PUERTO_MODELO + ". Abajo está el registro.");
                return;
            }
            log("modelo escuchando en 127.0.0.1:" + PUERTO_MODELO);

            pon("Arrancando PicoClaw…");
            procesoAgente = lanzar("libpicoclaw.so", new String[]{"gateway"}, "picoclaw.log");
            int puerto = -1;
            long hasta = System.currentTimeMillis() + 90000;
            while (System.currentTimeMillis() < hasta && puerto < 0) {
                for (int p : PUERTOS_PANEL) if (escucha(p)) { puerto = p; break; }
                if (puerto < 0) Thread.sleep(1500);
            }
            if (puerto < 0) {
                pon("PicoClaw arrancó pero no encontré su panel. Abajo está el registro.");
                volcar("picoclaw.log");
                return;
            }
            log("panel en 127.0.0.1:" + puerto);
            abrirPanel("http://127.0.0.1:" + puerto + "/");
            ui.post(new Runnable() { public void run() {
                estado.setText("Listo · " + modeloElegido().nombre + " · " + modeloElegido().peso());
                progreso.setVisibility(View.GONE);
            }});
        } catch (Exception e) {
            pon("Fallo: " + e);
            log("excepción: " + e);
        }
    }

    // ---------------------------------------------------------------- modelo

    private void copiarDeAssets(Modelo m, File destino) throws IOException {
        if (destino.isFile() && destino.length() == m.bytes) {
            log("modelo ya copiado (" + destino.length() + " bytes)");
            return;
        }
        InputStream in = getAssets().open("modelo/" + m.id + ".gguf");
        File tmp = new File(destino.getPath() + ".parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[1 << 20];
        long hecho = 0; int n, ultimo = -1;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                hecho += n;
                int p = (int) (hecho * 100 / m.bytes);
                if (p != ultimo && p % 2 == 0) { ultimo = p; pct(p); }
            }
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (tmp.length() != m.bytes || !tmp.renameTo(destino)) {
            tmp.delete();
            throw new IOException("la copia del modelo no quedó completa");
        }
        log("modelo copiado: " + destino.length() + " bytes");
        pct(100);
    }

    /** Baja el modelo y solo lo deja si el sha256 cuadra. */
    private boolean bajar(Modelo m, File destino) {
        File tmp = new File(destino.getPath() + ".parcial");
        pon("Descargando " + m.nombre + " (" + m.peso() + ")…");
        log("descarga: " + m.url);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(m.url).openConnection();
            c.setConnectTimeout(30000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(true);
            long total = c.getContentLengthLong();
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[1 << 20];
            long hecho = 0; int n, ultimo = -1;
            try {
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    hecho += n;
                    int p = total > 0 ? (int) (hecho * 100 / total) : 0;
                    if (p != ultimo && p % 2 == 0) { ultimo = p; pct(p); }
                    if (cancelado) throw new IOException("cancelado");
                }
            } finally {
                try { out.close(); } catch (IOException ignored) {}
                try { in.close(); } catch (IOException ignored) {}
            }
        } catch (IOException e) {
            log("la descarga falló: " + e);
            tmp.delete();
            pon("No se pudo descargar. Revisa la conexión y vuelve a elegir el modelo.");
            return false;
        } finally {
            if (c != null) c.disconnect();
        }

        if (tmp.length() != m.bytes) {
            log("tamaño inesperado: " + tmp.length() + " de " + m.bytes);
            tmp.delete();
            pon("La descarga no quedó completa. Se borró; vuelve a intentar.");
            return false;
        }
        pon("Comprobando la descarga…");
        if (!hashCuadra(tmp, m.sha256)) {
            log("sha256 no cuadra: se borra y no se usa");
            tmp.delete();
            pon("El archivo no cuadra con su huella. Se borró y no se usará.");
            return false;
        }
        if (!tmp.renameTo(destino)) {
            tmp.delete();
            pon("No se pudo dejar el modelo en su carpeta.");
            return false;
        }
        log("descarga verificada: " + destino.length() + " bytes");
        pct(100);
        return true;
    }

    private boolean hashCuadra(File f, String esperado) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(f);
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            in.close();
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) sb.append(String.format("%02x", x));
            String real = sb.toString();
            if (!real.equals(esperado)) log("sha256 real: " + real);
            return real.equals(esperado);
        } catch (Exception e) {
            log("no pude calcular el sha256: " + e);
            return false;
        }
    }

    // ---------------------------------------------------------------- piezas

    private File escribirConfig(Modelo m, File modelo) throws IOException {
        File dir = new File(getFilesDir(), ".picoclaw");
        File espacio = new File(dir, "workspace");
        if (!espacio.isDirectory() && !espacio.mkdirs()) throw new IOException("sin workspace");
        File cfg = new File(dir, "config.json");
        String json = "{\n"
            + "  \"version\": 3,\n"
            + "  \"agents\": {\n"
            + "    \"defaults\": {\n"
            + "      \"workspace\": \"" + espacio.getAbsolutePath() + "\",\n"
            + "      \"restrict_to_workspace\": true,\n"
            + "      \"model_name\": \"local\",\n"
            + "      \"max_tokens\": 1024,\n"
            + "      \"context_window\": 4096,\n"
            + "      \"temperature\": 0.7,\n"
            + "      \"max_tool_iterations\": 5\n"
            + "    }\n"
            + "  },\n"
            + "  \"model_list\": [\n"
            + "    {\n"
            + "      \"model_name\": \"local\",\n"
            + "      \"model\": \"openai/" + m.id + "\",\n"
            + "      \"api_keys\": [\"local\"],\n"
            + "      \"api_base\": \"http://127.0.0.1:" + PUERTO_MODELO + "/v1\"\n"
            + "    }\n"
            + "  ]\n"
            + "}\n";
        FileOutputStream out = new FileOutputStream(cfg);
        try { out.write(json.getBytes("UTF-8")); } finally { out.close(); }
        return cfg;
    }

    private Process lanzar(String nombre, String[] args, String logNombre) throws IOException {
        File bin = new File(getApplicationInfo().nativeLibraryDir, nombre);
        if (!bin.isFile()) throw new IOException("falta el binario " + bin);
        List<String> cmd = new ArrayList<String>();
        cmd.add(bin.getAbsolutePath());
        for (String a : args) cmd.add(a);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(getFilesDir());
        pb.environment().put("HOME", getFilesDir().getAbsolutePath());
        pb.environment().put("TMPDIR", getFilesDir().getAbsolutePath());
        pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
        pb.environment().put("PICOCLAW_GATEWAY_HOST", "127.0.0.1");
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(getFilesDir(), logNombre));
        log("lanzado: " + bin.getName() + " " + String.join(" ", args));
        return pb.start();
    }

    private boolean escucha(int puerto) {
        Socket s = new Socket();
        try { s.connect(new InetSocketAddress("127.0.0.1", puerto), 300); return true; }
        catch (IOException e) { return false; }
        finally { try { s.close(); } catch (IOException ignored) {} }
    }

    private boolean esperarPuerto(int puerto, long maxMs) throws InterruptedException {
        long hasta = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < hasta) {
            if (escucha(puerto)) return true;
            if (procesoModelo != null && !vivo(procesoModelo)) {
                log("el proceso del modelo terminó antes de tiempo");
                volcar("modelo.log");
                return false;
            }
            Thread.sleep(1000);
        }
        volcar("modelo.log");
        return false;
    }

    private static boolean vivo(Process p) {
        try { p.exitValue(); return false; } catch (IllegalThreadStateException e) { return true; }
    }

    private void volcar(String archivo) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(new File(getFilesDir(), archivo)), "UTF-8"));
            String l; int n = 0;
            while ((l = r.readLine()) != null && n++ < 60) log("  " + l);
            r.close();
        } catch (IOException e) { log("(no pude leer " + archivo + ")"); }
    }

    private void abrirPanel(final String url) {
        ui.post(new Runnable() {
            public void run() {
                web = new WebView(MainActivity.this);
                WebSettings s = web.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setAllowFileAccess(false);
                raiz.addView(web, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
                web.loadUrl(url);
            }
        });
    }

    private static void matar(Process p) {
        if (p == null) return;
        try { p.destroy(); } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        cancelado = true;
        matar(procesoAgente); matar(procesoModelo);
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}
