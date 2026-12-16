package com.mundocubos.hermes;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * La parte de la nube que toca el telefono: que proveedor, que modelo, y la
 * clave guardada cifrada.
 *
 * La clave se cifra con una llave AES-256 que vive en el almacen de llaves de
 * Android (AndroidKeyStore) y que no se puede sacar de ahi: lo que queda en las
 * preferencias es solo el texto cifrado. Si el almacen de llaves falla, NO se
 * guarda nada: antes ninguna clave que una clave en claro.
 *
 * La clave se usa en un solo sitio: la cabecera Authorization de las llamadas
 * al proveedor elegido. No va al invitado, no se escribe en el registro y no
 * sale en el informe de diagnostico.
 */
final class Nube {

    static final String PREFS = "nube";
    static final String K_MODO = "modo";             // "local" o "nube"
    static final String K_PROVEEDOR = "proveedor";   // id de PROVEEDORES
    static final String K_BASE = "base";             // https://.../v1
    static final String K_MODELO = "modelo";         // id del modelo en la nube
    static final String K_CLAVE = "clave";           // "iv:ct", las dos en base64
    static final String K_CLAVE_FECHA = "clave_fecha";

    static final String ALMACEN = "AndroidKeyStore";
    static final String ALIAS = "hermes-nube";

    /** Un proveedor con lo que hay que ponerle para que funcione. */
    static final class Proveedor {
        final String id, nombre, base, modelo;
        Proveedor(String id, String nombre, String base, String modelo) {
            this.id = id; this.nombre = nombre; this.base = base; this.modelo = modelo;
        }
        public String toString() { return nombre; }
    }

    /** Los dos que Sam pidio, y la puerta abierta a cualquier otro compatible. */
    static final Proveedor OPENROUTER = new Proveedor("openrouter", "OpenRouter",
            "https://openrouter.ai/api/v1", "qwen/qwen3-30b-a3b");
    static final Proveedor GROQ = new Proveedor("groq", "Groq",
            "https://api.groq.com/openai/v1", "");
    static final Proveedor OTRO = new Proveedor("otro", "Otro (compatible con OpenAI)", "", "");
    static final Proveedor[] PROVEEDORES = {OPENROUTER, GROQ, OTRO};

    static Proveedor porId(String id) {
        for (int i = 0; i < PROVEEDORES.length; i++) {
            if (PROVEEDORES[i].id.equals(id)) return PROVEEDORES[i];
        }
        return OPENROUTER;
    }

    private Nube() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enNube(Context c) {
        return "nube".equals(prefs(c).getString(K_MODO, "local"));
    }

    static void modo(Context c, boolean nube) {
        prefs(c).edit().putString(K_MODO, nube ? "nube" : "local").commit();
    }

    static String proveedor(Context c) {
        return prefs(c).getString(K_PROVEEDOR, OPENROUTER.id);
    }

    static String base(Context c) {
        return prefs(c).getString(K_BASE, OPENROUTER.base);
    }

    static String modelo(Context c) {
        return prefs(c).getString(K_MODELO, OPENROUTER.modelo);
    }

    static void guardarAjustes(Context c, String proveedor, String base, String modelo) {
        prefs(c).edit()
                .putString(K_PROVEEDOR, proveedor == null ? OPENROUTER.id : proveedor)
                .putString(K_BASE, base == null ? "" : base.trim())
                .putString(K_MODELO, modelo == null ? "" : modelo.trim())
                .commit();
    }

    static boolean hayClave(Context c) {
        String v = prefs(c).getString(K_CLAVE, null);
        return v != null && v.indexOf(':') > 0;
    }

    static String fechaClave(Context c) {
        return prefs(c).getString(K_CLAVE_FECHA, "");
    }

    // ------------------------------------------------------------ la clave

