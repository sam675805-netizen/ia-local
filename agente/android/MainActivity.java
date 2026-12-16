package com.mundocubos.agente;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * Mundo Cubos Agente: PicoClaw dentro del APK, con un modelo local servido en
 * 127.0.0.1. Sin Termux, sin cuentas, sin internet.
 *
 * Cómo se ejecuta sin pelear con Android:
 * - Los binarios van en lib/arm64-v8a/ (nombre de librería, como los publica PicoClaw).
 *   El sistema los extrae al instalar a nativeLibraryDir, que está etiquetado
 *   apk_data_file: ahí SÍ se puede ejecutar. Desde la carpeta de datos no se puede
 *   desde Android 10 (W^X).
 * - El modelo GGUF va en assets y se copia una sola vez a filesDir, porque
 *   llama-server necesita una ruta real, no un asset.
 * - llama-server escucha en 127.0.0.1:8765 con interfaz compatible con OpenAI.
 * - PicoClaw arranca con HOME apuntando a filesDir y su config ya apunta al modelo.
 * - El panel se abre en una vista web propia; no hay navegador ni Termux.
 */
public class MainActivity extends Activity {

    static final String TAG = "MCAgente";
    static final int PUERTO_MODELO = 8765;
    static final int[] PUERTOS_PANEL = {3001, 8080, 18800, 8000};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView estado;
    private ProgressBar barra;
    private TextView registro;
    private LinearLayout raiz;
    private WebView web;
    private Process procesoModelo;
    private Process procesoAgente;
    private final StringBuilder bitacora = new StringBuilder();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        construirInterfaz();
        new Thread(new Runnable() { public void run() { arrancarTodo(); } }, "arranque").start();
    }

    // ---------------------------------------------------------------- interfaz

    private void construirInterfaz() {
        raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);

        estado = new TextView(this);
        estado.setPadding(24, 24, 24, 8);
        estado.setTextSize(15);
        estado.setText("Preparando…");

        barra = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        barra.setMax(100);

        registro = new TextView(this);
        registro.setTextSize(11);
        registro.setPadding(24, 8, 24, 24);
        registro.setTextIsSelectable(true);

        Button reintentar = new Button(this);
        reintentar.setText("Reintentar");
        reintentar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { reiniciar(); }
        });

        ScrollView sc = new ScrollView(this);
        sc.addView(registro);

        raiz.addView(estado);
        raiz.addView(barra);
        raiz.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        raiz.addView(reintentar);
        setContentView(raiz);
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
                if (bitacora.length() > 8000) bitacora.delete(0, bitacora.length() - 8000);
                registro.setText(bitacora.toString());
            }
        });
    }

    private void progreso(final int pct) {
        ui.post(new Runnable() { public void run() { barra.setProgress(pct); } });
    }

    // ---------------------------------------------------------------- arranque

    private void reiniciar() {
        matar(procesoAgente);
        matar(procesoModelo);
        procesoAgente = null;
        procesoModelo = null;
        bitacora.setLength(0);
        ui.post(new Runnable() { public void run() {
            raiz.removeView(web);
            web = null;
            raiz.addView(estado, 0);
            raiz.addView(barra, 1);
        }});
        new Thread(new Runnable() { public void run() { arrancarTodo(); } }, "arranque").start();
    }

    private void arrancarTodo() {
        try {
            File casa = getFilesDir();
            File modelo = new File(casa, "modelos/qwen3-0.6b-q4_k_m.gguf");

            pon("Copiando el modelo la primera vez…");
            copiarModelo(modelo);

            File config = escribirConfig(casa, modelo);
            log("config: " + config.getAbsolutePath());

            pon("Arrancando el modelo local…");
            procesoModelo = lanzar("libllama-server.so", new String[]{
                    "--model", modelo.getAbsolutePath(),
                    "--host", "127.0.0.1",
                    "--port", String.valueOf(PUERTO_MODELO),
                    "--ctx-size", "4096",
                    "--threads", "4",
                    "--jinja"
            }, casa, "modelo.log");
            if (!esperarPuerto(PUERTO_MODELO, 180000)) {
                pon("El modelo no abrió el puerto " + PUERTO_MODELO + ". Revisa el registro.");
                return;
            }
            log("modelo escuchando en 127.0.0.1:" + PUERTO_MODELO);

            pon("Arrancando PicoClaw…");
            procesoAgente = lanzar("libpicoclaw.so", new String[]{"gateway"}, casa, "picoclaw.log");
            int puerto = -1;
            long hasta = System.currentTimeMillis() + 90000;
            while (System.currentTimeMillis() < hasta && puerto < 0) {
                for (int p : PUERTOS_PANEL) {
                    if (escucha(p)) { puerto = p; break; }
                }
                if (puerto < 0) Thread.sleep(1500);
            }
            if (puerto < 0) {
                pon("PicoClaw arrancó pero no encontré su panel. Revisa el registro.");
                volcar("picoclaw.log");
                return;
            }
            log("panel en 127.0.0.1:" + puerto);
            abrirPanel("http://127.0.0.1:" + puerto + "/");
            ui.post(new Runnable() { public void run() {
                raiz.removeView(estado);
                raiz.removeView(barra);
            }});
        } catch (Exception e) {
            pon("Fallo: " + e);
            log("excepción: " + e);
        }
    }

    // ---------------------------------------------------------------- piezas

    private void copiarModelo(File destino) throws IOException {
        if (destino.isFile() && destino.length() > 300L * 1024 * 1024) {
            log("modelo ya copiado (" + destino.length() + " bytes)");
            return;
        }
        File dir = destino.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("sin carpeta de modelos");
        InputStream in = getAssets().open("modelo/qwen3-0.6b-q4_k_m.gguf");
        long total = in.available();
        File tmp = new File(destino.getPath() + ".parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[1 << 20];
        long hecho = 0;
        int n, ultimo = -1;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                hecho += n;
                int pct = total > 0 ? (int) (hecho * 100 / total) : 0;
                if (pct != ultimo && pct % 2 == 0) { ultimo = pct; progreso(pct); }
            }
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (!tmp.renameTo(destino)) throw new IOException("no se pudo dejar el modelo en su sitio");
        log("modelo copiado: " + destino.length() + " bytes");
        progreso(100);
    }

    /** Escribe la configuración de PicoClaw apuntando al modelo local. */
    private File escribirConfig(File casa, File modelo) throws IOException {
        File dir = new File(casa, ".picoclaw");
        File espacio = new File(dir, "workspace");
        if (!espacio.isDirectory() && !espacio.mkdirs()) throw new IOException("sin workspace");
        File cfg = new File(dir, "config.json");
        String json = "{\n"
            + "  \"version\": 3,\n"
            + "  \"agents\": {\n"
            + "    \"defaults\": {\n"
            + "      \"workspace\": \"" + espacio.getAbsolutePath() + "\",\n"
            + "      \"restrict_to_workspace\": true,\n"
            + "      \"model_name\": \"qwen3-local\",\n"
            + "      \"max_tokens\": 1024,\n"
            + "      \"context_window\": 4096,\n"
            + "      \"temperature\": 0.7,\n"
            + "      \"max_tool_iterations\": 5\n"
            + "    }\n"
            + "  },\n"
            + "  \"model_list\": [\n"
            + "    {\n"
            + "      \"model_name\": \"qwen3-local\",\n"
            + "      \"model\": \"openai/qwen3-0.6b\",\n"
            + "      \"api_keys\": [\"local\"],\n"
            + "      \"api_base\": \"http://127.0.0.1:" + PUERTO_MODELO + "/v1\"\n"
            + "    }\n"
            + "  ]\n"
            + "}\n";
        FileOutputStream out = new FileOutputStream(cfg);
        try { out.write(json.getBytes("UTF-8")); } finally { out.close(); }
        return cfg;
    }

    /** Lanza un binario que viaja en lib/arm64-v8a (ruta ejecutable de la app). */
    private Process lanzar(String nombre, String[] args, File casa, String logNombre) throws IOException {
        File bin = new File(getApplicationInfo().nativeLibraryDir, nombre);
        if (!bin.isFile()) throw new IOException("falta el binario " + bin);
        List<String> cmd = new ArrayList<String>();
        cmd.add(bin.getAbsolutePath());
        for (String a : args) cmd.add(a);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(casa);
        pb.environment().put("HOME", casa.getAbsolutePath());
        pb.environment().put("TMPDIR", casa.getAbsolutePath());
        pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
        pb.environment().put("PICOCLAW_GATEWAY_HOST", "127.0.0.1");
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(casa, logNombre));
        log("lanzado: " + bin.getName() + " " + String.join(" ", args));
        return pb.start();
    }

    private boolean escucha(int puerto) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", puerto), 300);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            try { s.close(); } catch (IOException ignored) {}
        }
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
                    new java.io.FileInputStream(new File(getFilesDir(), archivo)), "UTF-8"));
            String l;
            int n = 0;
            while ((l = r.readLine()) != null && n++ < 60) log("  " + l);
            r.close();
        } catch (IOException e) {
            log("(no pude leer " + archivo + ")");
        }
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
        matar(procesoAgente);
        matar(procesoModelo);
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}
