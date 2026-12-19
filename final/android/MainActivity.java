package com.mundocubos.hermes;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputType;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Hermes Local: Linux dentro del APK (QEMU), Hermes ya instalado en el disco,
 * y el modelo local descargable.
 *
 * Cómo encaja:
 * - El disco del invitado (qcow2) viaja en assets y se copia tal cual: no se
 *   descomprime ni se reserva espacio de más, porque un qcow2 solo ocupa lo escrito.
 * - La app genera un token, lo pasa al invitado por la línea de kernel (api_token=)
 *   y con él habla con su API de control (7080, reenviada a 17080) para arrancar
 *   el agente, y con el agente mismo (8642, reenviada a 18642) para chatear.
 * - El modelo NO va en el APK: se baja desde aquí, se comprueba su sha256 y se
 *   sirve nativo en 127.0.0.1:8765. El invitado lo ve en 10.0.2.2:8765.
 *
 * El invitado y su receta vienen de romeomile/Hermes-Android-Linux (MIT,
 * Copyright (c) 2026 AI2TH). El aviso completo está en la sección Licencias.
 */
public class MainActivity extends Activity {

    static final String TAG = "MCHermes";
    /** Hermes lee el modelo y el endpoint de config.yaml; el servidor del modelo
     *  corre en el propio teléfono y el invitado lo ve en 10.0.2.2 (red de QEMU). */
    /** Configuracion del agente. La ventana NO va escrita aqui: se toma de
     *  ctxElegido(), el mismo numero con el que arranca el servidor. */
    /** Escapado minimo para meter un comando en el JSON de /vm/exec. */
    private static String json(String texto) {
        StringBuilder o = new StringBuilder("\"");
        for (int i = 0; i < texto.length(); i++) {
            char c = texto.charAt(i);
            if (c == '"' || c == '\\') o.append('\\').append(c);
            else if (c == '\n') o.append("\\n");
            else if (c < 0x20) o.append(' ');
            else o.append(c);
        }
        return o.append('"').toString();
    }

    /** Piso de contexto: Hermes rechaza cualquier ventana por debajo de 64.000
     *  tokens (agent/model_metadata.py: MINIMUM_CONTEXT_LENGTH). Es politica de
     *  Hermes, no del modelo, y se baja a 8.192 AL CONSTRUIR LA IMAGEN, no aqui:
     *  cuando la app llega, el gateway ya esta corriendo y ese modulo ya esta
     *  cargado en memoria, asi que editarlo en este momento no cambia nada en el
     *  proceso vivo (fue el fallo de la corrida 16).
     *
     *  Por eso esto solo LEE el valor que trae la imagen y lo deja en el informe.
     *  Si no es el esperado, se dice tal cual en vez de suponer que se arreglo. */
    static final int PISO_ESPERADO = 8192;
    private String pisoContexto = "no leido";

    private void leerPisoContexto() {
        String cmd = "python3 -c 'import agent.model_metadata as m; print(m.MINIMUM_CONTEXT_LENGTH)' 2>&1";
        String r = control("POST", "/vm/exec", "{\"cmd\":" + json(cmd) + ",\"timeout\":120}");
        log("piso de contexto en el invitado: " + r);
        // De la respuesta del invitado interesa el valor, no el JSON entero.
        String txt = r == null ? "" : r.trim();
        int i = txt.indexOf("\"stdout\"");
        if (i >= 0) {
            int a = txt.indexOf('"', txt.indexOf(':', i) + 1);
            int b = txt.indexOf('"', a + 1);
            if (a > 0 && b > a) txt = txt.substring(a + 1, b).replace("\\n", "").trim();
        }
        if (txt.length() > 40) txt = txt.substring(0, 40);
        pisoContexto = txt.length() == 0 ? "sin respuesta" : txt;
        if (pisoContexto.indexOf(String.valueOf(PISO_ESPERADO)) < 0) {
            log("AVISO: la imagen no trae el piso de contexto en " + PISO_ESPERADO
                + "; el agente va a rechazar la ventana del modelo");
        }
    }

    private String configModelo() {
        return "{\"settings\":{"
             + "\"model.provider\":\"custom\","
             + "\"model.base_url\":\"http://10.0.2.2:" + puertoDelModelo() + "/v1\","
             + "\"model.default\":\"local\","
             + "\"model.api_key\":\"local\","
             + "\"model.context_length\":\"" + contextoDeclarado() + "\"}}";
    }

    /** El invitado siempre manda api_key=local y habla con el puente; el puente
     *  es el que pone la clave del proveedor cuando contesta la nube. Si el
     *  puente no pudo abrir su puerto, se le habla directo al modelo local. */
    private int puertoDelModelo() {
        return puenteArriba ? PUERTO_PUENTE : PUERTO_MODELO;
    }

    /** La ventana que se le declara a Hermes. Con la nube se puede arrancar
     *  aunque el telefono no aguante el modelo local: el proveedor tiene su
     *  propia ventana, y el minimo util es el de siempre. */
    private int contextoDeclarado() {
        int c = ctxElegido();
        return c > 0 ? c : CTX_MINIMO;
    }
    static final int PUERTO_MODELO = 8765;
    /** El invitado habla con este puerto; el puente decide si va al modelo
     *  local (8765) o a la nube. Asi cambiar de uno a otro no toca al invitado. */
    static final int PUERTO_PUENTE = 8766;
    static final int PUERTO_CONTROL = 17080;
    static final int PUERTO_AGENTE = 18642;

    /** Un modelo descargable. */
    static class Modelo {
        final String id, nombre, url, sha256, nota;
        final long bytes;
        Modelo(String id, String nombre, String url, String sha256, long bytes, String nota) {
            this.id = id; this.nombre = nombre; this.url = url;
            this.sha256 = sha256; this.bytes = bytes; this.nota = nota;
        }
        String peso() { return String.format("%.2f GB", bytes / 1e9); }
    }

    /** El modelo que ya viene dentro del APK: no se descarga nada al abrirlo. */
    static final Modelo M_1_7 = new Modelo("qwen3-1.7b", "Qwen3 1.7B",
            "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
            1107409472L, "ya viene en la app");

    /** Opcion secundaria, solo si se quiere una que pese menos. */
    static final Modelo M_0_6 = new Modelo("qwen3-0.6b", "Qwen3 0.6B",
            "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
            "ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a",
            396705472L, "opcional, 397 MB; el mas liviano");

    static final Modelo[] MODELOS = {M_1_7, M_0_6};

