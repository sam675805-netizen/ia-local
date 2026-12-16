package com.mundocubos.vm;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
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
import java.util.zip.GZIPInputStream;

/**
 * Mundo Cubos VM: un Linux de verdad dentro del APK, con QEMU.
 *
 * Por qué QEMU y no proot: un kernel de Android de fábrica no deja a una app
 * hospedar un contenedor (sin user namespaces y con cgroups restringidos), y
 * desde Android 10 tampoco deja ejecutar programas de la carpeta de datos. Una
 * máquina virtual trae su propio kernel: adentro es un Linux normal, con su
 * gestor de paquetes, y no hace falta ningún truco de targetSdk.
 *
 * La app solo ejecuta libqemu.so, que va en lib/arm64-v8a (carpeta con permiso
 * de ejecución). El modelo NO vive en el invitado: corre nativo en el teléfono
 * en 127.0.0.1 y el invitado lo ve en 10.0.2.2, que es el host para QEMU.
 */
public class MainActivity extends Activity {

    static final String TAG = "MCVM";
    static final int PUERTO_MODELO = 8765;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView estado;
    private ProgressBar progreso;
    private TextView registro;
    private LinearLayout raiz;
    private final StringBuilder bitacora = new StringBuilder();
    private Process qemu;
    private Process modelo;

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
        estado.setPadding(24, 22, 24, 8);
        estado.setTextSize(15);
        estado.setText("Preparando…");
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
        ScrollView sc = new ScrollView(this);
        sc.addView(registro);
        raiz.addView(estado);
        raiz.addView(progreso);
        raiz.addView(sc, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        raiz.addView(b);
        setContentView(raiz);
    }

    private void pon(final String t) {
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

    // --------------------------------------------------------------- ciclo

    private void ciclo() {
        try {
            File vm = new File(getFilesDir(), "vm");
            if (!vm.isDirectory() && !vm.mkdirs()) throw new IOException("sin carpeta vm");

            pon("Preparando el disco del sistema la primera vez…");
            prepararDisco(vm);

            pon("Arrancando Linux (QEMU)…");
            lanzarModeloSiHay();
            qemu = lanzarQemu(vm);

            pon("Esperando a que el invitado arranque…");
            boolean arriba = esperarArranque(qemu, 300000);
            if (arriba) {
                pon("Linux corriendo dentro de la app.");
            } else {
                pon("El invitado no terminó de arrancar. Abajo está el registro.");
            }
            volcarLog(vm);
        } catch (Exception e) {
            pon("Fallo: " + e);
            log("excepción: " + e);
        }
    }

    /** Copia el kernel y el initramfs, y descomprime el disco si hace falta. */
    private void prepararDisco(File vm) throws IOException {
        copiarAsset("vm/vmlinuz-virt", new File(vm, "vmlinuz-virt"), 0);
        copiarAsset("vm/initramfs-virt", new File(vm, "initramfs-virt"), 0);
        File disco = new File(vm, "base.img");
        if (disco.isFile() && disco.length() > 100L * 1024 * 1024) {
            log("disco ya preparado: " + disco.length() + " bytes");
            return;
        }
        pon("Descomprimiendo el disco del sistema (una sola vez)…");
        long t0 = System.currentTimeMillis();
        InputStream in = new GZIPInputStream(getAssets().open("vm/base.img.gz"), 65536);
        File tmp = new File(vm, "base.img.parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[1 << 20];
        long total = 0;
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total % (64L * 1024 * 1024) < (1 << 20)) pct((int) Math.min(99, total / (7L * 1024 * 1024)));
            }
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (!tmp.renameTo(disco)) throw new IOException("no se pudo dejar el disco en su sitio");
        long ms = System.currentTimeMillis() - t0;
        log("disco listo: " + total + " bytes en " + ms + " ms");
        pct(100);
    }

    private void copiarAsset(String asset, File destino, long esperado) throws IOException {
        if (destino.isFile() && (esperado == 0 || destino.length() == esperado)) return;
        InputStream in = getAssets().open(asset);
        File tmp = new File(destino.getPath() + ".parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[65536];
        int n;
        try {
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (!tmp.renameTo(destino)) throw new IOException("no pude copiar " + asset);
        log("copiado " + asset + " -> " + destino.length() + " bytes");
    }

    /** El modelo corre nativo; si no hay ninguno, el invitado igual arranca. */
    private void lanzarModeloSiHay() {
        File dir = new File(getFilesDir(), "modelos");
        File[] ggs = dir.listFiles();
        File modeloUsar = null;
        if (ggs != null) for (File f : ggs) if (f.getName().endsWith(".gguf") && f.length() > 100L * 1024 * 1024) modeloUsar = f;
        if (modeloUsar == null) {
            log("no hay modelo en la app: el invitado apuntará a 127.0.0.1:" + PUERTO_MODELO + " (10.0.2.2 desde adentro)");
            return;
        }
        try {
            File bin = new File(getApplicationInfo().nativeLibraryDir, "libllama-server.so");
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                    "--model", modeloUsar.getAbsolutePath(),
                    "--host", "127.0.0.1", "--port", String.valueOf(PUERTO_MODELO),
                    "--ctx-size", "4096", "--threads", "4", "--jinja");
            pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File(getFilesDir(), "modelo.log"));
            modelo = pb.start();
            log("modelo nativo lanzado: " + modeloUsar.getName());
        } catch (Exception e) {
            log("no pude lanzar el modelo: " + e);
        }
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
        cmd.add("-append"); cmd.add("root=/dev/vda rw console=ttyAMA0 quiet");
        cmd.add("-drive"); cmd.add("file=" + new File(vm, "base.img").getAbsolutePath() + ",if=virtio,format=raw");
        cmd.add("-netdev"); cmd.add("user,id=n0,hostfwd=tcp:127.0.0.1:18642-:8642,hostfwd=tcp:127.0.0.1:17080-:7080");
        cmd.add("-device"); cmd.add("virtio-net-device,netdev=n0");
        cmd.add("-nographic");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(vm);
        pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
        pb.environment().put("TMPDIR", getFilesDir().getAbsolutePath());
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(vm, "qemu.log"));
        log("lanzando QEMU (virt, 2 GB, 4 núcleos)");
        return pb.start();
    }

    /** Espera a que el invitado levante su red y responda en el puerto reenviado. */
    private boolean esperarArranque(Process p, long maxMs) throws InterruptedException {
        long hasta = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < hasta) {
            if (p != null) {
                try { p.exitValue(); log("QEMU terminó con código " + p.exitValue()); return false; }
                catch (IllegalThreadStateException vivo) { }
            }
            if (escucha(17080) || escucha(18642)) return true;
            Thread.sleep(2000);
        }
        return false;
    }

    private boolean escucha(int puerto) {
        Socket s = new Socket();
        try { s.connect(new InetSocketAddress("127.0.0.1", puerto), 300); return true; }
        catch (IOException e) { return false; }
        finally { try { s.close(); } catch (IOException ignored) {} }
    }

    private void volcarLog(File vm) {
        File f = new File(vm, "qemu.log");
        if (!f.isFile()) return;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String l; int n = 0;
            while ((l = r.readLine()) != null && n++ < 80) log("  " + l);
            r.close();
        } catch (IOException e) { log("(no pude leer qemu.log)"); }
    }

    @Override
    protected void onDestroy() {
        if (qemu != null) { try { qemu.destroy(); } catch (Exception ignored) {} }
        if (modelo != null) { try { modelo.destroy(); } catch (Exception ignored) {} }
        super.onDestroy();
    }
}