    private static SecretKey llave() throws Exception {
        KeyStore ks = KeyStore.getInstance(ALMACEN);
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ALMACEN);
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build());
        return kg.generateKey();
    }

    /** Guarda la clave cifrada. Si no se puede cifrar, no se guarda nada y se
     *  devuelve el motivo: nunca se deja la clave en claro en el telefono. */
    static String guardarClave(Context c, String clave) {
        String limpia = clave == null ? "" : clave.trim();
        if (limpia.length() < 8) return "la clave parece muy corta (menos de 8 caracteres): no se guardo";
        try {
            Cipher cif = Cipher.getInstance("AES/GCM/NoPadding");
            cif.init(Cipher.ENCRYPT_MODE, llave());
            byte[] ct = cif.doFinal(limpia.getBytes("UTF-8"));
            String valor = Base64.encodeToString(cif.getIV(), Base64.NO_WRAP) + ":"
                    + Base64.encodeToString(ct, Base64.NO_WRAP);
            boolean ok = prefs(c).edit()
                    .putString(K_CLAVE, valor)
                    .putString(K_CLAVE_FECHA, new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                            java.util.Locale.US).format(new java.util.Date()))
                    .commit();
            return ok ? null : "no se pudo escribir la clave cifrada";
        } catch (Exception e) {
            return "no se pudo cifrar la clave (" + e.getClass().getSimpleName()
                    + "): no se guardo";
        }
    }

    /** Devuelve la clave descifrada, o null si no hay o no se puede leer. */
    static String clave(Context c) {
        String v = prefs(c).getString(K_CLAVE, null);
        if (v == null) return null;
        int d = v.indexOf(':');
        if (d <= 0) return null;
        try {
            byte[] iv = Base64.decode(v.substring(0, d), Base64.NO_WRAP);
            byte[] ct = Base64.decode(v.substring(d + 1), Base64.NO_WRAP);
            Cipher cif = Cipher.getInstance("AES/GCM/NoPadding");
            cif.init(Cipher.DECRYPT_MODE, llave(), new GCMParameterSpec(128, iv));
            return new String(cif.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    static void borrarClave(Context c) {
        prefs(c).edit().remove(K_CLAVE).remove(K_CLAVE_FECHA).commit();
    }

    // ------------------------------------------------------------ probar

    /** Lo que salio de probar contra el proveedor. */
    static final class Prueba {
        boolean ok;
        String detalle = "";
        List<String> modelos = new ArrayList<String>();
    }

    /** Habla de verdad con el proveedor: primero su lista de modelos (prueba la
     *  direccion y la clave) y despues una peticion minima de chat con el modelo
     *  elegido (prueba el modelo). Devuelve lo que contesto, tal cual. */
    static Prueba probar(String base, String modelo, String clave) {
        Prueba p = new Prueba();
        Map<String, String> cab = new HashMap<String, String>();
        String b = base == null ? "" : base.trim();
        if (b.length() == 0) { p.detalle = "falta la direccion del proveedor"; return p; }
        if (clave == null || clave.trim().length() == 0) { p.detalle = "falta la clave"; return p; }
        String dirModelos = PuenteNube.unir(b, "/models");
        try {
            PuenteNube.Upstream up = PuenteNube.abrir(dirModelos, "GET", null, clave.trim(), cab);
            int cod = up.codigo;
            // La lista de OpenRouter pasa de 900 KB: se lee entera, si no se
            // queda a medias y el modelo elegido "no aparece".
            String cuerpo = PuenteNube.texto(up.in, 8000000);
            up.cerrar();
            if (cod >= 400) {
                p.detalle = "la lista de modelos contesto HTTP " + cod + ": "
                        + PuenteNube.mensajeDeError(cuerpo);
                return p;
            }
            p.modelos = ids(cuerpo);
            if (p.modelos.isEmpty()) {
                p.detalle = "la lista de modelos llego vacia o no se pudo leer (HTTP " + cod + ")";
                return p;
            }
        } catch (Exception e) {
            p.detalle = "no se pudo llegar a " + dirModelos + ": " + PuenteNube.mensajeCorto(e);
            return p;
        }
        String m = modelo == null ? "" : modelo.trim();
        if (m.length() == 0) {
            p.detalle = "la clave sirve: el proveedor dio " + p.modelos.size()
                    + " modelos. Falta elegir cual";
            return p;
        }
        String pedido = "{\"model\":\"" + m + "\",\"messages\":[{\"role\":\"user\","
                + "\"content\":\"Contesta solo: ok\"}],\"max_tokens\":1}";
        try {
            PuenteNube.Upstream up = PuenteNube.abrir(PuenteNube.unir(b, "/chat/completions"),
                    "POST", pedido.getBytes("UTF-8"), clave.trim(), cab);
            int cod = up.codigo;
            String cuerpo = PuenteNube.texto(up.in, 20000);
            up.cerrar();
            if (cod >= 400) {
                p.detalle = "el modelo " + m + " contesto HTTP " + cod + ": "
                        + PuenteNube.mensajeDeError(cuerpo);
                return p;
            }
            p.ok = true;
            p.detalle = "funciona: " + m + " contesto HTTP 200" + textoDe(cuerpo);
        } catch (Exception e) {
            p.detalle = "no se pudo completar la peticion: " + PuenteNube.mensajeCorto(e);
        }
        return p;
    }

    /** Saca los ids de la lista de modelos sin depender de nadie. */
    static List<String> ids(String cuerpo) {
        List<String> r = new ArrayList<String>();
        if (cuerpo == null) return r;
        int i = 0;
        while (true) {
            int a = cuerpo.indexOf("\"id\"", i);
            if (a < 0) break;
            int d = cuerpo.indexOf(':', a);
            if (d < 0) break;
            int c1 = cuerpo.indexOf('"', d + 1);
            if (c1 < 0) break;
            int c2 = c1 + 1;
            while (c2 < cuerpo.length()) {
                char ch = cuerpo.charAt(c2);
                if (ch == '\\') { c2 += 2; continue; }
                if (ch == '"') break;
                c2++;
            }
            if (c2 >= cuerpo.length()) break;
            String id = cuerpo.substring(c1 + 1, c2);
            if (id.length() > 0 && !r.contains(id)) r.add(id);
            i = c2 + 1;
        }
        return r;
    }

    /** El texto que contesto, si contesto algo. */
    static String textoDe(String cuerpo) {
        if (cuerpo == null) return "";
        int a = cuerpo.indexOf("\"content\"");
        if (a < 0) return " (sin texto en la respuesta)";
        int d = cuerpo.indexOf(':', a);
        if (d < 0) return "";
        int c1 = cuerpo.indexOf('"', d + 1);
        if (c1 < 0) return "";
        int c2 = c1 + 1;
        while (c2 < cuerpo.length()) {
            char ch = cuerpo.charAt(c2);
            if (ch == '\\') { c2 += 2; continue; }
            if (ch == '"') break;
            c2++;
        }
        if (c2 >= cuerpo.length()) return "";
        String t = cuerpo.substring(c1 + 1, c2).trim();
        return t.length() == 0 ? " (contesto vacio)" : ": \"" + PuenteNube.recorta(t, 60) + "\"";
    }
}
