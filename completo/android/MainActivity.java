package com.mundocubos.vm;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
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
import java.io.RandomAccessFile;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Mundo Cubos VM (completa): Linux dentro del APK con QEMU, modelo local nativo y
 * una prueba de punta a punta.
 *
 * Reparto de trabajo, a propósito:
 * - El INVITADO (Alpine + QEMU) hace lo que es texto y lógica: Python, el agente.
 * - El MODELO corre NATIVO en el teléfono (llama-server en 127.0.0.1:8765). El
 *   invitado lo alcanza en 10.0.2.2:8765, que es el host desde dentro de QEMU.
 *
 * Al arrancar, un servicio del invitado pregunta al modelo y deja en la consola
 * una línea "PRUEBA_OK segundos=... respuesta=...". Esta pantalla la lee y la
 * muestra: eso dice, de un golpe, que el Linux arranca, que el modelo responde y
 * que el invitado lo alcanza.
 */
public class MainActivity extends Activity {

    static final String TAG = "MCVM";
    static final int PUERTO_MODELO = 8765;
    static final long BYTES_MODELO = 1107409472L;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView estado;
    private TextView respuesta;
    private ProgressBar progreso;
    private TextView registro;
    private LinearLayout raiz;
    private final StringBuilder bitacora = new StringBuilder();
    private Process qemu;
    private Process modelo;
    private volatile boolean fin = false;
    private EditText caja;
    private TextView chat;
    private CheckBox conHermes;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        construirInterfaz();
        new Thread(new Runnable() { public void run() { ciclo(); } }, "arranque").start();
    }

    private void construirInterfaz() {
        raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);

        estado = new TextView(this);
        estado.setPadding(24, 22, 24, 6);
        estado.setTextSize(15);
        estado.setTypeface(Typeface.DEFAULT_BOLD);
        estado.setText("1. Preparando…");

        respuesta = new TextView(this);
        respuesta.setPadding(24, 4, 24, 8);
        respuesta.setTextSize(15);

        progreso = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progreso.setMax(100);

        registro = new TextView(this);
        registro.setTextSize(11);
        registro.setPadding(24, 8, 24, 24);
        registro.setTextIsSelectable(true);

        Button b = new Button(this);
        b.setText("Ver el registro otra vez");
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { ui.post(new Runnable() { public void run() { registro.setText(bitacora.toString()); }}); }
        });

        chat = new TextView(this);
        chat.setPadding(24, 4, 24, 8);
        chat.setTextSize(14);
        chat.setTextIsSelectable(true);

        conHermes = new CheckBox(this);
        conHermes.setText("Hablar con Hermes (invitado)");
        conHermes.setChecked(true);

        caja = new EditText(this);
        caja.setHint("Escribe y pulsa Enviar");
        caja.setTextSize(15);

        Button enviar = new Button(this);
        enviar.setText("Enviar");
        enviar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { mandar(); }
        });

        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        fila.addView(caja, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        fila.addView(enviar);

        ScrollView sc = new ScrollView(this);
        sc.addView(registro);

        raiz.addView(estado);
        raiz.addView(respuesta);
        raiz.addView(progreso);
        raiz.addView(chat);
        raiz.addView(conHermes);
        raiz.addView(fila);
        raiz.addView(sc, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        raiz.addView(b);
        setContentView(raiz);
    }

    private void paso(final String t) {
        Log.i(TAG, t);
        ui.post(new Runnable() { public void run() { estado.setText(t); } });
    }

    private void log(final String l) {
        Log.i(TAG, l);
        ui.post(new Runnable() {
            public void run() {
                bitacora.append(l).append('\n');
                if (bitacora.length() > 14000) bitacora.delete(0, bitacora.length() - 14000);
                registro.setText(bitacora.toString());
            }
        });
    }

    private void pct(final int p) {
        ui.post(new Runnable() { public void run() { progreso.setProgress(p); } });
    }

    private void di(final String t) {
        ui.post(new Runnable() { public void run() { respuesta.setText(t); } });
    }

    // --------------------------------------------------------------- ciclo

    private void ciclo() {
        try {
            File vm = new File(getFilesDir(), "vm");
            if (!vm.isDirectory() && !vm.mkdirs()) throw new IOException("sin carpeta vm");

            paso("1. Preparando el disco del sistema…");
            prepararDisco(vm);

            paso("2. Preparando el modelo…");
            File mod = new File(getFilesDir(), "modelos/qwen3-1.7b.gguf");
            copiarModelo(mod);

            paso("3. Arrancando el modelo local (Qwen3 1.7B)…");
            modelo = lanzarModelo(mod);
            if (!esperarPuerto(PUERTO_MODELO, 240000)) {
                paso("3. El modelo no abrió el puerto. Abajo está el registro.");
                return;
            }
            log("modelo escuchando en 127.0.0.1:" + PUERTO_MODELO);

            paso("4. Arrancando Linux (QEMU)…");
            qemu = lanzarQemu(vm);

            paso("5. Esperando al invitado y su prueba contra el modelo…");
            vigilarPrueba(vm, qemu, 900000);
        } catch (Exception e) {
            paso("Fallo: " + e);
            log("excepción: " + e);
        }
    }

    private void prepararDisco(File vm) throws IOException {
        copiarAsset("vmlinuz-virt", new File(vm, "vmlinuz-virt"));
        copiarAsset("initramfs-virt", new File(vm, "initramfs-virt"));
        File disco = new File(vm, "base.img");
        if (disco.isFile() && disco.length() > 100L * 1024 * 1024) { log("disco ya preparado"); return; }
        long t0 = System.currentTimeMillis();
        InputStream in = new GZIPInputStream(getAssets().open("base.img.gz"), 65536);
        File tmp = new File(vm, "base.img.parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[1 << 20];
        long total = 0; int n;
        try {
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; }
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (!tmp.renameTo(disco)) throw new IOException("no se pudo dejar el disco");
        log("disco listo: " + total + " bytes en " + (System.currentTimeMillis() - t0) + " ms");
        pct(100);
    }

    private void copiarAsset(String nombre, File destino) throws IOException {
        if (destino.isFile() && destino.length() > 0) return;
        InputStream in = getAssets().open(nombre);
        File tmp = new File(destino.getPath() + ".parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[65536];
        int n;
        try { while ((n = in.read(buf)) > 0) out.write(buf, 0, n); }
        finally { try { out.close(); } catch (IOException ignored) {} try { in.close(); } catch (IOException ignored) {} }
        if (!tmp.renameTo(destino)) throw new IOException("no pude copiar " + nombre);
    }

    private void copiarModelo(File destino) throws IOException {
        if (destino.isFile() && destino.length() == BYTES_MODELO) { log("modelo ya copiado"); return; }
        File dir = destino.getParentFile();
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        long t0 = System.currentTimeMillis();
        InputStream in = getAssets().open("modelo/qwen3-1.7b.gguf");
        File tmp = new File(destino.getPath() + ".parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[1 << 20];
        long hecho = 0; int n, ultimo = -1;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                hecho += n;
                int p = (int) (hecho * 100 / BYTES_MODELO);
                if (p != ultimo && p % 2 == 0) { ultimo = p; pct(p); }
            }
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (tmp.length() != BYTES_MODELO || !tmp.renameTo(destino)) {
            tmp.delete();
            throw new IOException("la copia del modelo no quedó completa");
        }
        log("modelo copiado: " + destino.length() + " bytes en " + (System.currentTimeMillis() - t0) + " ms");
        pct(100);
    }

    private Process lanzarModelo(File mod) throws IOException {
        File bin = new File(getApplicationInfo().nativeLibraryDir, "libllama-server.so");
        ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                "--model", mod.getAbsolutePath(),
                "--host", "127.0.0.1", "--port", String.valueOf(PUERTO_MODELO),
                "--ctx-size", "4096", "--threads", "4", "--jinja");
        pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(getFilesDir(), "modelo.log"));
        log("lanzando llama-server con " + mod.getName());
        return pb.start();
    }

    private Process lanzarQemu(File vm) throws IOException {
        File bin = new File(getApplicationInfo().nativeLibraryDir, "libqemu.so");
        List<String> cmd = new ArrayList<String>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-M"); cmd.add("virt");
        cmd.add("-cpu"); cmd.add("max");
        cmd.add("-m"); cmd.add("2048");
        cmd.add("-smp"); cmd.add("4");
        cmd.add("-kernel"); cmd.add(new File(vm, "vmlinuz-virt").getAbsolutePath());
        cmd.add("-initrd"); cmd.add(new File(vm, "initramfs-virt").getAbsolutePath());
        cmd.add("-append"); cmd.add("root=/dev/vda rw console=ttyAMA0");
        cmd.add("-drive"); cmd.add("file=" + new File(vm, "base.img").getAbsolutePath() + ",if=virtio,format=raw");
        cmd.add("-netdev"); cmd.add("user,id=n0,hostfwd=tcp:127.0.0.1:18642-:8642");
        cmd.add("-device"); cmd.add("virtio-net-device,netdev=n0");
        cmd.add("-nographic");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(vm);
        pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
        pb.environment().put("TMPDIR", getFilesDir().getAbsolutePath());
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(vm, "qemu.log"));
        log("lanzando QEMU (virt, 2 GB, 4 núcleos, modelo en 10.0.2.2:" + PUERTO_MODELO + ")");
        return pb.start();
    }

    /** Lee la consola de QEMU buscando la línea de la prueba. */
    private void vigilarPrueba(File vm, Process p, long maxMs) throws InterruptedException {
        File logQ = new File(vm, "qemu.log");
        long hasta = System.currentTimeMillis() + maxMs;
        long leido = 0;
        while (System.currentTimeMillis() < hasta && !fin) {
            if (p != null) {
                try { p.exitValue(); log("QEMU terminó con código " + p.exitValue()); return; }
                catch (IllegalThreadStateException vivo) { }
            }
            try {
                if (logQ.isFile() && logQ.length() > leido) {
                    RandomAccessFile f = new RandomAccessFile(logQ, "r");
                    f.seek(leido);
                    String linea;
                    while ((linea = f.readLine()) != null) {
                        leido = f.getFilePointer();
                        if (linea.contains("PRUEBA_OK")) {
                            fin = true;
                            String seg = entre(linea, "segundos=", " ");
                            String resp = linea.substring(linea.indexOf("respuesta=") + 10);
                            log("consola: " + linea);
                            di("El modelo respondió en " + seg + " s:\n" + resp);
                            paso("6. Listo: el invitado alcanzó el modelo.");
                        } else if (linea.contains("PRUEBA_FALLO")) {
                            fin = true;
                            log("consola: " + linea);
                            di("El invitado no pudo hablar con el modelo. Mira el registro.");
                            paso("6. Falló la prueba contra el modelo.");
                        } else if (linea.contains("PRUEBA_ESPERA")) {
                            log("consola: " + linea);
                        } else if (linea.trim().length() > 0 && linea.contains("Linux version")) {
                            log("el invitado empezó a arrancar");
                        }
                    }
                    f.close();
                }
            } catch (IOException e) {
                log("(no pude leer la consola: " + e + ")");
            }
            Thread.sleep(1500);
        }
        if (!fin) paso("5. Se acabó el tiempo de espera. Abajo está la consola.");
    }

    /** Manda la pregunta al invitado (Hermes) o al modelo directo, y muestra la respuesta. */
    private void mandar() {
        final String texto = caja.getText().toString().trim();
        if (texto.length() == 0) return;
        final boolean porHermes = conHermes.isChecked();
        caja.setText("");
        chat.setText(chat.getText() + "\nYo: " + texto + "\n");
        new Thread(new Runnable() {
            public void run() {
                int puerto = porHermes ? 18642 : PUERTO_MODELO;
                String quien = porHermes ? "Hermes" : "modelo";
                long t0 = System.currentTimeMillis();
                try {
                    URL u = new URL("http://127.0.0.1:" + puerto + "/v1/chat/completions");
                    HttpURLConnection c = (HttpURLConnection) u.openConnection();
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(600000);
                    c.setRequestProperty("Content-Type", "application/json");
                    c.setRequestProperty("Authorization", "Bearer local");
                    String cuerpo = "{\"model\":\"local\",\"messages\":[{\"role\":\"user\",\"content\":\""
                            + texto.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"}]}";
                    OutputStreamWriter w = new OutputStreamWriter(c.getOutputStream(), "UTF-8");
                    w.write(cuerpo); w.flush(); w.close();
                    int codigo = c.getResponseCode();
                    InputStream in = codigo >= 400 ? c.getErrorStream() : c.getInputStream();
                    BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                    StringBuilder sb = new StringBuilder(); String l;
                    while ((l = r.readLine()) != null) sb.append(l).append('\n');
                    r.close(); c.disconnect();
                    long seg = (System.currentTimeMillis() - t0) / 1000;
                    String cuerpoResp = sb.toString();
                    String cont = cuerpoResp;
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(cuerpoResp);
                        cont = o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                    } catch (Exception e) {
                        cont = "(" + codigo + ") " + cuerpoResp;
                    }
                    final String salida = cont.trim();
                    ui.post(new Runnable() { public void run() {
                        chat.setText(chat.getText() + (porHermes ? "Hermes" : "Modelo") + " (" + seg + " s): " + salida + "\n");
                    }});
                    log("respuesta de " + quien + " en " + seg + " s (" + codigo + ")");
                } catch (Exception e) {
                    final String err = String.valueOf(e);
                    ui.post(new Runnable() { public void run() {
                        chat.setText(chat.getText() + "No hubo respuesta de " + quien + ": " + err + "\n");
                    }});
                    log("fallo al hablar con " + quien + ": " + err);
                }
            }
        }, "chat").start();
    }

    private static String entre(String s, String a, String b) {
        int i = s.indexOf(a); if (i < 0) return "?";
        int j = s.indexOf(b, i + a.length()); if (j < 0) j = s.length();
        return s.substring(i + a.length(), j);
    }

    private boolean esperarPuerto(int puerto, long maxMs) throws InterruptedException {
        long hasta = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < hasta) {
            if (escucha(puerto)) return true;
            if (modelo != null) {
                try { modelo.exitValue(); log("el modelo terminó antes de tiempo"); return false; }
                catch (IllegalThreadStateException vivo) { }
            }
            Thread.sleep(1000);
        }
        return false;
    }

    private boolean escucha(int puerto) {
        Socket s = new Socket();
        try { s.connect(new InetSocketAddress("127.0.0.1", puerto), 300); return true; }
        catch (IOException e) { return false; }
        finally { try { s.close(); } catch (IOException ignored) {} }
    }

    @Override
    protected void onDestroy() {
        if (qemu != null) { try { qemu.destroy(); } catch (Exception ignored) {} }
        if (modelo != null) { try { modelo.destroy(); } catch (Exception ignored) {} }
        super.onDestroy();
    }
}