    /** Ruta del modelo dentro de los assets del APK. */
    static final String ASSET_MODELO = "modelo/qwen3-1.7b.gguf";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView estado, respuesta, registro, chat;
    private ProgressBar progreso;
    private EditText caja;
    private LinearLayout raiz;
    private final StringBuilder bitacora = new StringBuilder();
    private Process qemu, modelo;
    private String token;
    private volatile boolean listo = false;
    /** El puente con la nube. Esta siempre arriba y decide en cada peticion. */
    /** Marco de la pantalla: encima de todo va la franja del actualizador. */
    private FrameLayout marco;
    private Actualizador actualizador;
    private PuenteNube puente;
    private volatile boolean puenteArriba = false;
    private volatile String claveCache;
    private volatile boolean claveLeida = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        token = tokenNuevo();
        construirInterfaz();
        arrancarPuente();
        arrancar();
        prepararActualizador();
    }

    private static String tokenNuevo() {
        byte[] r = new byte[24];
        new SecureRandom().nextBytes(r);
        StringBuilder sb = new StringBuilder();
        for (byte x : r) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private void construirInterfaz() {
        raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);

        estado = new TextView(this);
        estado.setPadding(24, 20, 24, 6);
        estado.setTextSize(15);
        estado.setTypeface(Typeface.DEFAULT_BOLD);
        estado.setText("1. Preparando…");

        respuesta = new TextView(this);
        respuesta.setPadding(24, 4, 24, 6);
        respuesta.setTextSize(14);

        progreso = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progreso.setMax(100);

        chat = new TextView(this);
        chat.setPadding(24, 4, 24, 8);
        chat.setTextSize(14);
        chat.setTextIsSelectable(true);

        caja = new EditText(this);
        caja.setHint("Escríbele a Hermes y pulsa Enviar");
        caja.setTextSize(15);

        Button enviar = new Button(this);
        enviar.setText("Enviar");
        enviar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { mandar(); }
        });

        Button bajar = new Button(this);
        bajar.setText("Descargar modelo");
        bajar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { elegirModelo(); }
        });

        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        fila.addView(caja, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        fila.addView(enviar);

        registro = new TextView(this);
        registro.setTextSize(11);
        registro.setPadding(24, 8, 24, 20);
        registro.setTextIsSelectable(true);

        ScrollView sc = new ScrollView(this);
        sc.addView(registro);

        Button informe = new Button(this);
        informe.setText("Compartir informe");
        informe.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { compartirInforme(); }
        });

        Button lic = new Button(this);
        lic.setText("Licencias");
        lic.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { verLicencias(); }
        });

        raiz.addView(estado);
        raiz.addView(respuesta);
        raiz.addView(progreso);
        raiz.addView(chat);
        raiz.addView(fila);
        LinearLayout fila2 = new LinearLayout(this);
        fila2.setOrientation(LinearLayout.HORIZONTAL);
        fila2.addView(bajar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        fila2.addView(lic, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        raiz.addView(fila2);
        Button nube = new Button(this);
        nube.setText("Nube: clave y proveedor");
        nube.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { abrirNube(); }
        });
        raiz.addView(nube);
        raiz.addView(informe);
        raiz.addView(sc, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        // La franja del actualizador se pone encima, en un marco: asi no hay que
        // tocar la pantalla que ya funciona.
        marco = new FrameLayout(this);
        marco.addView(raiz, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(marco);
    }

    // -------------------------------------------------------- actualizador

    /** La version que trae este APK, sin escribirla a mano: el versionCode y el
     *  nombre del release, el mayor de los dos. Si uno de los dos se queda
     *  atras, el aviso de version nueva no se queda dando vueltas. */
    private String versionInstalada() {
        String codigo = "";
        String nombre = "";
        try {
            android.content.pm.PackageInfo pi =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            codigo = String.valueOf(pi.versionCode);
            nombre = pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable e) {
            log("no pude leer la version instalada: " + e);
        }
        return Actualizador.masAlta(codigo, nombre);
    }

    /** Enciende el actualizador: baja el manifiesto de la pagina, compara y, si
     *  hay version nueva, deja la franja arriba para bajarla e instalarla sin
     *  salir de la app. */
    private void prepararActualizador() {
        try {
            if (marco == null) return;
            actualizador = new Actualizador(this, marco,
                    "https://sam675805-netizen.github.io/mundo-cubos/manifiesto-hermes.json",
                    "Hermes", versionInstalada());
            log("actualizador encendido: version instalada " + versionInstalada());
            actualizador.revisar();
        } catch (Throwable e) {
            log("no pude encender el actualizador: " + e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (actualizador != null) actualizador.onResume();
    }

    @Override
    protected void onActivityResult(int codigo, int resultado, android.content.Intent datos) {
        if (actualizador != null) actualizador.onActivityResult(codigo, resultado, datos);
        super.onActivityResult(codigo, resultado, datos);
    }

    // --------------------------------------------------------------- nube

    /** Arranca el puente en su hilo. Va primero: el invitado le va a hablar a
     *  el, asi que tiene que estar escuchando antes de que arranque QEMU. */
    private void arrancarPuente() {
        puente = new PuenteNube(PUERTO_PUENTE, new PuenteNube.Ajustes() {
            public boolean nube() { return Nube.enNube(MainActivity.this); }
            public String base() { return Nube.base(MainActivity.this); }
            public String modelo() { return Nube.modelo(MainActivity.this); }
            public String clave() {
                if (!claveLeida) {
                    claveCache = Nube.clave(MainActivity.this);
                    claveLeida = true;
                }
                return claveCache;
            }
            public String baseLocal() { return "http://127.0.0.1:" + PUERTO_MODELO + "/v1"; }
            public void aviso(String texto) {
                log("nube: " + texto);
                avisarEnChat(texto);
            }
        });
        Thread t = new Thread(puente, "puente");
        t.setDaemon(true);
        t.start();
        // Se le da un momento a abrir el puerto. Si no lo abre, el invitado va
        // directo al modelo local: la app no se queda sin nada.
        for (int i = 0; i < 50 && !puente.arriba(); i++) {
            try { Thread.sleep(20); } catch (InterruptedException ignored) { }
        }
        puenteArriba = puente.arriba();
        log("puente del modelo: " + (puenteArriba
                ? "escuchando en 127.0.0.1:" + PUERTO_PUENTE + " (el invitado lo ve en 10.0.2.2:"
                  + PUERTO_PUENTE + ")"
                : "NO abrio el puerto; el invitado hablara directo con el modelo en " + PUERTO_MODELO));
        if (Nube.enNube(this) && !Nube.hayClave(this)) {
            log("AVISO: esta elegida la nube pero no hay clave guardada: contesta el modelo local");
        }
    }

    /** Una linea visible en el chat: si la nube falla, se ve ahi mismo. */
    private void avisarEnChat(final String texto) {
        ui.post(new Runnable() { public void run() {
            chat.setText(chat.getText() + "[" + texto + "]\n");
        }});
    }

    /** En una frase: con que esta contestando ahora mismo. */
    private String resumenModo() {
        if (!Nube.enNube(this)) {
            return "Ahora contesta el Qwen de dentro del telefono (sin internet y sin clave).";
        }
        String p = Nube.porId(Nube.proveedor(this)).nombre;
        String m = Nube.modelo(this);
        String clave;
        if (!Nube.hayClave(this)) {
            clave = "SIN clave guardada";
        } else if (Nube.clave(this) == null) {
            clave = "con una clave guardada que este telefono ya no puede leer";
        } else {
            clave = "con tu clave guardada";
        }
        return "Ahora contesta la nube: " + p + (m.length() > 0 ? " · " + m : "") + ", " + clave
             + ". Si la nube falla, contesta el modelo local.";
    }

    /** Ajustes: con que contesta, que proveedor, que modelo y la clave. */
    private void abrirNube() {
        final LinearLayout caja = new LinearLayout(this);
        caja.setOrientation(LinearLayout.VERTICAL);
        caja.setPadding(28, 20, 28, 8);

        final TextView ahora = new TextView(this);
        ahora.setTextSize(14);
        ahora.setText(resumenModo());
        caja.addView(ahora);

        final RadioGroup grupo = new RadioGroup(this);
        final RadioButton rLocal = new RadioButton(this);
        rLocal.setId(1001);
        rLocal.setText("Qwen dentro del telefono (no necesita clave)");
        final RadioButton rNube = new RadioButton(this);
        rNube.setId(1002);
        rNube.setText("La nube con mi clave (OpenRouter, Groq u otro)");
        grupo.addView(rLocal);
        grupo.addView(rNube);
        grupo.check(Nube.enNube(this) ? rNube.getId() : rLocal.getId());
        caja.addView(grupo);

        TextView tProv = new TextView(this);
        tProv.setTextSize(13);
        tProv.setText("Proveedor");
        caja.addView(tProv);

        final Spinner prov = new Spinner(this);
        String[] nombres = new String[Nube.PROVEEDORES.length];
        for (int i = 0; i < nombres.length; i++) nombres[i] = Nube.PROVEEDORES[i].nombre;
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, nombres);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        prov.setAdapter(ad);
        for (int i = 0; i < Nube.PROVEEDORES.length; i++) {
            if (Nube.PROVEEDORES[i].id.equals(Nube.proveedor(this))) prov.setSelection(i);
        }
        caja.addView(prov);

        TextView tBase = new TextView(this);
        tBase.setTextSize(13);
        tBase.setText("Direccion del proveedor (OpenRouter y Groq ya vienen puestas)");
        caja.addView(tBase);

        final EditText etBase = new EditText(this);
        etBase.setTextSize(13);
        etBase.setText(Nube.base(this));
        caja.addView(etBase);

        TextView tMod = new TextView(this);
        tMod.setTextSize(13);
        tMod.setText("Modelo (el id que usa el proveedor)");
        caja.addView(tMod);

        final EditText etModelo = new EditText(this);
        etModelo.setTextSize(13);
        etModelo.setText(Nube.modelo(this));
        caja.addView(etModelo);

        final TextView tClave = new TextView(this);
        tClave.setTextSize(13);
        caja.addView(tClave);

        final EditText etClave = new EditText(this);
        etClave.setTextSize(13);
        etClave.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        caja.addView(etClave);

        final Button cambiar = new Button(this);
        cambiar.setText("Cambiar clave");
        final Button borrar = new Button(this);
        borrar.setText("Borrar clave");
        LinearLayout filaClave = new LinearLayout(this);
        filaClave.setOrientation(LinearLayout.HORIZONTAL);
        filaClave.addView(cambiar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        filaClave.addView(borrar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        caja.addView(filaClave);

        final Runnable pintarClave = new Runnable() { public void run() {
            // No basta con que haya algo guardado: hay que poder leerlo. Si la
            // llave del sistema se perdio (app restaurada en otro telefono), la
            // clave esta ahi pero no se puede descifrar, y decir "guardada y
            // cifrada" con el campo bloqueado es mentirle a quien la ve.
            boolean guardada = Nube.hayClave(MainActivity.this);
            boolean legible = guardada && Nube.clave(MainActivity.this) != null;
            if (legible) {
                String f = Nube.fechaClave(MainActivity.this);
                tClave.setText("Clave guardada y cifrada en el telefono"
                        + (f.length() > 0 ? " (" + f + ")" : "")
                        + ". No se puede ver ni copiar desde aqui: para poner otra, "
                        + "Cambiar clave.");
                etClave.setText("");
                etClave.setHint("clave guardada");
                etClave.setEnabled(false);
                cambiar.setEnabled(true);
                borrar.setEnabled(true);
            } else if (guardada) {
                tClave.setText("Hay una clave guardada pero este telefono ya no puede leerla "
                        + "(se restauro la app o se borro la llave del sistema). "
                        + "Escribe otra: Cambiar clave.");
                etClave.setText("");
                etClave.setHint("pega aqui tu clave");
                etClave.setEnabled(true);
                cambiar.setEnabled(true);
                borrar.setEnabled(true);
            } else {
                tClave.setText("Tu clave del proveedor. Se guarda cifrada en el telefono y "
                        + "solo se manda al proveedor que elijas.");
                etClave.setHint("pega aqui tu clave");
                etClave.setEnabled(true);
                cambiar.setEnabled(false);
                borrar.setEnabled(false);
            }
        }};
        pintarClave.run();

        cambiar.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            etClave.setEnabled(true);
            etClave.setText("");
            etClave.setHint("pega aqui la clave nueva");
            etClave.requestFocus();
        }});
        borrar.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Nube.borrarClave(MainActivity.this);
            claveLeida = false;
            claveCache = null;
            log("clave de la nube borrada del telefono");
            pintarClave.run();
        }});

        final TextView resultado = new TextView(this);
        resultado.setTextSize(13);
        resultado.setPadding(0, 12, 0, 0);
        caja.addView(resultado);

        final Button probar = new Button(this);
        probar.setText("Probar con el proveedor");
        caja.addView(probar);

        // Al cambiar de proveedor se ponen su direccion y su modelo. El primer
        // aviso no cuenta: es el de abrir la pantalla, y si contara borraria el
        // modelo que ya estaba guardado.
        final int[] ultimo = {prov.getSelectedItemPosition()};
        prov.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> a, View v, int i, long id) {
                if (i == ultimo[0]) return;
                ultimo[0] = i;
                Nube.Proveedor p = Nube.PROVEEDORES[i];
                etBase.setText(p.base);
                etModelo.setText(p.modelo);
            }
            public void onNothingSelected(android.widget.AdapterView<?> a) { }
        });

        ScrollView sc = new ScrollView(this);
        sc.addView(caja);

        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setTitle("Nube: clave y proveedor")
            .setView(sc)
            .setPositiveButton("Guardar", null)
            .setNegativeButton("Cerrar", null)
            .create();
        dlg.show();
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(
            new View.OnClickListener() { public void onClick(View v) {
                Nube.Proveedor p = Nube.PROVEEDORES[prov.getSelectedItemPosition()];
                String base = etBase.getText().toString().trim();
                String mod = etModelo.getText().toString().trim();
                String nueva = etClave.getText().toString().trim();
                if (rNube.isChecked()) {
                    if (base.length() == 0) { resultado.setText("Falta la direccion del proveedor."); return; }
                    if (!base.startsWith("https://") && !base.startsWith("http://")) {
                        resultado.setText("La direccion tiene que empezar por https://"); return;
                    }
                    if (!Nube.hayClave(MainActivity.this) && nueva.length() == 0) {
                        resultado.setText("Elegiste la nube pero falta la clave: pegala arriba "
                                + "y vuelve a pulsar Guardar."); return;
                    }
                }
                if (nueva.length() > 0) {
                    String err = Nube.guardarClave(MainActivity.this, nueva);
                    if (err != null) { resultado.setText("No se guardo la clave: " + err); return; }
                    claveLeida = false;
                    claveCache = null;
                    etClave.setText("");
                    log("clave de la nube guardada cifrada (" + nueva.length() + " caracteres)");
                }
                if (rNube.isChecked() && base.startsWith("http://")) {
                    log("AVISO: la direccion del proveedor no es https; la clave viaja sin "
                            + "cifrar por la red. Solo tiene sentido en una red local.");
                }
                Nube.guardarAjustes(MainActivity.this, p.id, base, mod);
                Nube.modo(MainActivity.this, rNube.isChecked());
                log("ajustes de la nube: modo=" + (rNube.isChecked() ? "nube" : "local")
                        + " proveedor=" + p.id + " modelo=" + mod + " clave="
                        + (Nube.hayClave(MainActivity.this) ? "guardada" : "ninguna"));
                ahora.setText(resumenModo());
                pintarClave.run();
                di(resumenModo());
                resultado.setText("Guardado. " + resumenModo());
            }}
        );

        probar.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            final String base = etBase.getText().toString().trim();
            final String mod = etModelo.getText().toString().trim();
            String escrita = etClave.getText().toString().trim();
            final String clave = escrita.length() > 0 ? escrita : Nube.clave(MainActivity.this);
            if (clave == null || clave.trim().length() == 0) {
                resultado.setText(Nube.hayClave(MainActivity.this)
                        ? "No se puede probar: la clave guardada no se puede leer en este "
                          + "telefono (se restauro la app o se borro la llave del sistema). "
                          + "Escribe la clave en el campo de arriba y vuelve a probar."
                        : "No se puede probar: falta la clave. Pegala en el campo de la clave "
                          + "y vuelve a probar.");
                return;
            }
            resultado.setText("Probando con el proveedor. Esto hace una llamada de verdad.");
            new Thread(new Runnable() { public void run() {
                final Nube.Prueba p = Nube.probar(base, mod, clave);
                ui.post(new Runnable() { public void run() {
                    resultado.setText(p.detalle);
                    if (p.modelos.isEmpty() || p.ok) return;
                    // Con la clave buena y sin modelo elegido, se elige de la
                    // lista que devolvio el propio proveedor.
                    final String[] opciones = p.modelos.toArray(new String[p.modelos.size()]);
                    new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("Modelos que ofrece el proveedor")
                        .setItems(opciones, new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int cual) {
                                etModelo.setText(opciones[cual]);
                                resultado.setText("Modelo elegido: " + opciones[cual]
                                        + ". Pulsa Guardar y luego Probar otra vez.");
                            }
                        })
                        .setNegativeButton("Cancelar", null)
                        .show();
                }});
            }}, "probar-nube").start();
        }});

        log("abiertos los ajustes de la nube: " + resumenModo());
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
                if (bitacora.length() > 12000) bitacora.delete(0, bitacora.length() - 12000);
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

    // ------------------------------------------------------------------ ciclo

    /** Lo que hace falta para el invitado (1,5 GB) + los pesos del 1.7B (1,06 GB)
     *  + el caché de 4.096 tokens (240 MB) + motor y app (~300 MB) + 200 MB de aire. */
    /** Lo minimo para el peldaño mas bajo que sirve (16.384 tokens): el Linux
     *  (1.536 MB) + el modelo de 1,7B (1.056 MB) + su cache de 16.384 tokens en
     *  q8_0 (~960 MB) + lo que se llevan QEMU, el servidor del modelo y el aire. */
    static final long NECESARIO_MB = 1536 + 1056 + 960 + 240 + 300 + 200;
    /** Con la nube no hace falta sitio para los pesos ni para su cache: el
     *  modelo vive en el proveedor. Solo el Linux y el aire. */
    static final long NECESARIO_MB_NUBE = 1536 + 300 + 200;

    private long memoriaLibreMb() {
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem / (1024L * 1024L);
        } catch (Exception e) {
            log("no pude leer la memoria libre: " + e);
            return -1;
        }
    }

    /** Si no hay memoria, se dice antes de intentarlo: cuánta hay, cuánta hace
     *  falta y qué hacer. Nada de un error genérico después de fallar. */
    private boolean avisarSiFaltaMemoria() {
        final long libre = memoriaLibreMb();
        if (libre < 0) return true;             // no se pudo leer: se intenta igual
        final boolean nube = Nube.enNube(this);
        final long necesario = nube ? NECESARIO_MB_NUBE : NECESARIO_MB;
        log("memoria libre al abrir: " + libre + " MB (necesarios ~" + necesario + " MB"
                + (nube ? ", modo nube" : "") + ")");
        if (libre >= necesario) return true;
        paso("Falta memoria: hay " + libre + " MB libres y hacen falta unos " + necesario + " MB.");
        ui.post(new Runnable() { public void run() {
            new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle("Falta memoria")
                .setMessage("Este teléfono no tiene memoria suficiente para el asistente.\n\n"
                        + "Ahora hay " + libre + " MB libres y hacen falta unos " + necesario
                        + (nube ? " MB para el Linux (con la nube no se carga el modelo aqui).\n\n"
                                : " MB para el Linux, el modelo y su ventana de contexto.\n\n")
                        + "Cierra otras aplicaciones y vuelve a abrir.")
                .setPositiveButton("Reintentar", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { arrancar(); }
                })
                .setNegativeButton("Ahora no", null)
                .show();
        }});
        return false;
    }

    private void arrancar() {
        new Thread(new Runnable() { public void run() { ciclo(); } }, "arranque").start();
    }

    private void ciclo() {
        try {
            if (!avisarSiFaltaMemoria()) return;
            File vm = new File(getFilesDir(), "vm");
            if (!vm.isDirectory() && !vm.mkdirs()) throw new IOException("sin carpeta vm");

            paso("Copiando el sistema. Solo la primera vez.");
            File disco = new File(vm, "base.qcow2");
            copiarAsset("base.qcow2", disco, new ProgressBarCallback() {
                public void avance(long bytes) {
                    pct((int) (bytes * 100 / 176750592L));
                }
            });
            copiarAsset("vmlinuz-virt", new File(vm, "vmlinuz-virt"), null);
            copiarAsset("initramfs-virt", new File(vm, "initramfs-virt"), null);

            limpiarParciales();

            File incl = new File(carpetaModelos(), "qwen3-1.7b.gguf");
            if (!incl.isFile() || incl.length() != M_1_7.bytes) {
                long falta = M_1_7.bytes + 200L * 1024L * 1024L - carpetaModelos().getUsableSpace();
                if (falta > 0) {
                    paso("No hay espacio para el modelo: faltan "
                            + (falta / (1024L * 1024L)) + " MB libres. Libera espacio y vuelve a abrir.");
                    return;
                }
                paso("Copiando el modelo que viene con la app. Solo la primera vez.");
                try {
                    copiarAsset(ASSET_MODELO, incl, new ProgressBarCallback() {
                        public void avance(long bytes) {
                            pct((int) (bytes * 100 / 1107409472L));
                        }
                    });
                } catch (IOException e) {
                    new File(incl.getPath() + ".parcial").delete();
                    paso("No se pudo copiar el modelo (" + e.getMessage()
                            + "). Se borro lo copiado; vuelve a abrir la app.");
                    return;
                }
                if (incl.length() != M_1_7.bytes) {
                    new File(incl.getPath() + ".parcial").delete();
                    paso("El modelo copiado no quedo completo. Se borro; vuelve a abrir la app.");
                    return;
                }
            }

            paso("Preparando el Linux…");
            prepararLibs();

            paso("Arrancando Linux…");
            qemu = lanzarQemu(vm);

            paso("Esperando a que Linux termine de arrancar…");
            if (!esperarPuerto(PUERTO_CONTROL, 600000)) {
                paso("Linux no terminó de arrancar. Pulsa Compartir informe y mándalo.");
                volcar(new File(vm, "qemu.log"));
                return;
            }
            log("API de control arriba en 127.0.0.1:" + PUERTO_CONTROL);

            leerPisoContexto();

            // La ventana se decide ANTES de tocar el agente. Si no cabe el peldaño
            // minimo, no se arranca nada a medias: se dice y se para.
            int ctxElegidoAhora = ctxElegido();
            if (ctxElegidoAhora <= 0) {
                if (!Nube.enNube(this)) {
                    paso("Este teléfono no tiene memoria suficiente para el asistente. "
                            + "Cierra otras aplicaciones y vuelve a abrir.");
                    log("sin ventana posible (minimo " + CTX_MINIMO + " tokens): no se arranca el agente");
                    return;
                }
                // Con la nube el modelo vive fuera del telefono: no hace falta
                // sitio para el local para poder contestar.
                log("sin memoria para el modelo local, pero esta elegida la nube: se arranca igual");
            }

            paso("Conectando Hermes con el modelo…");
            String config = configModelo();
            log("config: " + control("POST", "/agent/config", config));

            paso("Arrancando Hermes…");
            log("respuesta de /agent/start: " + control("POST", "/agent/start", "{}"));

            paso("Esperando a Hermes. Esto tarda unos minutos.");
            if (!esperarPuerto(PUERTO_AGENTE, 900000)) {
                paso("Hermes no terminó de arrancar. Pulsa Compartir informe y mándalo.");
                log("estado: " + control("GET", "/agent/status", null));
                log("log del agente: " + control("GET", "/agent/log?lines=40", null));
                return;
            }
            listo = true;
            paso("Listo. Hermes está corriendo.");
            di(resumenModo());

            if (ctxElegido() <= 0) {
                log("no se lanza el modelo local: no cabe en la memoria de este telefono");
                if (!Nube.enNube(this)) {
                    di("Hermes está arriba, pero el modelo local no cabe en la memoria. "
                            + "Cierra otras aplicaciones, o pon tu clave en «Nube».");
                }
            } else if (archivoModelo() == null) {
                log("no hay modelo descargado: el agente arrancó pero no podrá contestar");
                di("Hermes está arriba, pero falta el modelo: pulsa «Descargar modelo».");
            } else {
                lanzarModelo(archivoModelo());
            }
        } catch (Exception e) {
            paso("Algo falló: " + e.getMessage() + ". Pulsa Compartir informe y mándalo.");
            log("excepción: " + e);
        }
    }

    // --------------------------------------------------------------- piezas

    private void copiarAsset(String nombre, File destino, ProgressBarCallback cb) throws IOException {
        if (destino.isFile() && destino.length() > 0) { log("ya está " + nombre); return; }
        InputStream in = getAssets().open(nombre);
        File tmp = new File(destino.getPath() + ".parcial");
        OutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[1 << 20];
        long hecho = 0; int n;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                hecho += n;
                if (cb != null) cb.avance(hecho);
            }
        } catch (IOException e) {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
            tmp.delete();
            throw e;
        } finally {
            try { out.close(); } catch (IOException ignored) {}
            try { in.close(); } catch (IOException ignored) {}
        }
        if (!tmp.renameTo(destino)) {
            tmp.delete();
            throw new IOException("no pude dejar " + nombre);
        }
        log("copiado " + nombre + ": " + destino.length() + " bytes");
    }

    interface ProgressBarCallback { void avance(long bytes); }

    /** Carpeta de la app donde viven las librerías que Android no extrae solo
     *  (todo lo que no termina en .so: libz.so.1, libglib-2.0.so.0, ...). */
    private File carpetaLibs() {
        File d = new File(getFilesDir(), "libs");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** Copia a la app las librerías que vienen en assets/libs y verifica, contra
     *  las listas que dejó el empaquetado, que no falte ninguna. Sin esto QEMU
     *  muere con CANNOT LINK ... library "libz.so.1" not found. */
    private void prepararLibs() throws IOException {
        File dest = carpetaLibs();
        String[] nombres = getAssets().list("libs");
        if (nombres == null || nombres.length == 0) {
            throw new IOException("el APK no trae librerias en assets/libs");
        }
        int copiados = 0;
        for (String n : nombres) {
            File f = new File(dest, n);
            if (f.isFile() && f.length() > 0) continue;
            copiarAsset("libs/" + n, f, null);
            copiados++;
        }
        log("librerias en " + dest.getPath() + ": " + nombres.length + " archivos (" + copiados + " copiados ahora)");
        String[] listas = {"necesarias-qemu.txt", "necesarias-llama.txt"};
        for (String lista : listas) {
            File l = new File(dest, lista);
            if (!l.isFile()) { log("no hay lista " + lista + "; sigo sin comprobar esa parte"); continue; }
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(l));
            try {
                String linea;
                int revisadas = 0;
                while ((linea = r.readLine()) != null) {
                    linea = linea.trim();
                    if (linea.length() == 0) continue;
                    revisadas++;
                    if (!new File(dest, linea).isFile()) {
                        throw new IOException("falta la libreria " + linea + " (la pide " + lista + ")");
                    }
                }
                log("comprobadas " + revisadas + " librerias de " + lista + ": todas presentes");
            } finally {
                try { r.close(); } catch (IOException ignored) {}
            }
        }
    }

    /** Borra restos de copias que se cortaron (el telefono sin espacio, la app
     *  cerrada a media copia). Sin esto un archivo a medias se queda ocupando
     *  espacio para siempre y la app no vuelve a intentarlo. */
    private void limpiarParciales() {
        File[] f = carpetaModelos().listFiles();
        if (f == null) return;
        for (File x : f) {
            if (x.getName().endsWith(".parcial")) {
                long t = x.length();
                if (x.delete()) log("borrado resto de copia: " + x.getName() + " (" + t + " bytes)");
            }
        }
    }

    /** Cómo hay que montar la raíz del disco. Lo decide traer-entorno.sh al
     *  construirlo: con tabla de particiones se monta /dev/vda1, sin ella /dev/vda. */
    private String[] arranque() {
        String dev = "/dev/vda";
        String fs = "ext4";
        InputStream in = null;
        try {
            in = getAssets().open("arranque.conf");
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"));
            String l;
            while ((l = r.readLine()) != null) {
                l = l.trim();
                if (l.startsWith("ROOT_DEV=")) dev = l.substring(9).trim();
                if (l.startsWith("ROOT_FSTYPE=")) fs = l.substring(12).trim();
            }
        } catch (Exception e) {
            log("sin arranque.conf, uso " + dev + " y " + fs);
        } finally {
            try { if (in != null) in.close(); } catch (IOException ignored) {}
        }
        if (dev.length() == 0) dev = "/dev/vda";
        if (fs.length() == 0) fs = "ext4";
        return new String[] { dev, fs };
    }

    private Process lanzarQemu(File vm) throws IOException {
        File bin = new File(getApplicationInfo().nativeLibraryDir, "libqemu.so");
        List<String> cmd = new ArrayList<String>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-M"); cmd.add("virt");
        cmd.add("-cpu"); cmd.add("max");
        cmd.add("-m"); cmd.add("1536");
        cmd.add("-smp"); cmd.add("4");
        cmd.add("-kernel"); cmd.add(new File(vm, "vmlinuz-virt").getAbsolutePath());
        cmd.add("-initrd"); cmd.add(new File(vm, "initramfs-virt").getAbsolutePath());
        String[] ar = arranque();
        log("arranque: root=" + ar[0] + " rootfstype=" + ar[1]);
        cmd.add("-append"); cmd.add("console=ttyAMA0 root=" + ar[0] + " rootfstype=" + ar[1]
                + " rootflags=rw modules=virtio_blk,ext4 api_token=" + token + " quiet");
        cmd.add("-drive"); cmd.add("if=none,file=" + new File(vm, "base.qcow2").getAbsolutePath()
                + ",id=base,format=qcow2");
        cmd.add("-device"); cmd.add("virtio-blk-device,drive=base");
        cmd.add("-netdev"); cmd.add("user,id=net0,hostfwd=tcp:127.0.0.1:" + PUERTO_CONTROL + "-:7080,"
                + "hostfwd=tcp:127.0.0.1:" + PUERTO_AGENTE + "-:8642");
        cmd.add("-device"); cmd.add("virtio-net-device,netdev=net0");
        cmd.add("-nographic");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(vm);
        pb.environment().put("LD_LIBRARY_PATH",
                carpetaLibs().getAbsolutePath() + ":" + getApplicationInfo().nativeLibraryDir);
        pb.environment().put("TMPDIR", getFilesDir().getAbsolutePath());
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(vm, "qemu.log"));
        log("lanzando QEMU con el disco tal cual (sin descomprimir)");
        return pb.start();
    }

    /** Llamada a la API de control del invitado. */
    private String control(String metodo, String ruta, String cuerpo) {
        return http("http://127.0.0.1:" + PUERTO_CONTROL + ruta, metodo, cuerpo, token, 120000);
    }

    private String http(String url, String metodo, String cuerpo, String bearer, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(metodo);
            c.setConnectTimeout(15000);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("Authorization", "Bearer " + bearer);
            if (cuerpo != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                OutputStreamWriter w = new OutputStreamWriter(c.getOutputStream(), "UTF-8");
                w.write(cuerpo); w.flush(); w.close();
            }
            int codigo = c.getResponseCode();
            InputStream in = codigo >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "HTTP " + codigo;
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            r.close();
            return "HTTP " + codigo + " " + sb.toString().trim();
        } catch (Exception e) {
            return "error: " + e;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private boolean esperarPuerto(int puerto, long maxMs) throws InterruptedException {
        long hasta = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < hasta) {
            if (escucha(puerto)) return true;
            if (qemu != null) {
                try { qemu.exitValue(); log("QEMU terminó con código " + qemu.exitValue()); return false; }
                catch (IllegalThreadStateException vivo) { }
            }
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

    private void volcar(File f) {
        if (!f.isFile()) return;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String l; int n = 0;
            while ((l = r.readLine()) != null && n++ < 80) log("  " + l);
            r.close();
        } catch (IOException e) { log("(no pude leer " + f.getName() + ")"); }
    }

    // ---------------------------------------------------------------- chat

    private void mandar() {
        final String texto = caja.getText().toString().trim();
        if (texto.length() == 0) return;
        if (!listo) { di("Todavía no: espera a que Hermes termine de arrancar."); return; }
        caja.setText("");
        chat.setText(chat.getText() + "\nYo: " + texto + "\n");
        new Thread(new Runnable() {
            public void run() {
                long t0 = System.currentTimeMillis();
                String cuerpo = "{\"model\":\"local\",\"messages\":[{\"role\":\"user\",\"content\":\""
                        + texto.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"}]}";
                String r = http("http://127.0.0.1:" + PUERTO_AGENTE + "/v1/chat/completions",
                        "POST", cuerpo, token, 900000);
                long seg = (System.currentTimeMillis() - t0) / 1000;
                String cont = r;
                try {
                    org.json.JSONObject o = new org.json.JSONObject(r.substring(r.indexOf('{')));
                    cont = o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                } catch (Exception ignored) { }
                final String salida = cont.trim();
                ui.post(new Runnable() { public void run() {
                    chat.setText(chat.getText() + "Hermes (" + seg + " s): " + salida + "\n");
                }});
                log("respuesta de Hermes en " + seg + " s");
            }
        }, "chat").start();
    }

    // -------------------------------------------------------------- modelos

    private File carpetaModelos() {
        File d = new File(getFilesDir(), "modelos");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    private File archivoModelo() {
        File[] f = carpetaModelos().listFiles();
        if (f != null) for (File x : f) if (x.getName().endsWith(".gguf") && x.length() > 100L * 1024 * 1024) return x;
        return null;
    }

    private void elegirModelo() {
        String[] nombres = new String[MODELOS.length];
        for (int i = 0; i < MODELOS.length; i++) {
            File ya = new File(carpetaModelos(), MODELOS[i].id + ".gguf");
            String estado = (ya.isFile() && ya.length() == MODELOS[i].bytes) ? "descargado" : "por descargar";
            nombres[i] = MODELOS[i].nombre + " · " + MODELOS[i].peso() + " — " + estado;
        }
        new android.app.AlertDialog.Builder(this)
            .setTitle("Modelo a descargar")
            .setItems(nombres, new android.content.DialogInterface.OnClickListener() {
                public void onClick(android.content.DialogInterface d, int cual) { bajar(MODELOS[cual]); }
            })
            .setMessage("El 1.7B ya viene dentro de la app: se copia la primera vez y no se "
                      + "descarga nada. El 0.6B es opcional (397 MB) por si se quiere algo mas "
                      + "liviano. Cualquier descarga se comprueba con su huella antes de usarse.")
            .setNegativeButton("Cancelar", null)
            .show();
    }

    private void bajar(final Modelo m) {
        File ya = new File(carpetaModelos(), m.id + ".gguf");
        if (ya.isFile() && ya.length() == m.bytes) {
            paso("Ese modelo ya esta en la app.");
            lanzarModelo(ya);
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                File destino = new File(carpetaModelos(), m.id + ".gguf");
                File tmp = new File(destino.getPath() + ".parcial");
                paso("Descargando " + m.nombre + " (" + m.peso() + ")…");
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(m.url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(30000);
                    c.setReadTimeout(60000);
                    long total = c.getContentLengthLong();
                    InputStream in = c.getInputStream();
                    OutputStream out = new FileOutputStream(tmp);
                    byte[] buf = new byte[1 << 20];
                    long hecho = 0; int n, ultimo = -1;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        hecho += n;
                        int p = total > 0 ? (int) (hecho * 100 / total) : 0;
                        if (p != ultimo && p % 2 == 0) { ultimo = p; pct(p); }
                    }
                    out.close(); in.close(); c.disconnect();
                } catch (Exception e) {
                    tmp.delete();
                    paso("No se pudo descargar: " + e);
                    return;
                }
                if (tmp.length() != m.bytes) {
                    tmp.delete();
                    paso("La descarga no quedó completa. Se borró; vuelve a intentar.");
                    return;
                }
                paso("Comprobando la huella del modelo…");
                if (!hashCuadra(tmp, m.sha256)) {
                    tmp.delete();
                    paso("El archivo no cuadra con su huella. Se borró y no se usará.");
                    return;
                }
                if (!tmp.renameTo(destino)) {
                    tmp.delete();
                    paso("No pude dejar el modelo en su carpeta.");
                    return;
                }
                paso("Modelo listo: " + m.nombre);
                pct(100);
                lanzarModelo(destino);
            }
        }, "descarga").start();
    }

    private boolean hashCuadra(File f, String esperado) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            in.close();
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) sb.append(String.format("%02x", x));
            return sb.toString().equals(esperado);
        } catch (Exception e) {
            log("no pude calcular la huella: " + e);
            return false;
        }
    }

    /** Cuánta ventana se puede pagar en este teléfono.
     *
     *  Qwen3 0.6B tiene 28 capas, 8 cabezas KV y 128 de dimensión: el KV cache
     *  cuesta 2 x 28 x 8 x 128 = 57.344 valores por token, o sea 112 KiB por
     *  token en f16 y 56 KiB con q8_0. A 65.536 tokens eso serían 7 GiB en f16
     *  (3,5 GiB con q8_0), imposible aquí. Se elige la ventana más grande que
     *  quepa dejando aire para el invitado, que ya se lleva 1,5 GB.
     */
    /** La ventana de contexto, decidida UNA vez y usada en los dos lados: en el
     *  servidor del modelo (--ctx-size) y en lo que se le declara al agente
     *  (model.context_length). Si fueran dos numeros distintos, el agente cree
     *  tener mas de lo que hay y el primer mensaje revienta. */
    private int ctxElegido() {
        if (ctxCache > 0) return ctxCache;
        long peso = M_1_7.bytes;
        File m = archivoModelo();
        if (m != null) peso = m.length();
        ctxCache = ventanaSegunRam(peso);
        log("ventana de contexto elegida: " + ctxCache + " tokens (servidor y agente, el mismo numero)");
        return ctxCache;
    }

    private int ctxCache = 0;
    private boolean kvQ4 = false;

    /** La escalera de ventanas, de la mas alta al peldaño minimo que sirve.
     *
     *  El minimo es 16.384 y no menos. Hermes manda cerca de 9.900 tokens en CADA
     *  peticion, incluso para "cuanto es 2+2": unos 3.300 de la conversacion y unos
     *  6.600 de su prompt de sistema y de las definiciones de sus herramientas. Con
     *  8.192 no cabe ni la pregunta mas simple y el servidor del modelo contesta
     *  "request exceeds the available context size". Antes habia peldaños de 8.192
     *  y 4.096: se quitaron porque no sirven para nada con Hermes dentro.
     *  Medido en la corrida 17. */
    static final int CTX_MINIMO = 16384;
    static final int[] ESCALERA = {65536, 32768, CTX_MINIMO};

    private int ventanaSegunRam(long pesoBytes) {
        long libreMb = 0;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            libreMb = mi.availMem / (1024L * 1024L);
        } catch (Exception e) {
            log("no pude leer la memoria libre: " + e);
        }
        // Coste del cache: ~60 KiB por token con q8_0 y ~30 KiB con q4_0. A partir
        // de 32.768 tokens se usa q4_0 para que quepa; por debajo, q8_0.
        // Se elige la ventana MAS GRANDE que quepa dejando 900 MB de aire. Si no
        // cabe el peldaño minimo, devuelve 0: el agente NO se arranca.
        long pesoMb = pesoBytes / (1024L * 1024L);
        long paraKv = libreMb - pesoMb - 900;
        int ctx = 0;
        for (int i = 0; i < ESCALERA.length; i++) {
            long kvMb = ESCALERA[i] * (ESCALERA[i] >= 32768 ? 30L : 60L) / 1024L;
            if (paraKv >= kvMb) { ctx = ESCALERA[i]; break; }
        }
        kvQ4 = ctx >= 32768;
        log("memoria libre: " + libreMb + " MB, modelo: " + pesoMb + " MB, para cache: " + paraKv
                + " MB -> ventana " + (ctx > 0 ? String.valueOf(ctx) : "NINGUNA (minimo "
                + CTX_MINIMO + ")") + " (KV " + (kvQ4 ? "q4_0" : "q8_0") + ")");
        return ctx;
    }

    private void lanzarModelo(File mod) {
        try {
            File bin = new File(getApplicationInfo().nativeLibraryDir, "libllama-server.so");
            int ctx = ctxElegido();
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                    "--model", mod.getAbsolutePath(),
                    "--host", "127.0.0.1", "--port", String.valueOf(PUERTO_MODELO),
                    "--ctx-size", String.valueOf(ctx),
                    "--cache-type-k", kvQ4 ? "q4_0" : "q8_0",
                    "--cache-type-v", kvQ4 ? "q4_0" : "q8_0",
                    "--context-shift",
                    "--parallel", "1",
                    "--threads", "4", "--jinja");
            log("ventana real del modelo: " + ctx + " tokens (KV q8_0, con corrimiento de contexto)");
            pb.environment().put("LD_LIBRARY_PATH",
                    carpetaLibs().getAbsolutePath() + ":" + getApplicationInfo().nativeLibraryDir);
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File(getFilesDir(), "modelo.log"));
            modelo = pb.start();
            log("modelo nativo lanzado: " + mod.getName());
            // No decir "listo" hasta que el servidor del modelo responda: si el
            // primer mensaje llega antes, Hermes se queja de conexión rechazada.
            final long hasta = System.currentTimeMillis() + 180000;
            while (System.currentTimeMillis() < hasta && !escucha(PUERTO_MODELO)) {
                Thread.sleep(1000);
            }
            if (escucha(PUERTO_MODELO)) {
                log("modelo escuchando en 127.0.0.1:" + PUERTO_MODELO);
                di("Modelo listo. El invitado lo ve en 10.0.2.2:" + PUERTO_MODELO + ". Ya puedes escribirle.");
            } else {
                log("el modelo no abrió el puerto " + PUERTO_MODELO + "; mira modelo.log");
                di("El modelo no terminó de arrancar. Mira el registro o vuelve a abrir la app.");
            }
        } catch (Exception e) {
            log("no pude lanzar el modelo: " + e);
        }
    }


    /** Escribe el informe de diagnostico y lo comparte. Funciona tambien cuando
     *  la app fallo: es justo cuando hace falta. No lleva nada del usuario: ni
     *  datos, ni rutas personales, ni el token del invitado. */
    private void compartirInforme() {
        try {
            StringBuilder r = new StringBuilder();
            String version = "?";
            try {
                version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception e) { log("no pude leer la version: " + e); }
            r.append("Informe de Hermes Local").append("\n");
            r.append("fecha: ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date())).append("\n");
            r.append("version de la app: ").append(version).append("\n");
            r.append("android: ").append(android.os.Build.VERSION.RELEASE)
                    .append(" (api ").append(android.os.Build.VERSION.SDK_INT).append(")").append("\n");
            r.append("arquitectura: ").append(android.os.Build.SUPPORTED_ABIS.length > 0
                    ? android.os.Build.SUPPORTED_ABIS[0] : "?").append("\n");

            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            r.append("memoria libre: ").append(mi.availMem / (1024L * 1024L)).append(" MB");
            if (mi.totalMem > 0) r.append(" de ").append(mi.totalMem / (1024L * 1024L)).append(" MB");
            r.append(" (minimo necesario para el asistente ~").append(NECESARIO_MB).append(" MB)").append("\n");

            File libs = carpetaLibs();
            String[] enDisco = libs.list();
            r.append("librerias copiadas: ").append(enDisco == null ? 0 : enDisco.length).append("\n");
            String[] listas = {"necesarias-qemu.txt", "necesarias-llama.txt"};
            for (int k = 0; k < listas.length; k++) {
                File l = new File(libs, listas[k]);
                if (!l.isFile()) continue;
                int total = 0, faltan = 0;
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(l));
                String linea;
                while ((linea = br.readLine()) != null) {
                    linea = linea.trim();
                    if (linea.length() == 0) continue;
                    total++;
                    if (!new File(libs, linea).isFile()) {
                        if (faltan == 0) r.append("faltan de ").append(listas[k]).append(":");
                        r.append(" ").append(linea);
                        faltan++;
                    }
                }
                br.close();
                r.append("\n").append(listas[k]).append(": ").append(total - faltan).append(" de ").append(total).append(" presentes").append("\n");
            }
            File mod = archivoModelo();
            r.append("modelo: ").append(mod == null ? "ninguno" : (mod.length() / (1024L * 1024L)) + " MB").append("\n");
            r.append("ventana de contexto elegida: ")
                    .append(ctxCache > 0 ? String.valueOf(ctxCache) + " tokens"
                            : "ninguna (no alcanza el minimo de " + CTX_MINIMO + ")")
                    .append(" (cache ").append(kvQ4 ? "q4_0" : "q8_0")
                    .append("; minimo util ").append(CTX_MINIMO).append(")").append("\n");
            r.append("piso de contexto en el invitado: ").append(pisoContexto)
                    .append(" (esperado ").append(PISO_ESPERADO).append(")").append("\n");
            r.append("puente del modelo: ").append(puenteArriba
                    ? "arriba en 127.0.0.1:" + PUERTO_PUENTE : "no abrio el puerto").append("\n");
            r.append("nube: modo=").append(Nube.enNube(this) ? "nube" : "local")
                    .append(" proveedor=").append(Nube.proveedor(this))
                    .append(" modelo=").append(Nube.modelo(this))
                    .append(" clave=").append(Nube.hayClave(this) ? "guardada (cifrada)" : "ninguna")
                    .append("\n");
            r.append("estado: ").append(estado == null ? "?" : estado.getText()).append("\n");
            r.append("qemu: ").append(qemu == null ? "no lanzado" : "lanzado").append("\n");
            r.append("").append("\n").append("--- registro de la app ---").append("\n");
            String bit = bitacora.toString().replace(getFilesDir().getAbsolutePath(), "<datos-de-la-app>");
            bit = bit.replaceAll("api_token=[^ \\n]+", "api_token=<oculto>");
            // Ni por descuido: si la clave se colo en alguna linea, no sale.
            String clave = claveCache;
            if (clave != null && clave.length() >= 8) bit = bit.replace(clave, "<clave-oculta>");
            String[] lineas = bit.split("\n");
            int desde = Math.max(0, lineas.length - 40);
            for (int i = desde; i < lineas.length; i++) r.append(lineas[i]).append("\n");

            File f = InformeProvider.archivo(this);
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            out.write(r.toString().getBytes("UTF-8"));
            out.close();

            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_SEND);
            it.setType("text/plain");
            it.putExtra(android.content.Intent.EXTRA_STREAM, InformeProvider.uri());
            it.putExtra(android.content.Intent.EXTRA_SUBJECT, "Informe de Hermes Local");
            it.putExtra(android.content.Intent.EXTRA_TEXT, "Informe de arranque de Hermes Local.");
            it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(android.content.Intent.createChooser(it, "Compartir informe"));
            log("informe escrito: " + f.length() + " bytes");
        } catch (Exception e) {
            log("no pude preparar el informe: " + e);
            paso("No pude preparar el informe: " + e.getMessage());
        }
    }

    /** Avisos de licencia de todo lo que va dentro de la app. */
    private static final String LICENCIAS =
        "Esta app incluye piezas de otros proyectos, cada una con su licencia.\n\n"
      + "1) Hermes-Android-Linux (receta del Linux invitado, scripts del invitado)\n"
      + "   MIT License. Copyright (c) 2026 AI2TH.\n"
      + "   https://github.com/romeomile/Hermes-Android-Linux\n"
      + "   Se usa su receta de construccion (image/build_guest_image.sh) para armar\n"
      + "   nuestro propio disco con Hermes dentro; no se redistribuye su imagen publicada.\n\n"
      + "2) Hermes Agent (Nous Research)\n"
      + "   https://github.com/NousResearch/hermes-agent - MIT / Other. Sin modificaciones.\n\n"
      + "3) QEMU (emulador, paquetes de Termux)\n"
      + "   GPLv2. El binario se usa sin modificar; el codigo fuente esta en\n"
      + "   https://github.com/termux/termux-packages y https://www.qemu.org\n\n"
      + "4) Alpine Linux (kernel, initramfs y paquetes del invitado)\n"
      + "   https://alpinelinux.org - licencias varias, ver /usr/share/licenses dentro del invitado.\n\n"
      + "5) llama.cpp (para servir el modelo en el telefono)\n"
      + "   MIT. https://github.com/ggml-org/llama.cpp\n\n"
      + "6) Qwen3 0.6B y Qwen3 1.7B (modelos, se descargan aparte)\n"
      + "   Apache License 2.0. Copyright Alibaba Cloud.\n"
      + "   https://huggingface.co/Qwen\n\n"
      + "El texto completo de la licencia MIT de Hermes-Android-Linux esta en el\n"
      + "archivo LICENSE del repositorio del proyecto.";

    private void verLicencias() {
        ui.post(new Runnable() { public void run() {
            new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle("Licencias")
                .setMessage(LICENCIAS)
                .setPositiveButton("Cerrar", null)
                .show();
        }});
    }

    @Override
    protected void onDestroy() {
        if (qemu != null) { try { qemu.destroy(); } catch (Exception ignored) {} }
        if (modelo != null) { try { modelo.destroy(); } catch (Exception ignored) {} }
        super.onDestroy();
    }
}
