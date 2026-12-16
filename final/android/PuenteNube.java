package com.mundocubos.hermes;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Puente entre el agente que corre dentro del invitado y el modelo.
 *
 * El invitado habla SIEMPRE con este puente (lo ve en 10.0.2.2:8766) y el
 * puente decide a donde va cada peticion:
 *
 *   - Modo local: la reenvia tal cual al servidor del modelo del telefono
 *     (127.0.0.1:8765). Es el camino de siempre, solo con un salto mas.
 *   - Modo nube: la reenvia al proveedor elegido (OpenRouter, Groq o cualquier
 *     otro compatible con OpenAI) con la clave del usuario.
 *
 * Si el proveedor falla (clave mala, sin red, HTTP 400 o mas, o no contesta a
 * tiempo), el puente lo dice y contesta esa misma peticion con el modelo local:
 * el agente nunca se queda sin respuesta.
 *
 * La clave no sale de aqui hacia el invitado: el invitado sigue mandando
 * api_key=local y el puente la cambia por la del proveedor solo en la llamada
 * a ese proveedor.
 *
 * Esta clase no usa nada de Android a proposito, para poder probarla fuera del
 * telefono con un JVM normal.
 */
public final class PuenteNube implements Runnable {

    /** Lo que el puente necesita saber y como avisar. Lo implementa la app. */
    public interface Ajustes {
        /** Si ahora mismo contesta la nube. */
        boolean nube();
        /** Base del proveedor, con /v1 al final (https://openrouter.ai/api/v1). */
        String base();
        /** Id del modelo en la nube (qwen/qwen3-30b-a3b). */
        String modelo();
        /** Clave del proveedor ya descifrada, o null si no hay. */
        String clave();
        /** Base del modelo local, con /v1 al final. */
        String baseLocal();
        /** Linea para la persona: aparece en el registro y en el chat. */
        void aviso(String texto);
    }

    static final Charset UTF8 = Charset.forName("UTF-8");
    /** Si el proveedor contesta con un codigo de error, se lee como mucho esto. */
    static final int TROZO_ERROR = 600;

    private final int puerto;
    private final Ajustes ajustes;
    private volatile boolean vivo = true;
    private ServerSocket servidor;
    private String ultimoAviso = "";
    private long ultimoAvisoTs = 0L;

    public PuenteNube(int puerto, Ajustes ajustes) {
        this.puerto = puerto;
        this.ajustes = ajustes;
    }

    /** Si el puerto quedo abierto. La app lo consulta para saber si puede
     *  apuntar al invitado aqui o si tiene que hablarle directo al modelo. */
    public boolean arriba() {
        return servidor != null && !servidor.isClosed();
    }

    public void cerrar() {
        vivo = false;
        try { if (servidor != null) servidor.close(); } catch (IOException ignored) { }
    }

    public void run() {
        try {
            servidor = new ServerSocket(puerto, 50, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            servidor = null;
            aviso("el puente no pudo abrir el puerto " + puerto + " (" + e.getMessage()
                    + "): el invitado hablara directo con el modelo");
            return;
        }
        while (vivo) {
            Socket c = null;
            try {
                c = servidor.accept();
                final Socket cliente = c;
                Thread t = new Thread(new Runnable() {
                    public void run() { atender(cliente); }
                }, "puente-nube");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (vivo) aviso("el puente dejo de aceptar conexiones: " + e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------- una peticion

    private void atender(Socket c) {
        OutputStream out = null;
        try {
            c.setSoTimeout(900000);
            InputStream in = c.getInputStream();
            out = c.getOutputStream();
            String[] primera = new String[1];
            Map<String, String> cab = new HashMap<String, String>();
            if (!leerCabeceras(in, primera, cab)) return;
            String[] partes = primera[0] == null ? new String[0] : primera[0].split(" ");
            if (partes.length < 2) {
                responderError(out, 400, "peticion mal formada: " + primera[0]);
                return;
            }
            String metodo = partes[0].toUpperCase(Locale.US);
            String ruta = partes[1];
            byte[] cuerpo = leerCuerpo(in, cab);

            // "/v1/chat/completions" -> "/chat/completions": la base ya lleva /v1.
            String resto = ruta;
            if (resto.startsWith("/v1/")) resto = resto.substring(3);
            else if (resto.equals("/v1")) resto = "/";

            boolean nube = ajustes.nube();
            String clave = ajustes.clave();
            String base = ajustes.base();
            if (nube && (clave == null || clave.trim().length() == 0)) {
                aviso("elegiste la nube pero no hay clave guardada: contesta el modelo local");
                nube = false;
            } else if (nube && (base == null || base.trim().length() == 0)) {
                aviso("elegiste la nube pero falta la direccion del proveedor: contesta el modelo local");
                nube = false;
            }

            if (nube) {
                String url = unir(base, resto);
                byte[] conModelo = conModelo(cuerpo, ajustes.modelo());
                Upstream up = null;
                try {
                    up = abrir(url, metodo, conModelo, clave.trim(), cab);
                    if (up.codigo >= 400) {
                        int cod = up.codigo;
                        String detalle = texto(up.in, TROZO_ERROR);
                        up.cerrar();
                        up = null;
                        String porque = mensajeDeError(detalle);
                        aviso("la nube no acepto la peticion (HTTP " + cod
                                + (porque.length() > 0 ? ": " + porque : "") + "): contesta el modelo local");
                    } else {
                        reenviar(out, up);
                        return;
                    }
                } catch (Exception e) {
                    aviso("no se pudo llegar al proveedor (" + mensajeCorto(e)
                            + "): contesta el modelo local");
                } finally {
                    if (up != null) up.cerrar();
                }
            }

            // Camino local: el mismo de siempre.
            Upstream local = null;
            try {
                local = abrir(unir(ajustes.baseLocal(), resto), metodo, cuerpo, "local", cab);
                reenviar(out, local);
            } catch (Exception e) {
                responderError(out, 502, "el modelo del telefono todavia no responde ("
                        + mensajeCorto(e) + ")");
            } finally {
                if (local != null) local.cerrar();
            }
        } catch (Exception e) {
            try { if (out != null) responderError(out, 500, mensajeCorto(e)); } catch (Exception ignored) { }
        } finally {
            try { c.close(); } catch (IOException ignored) { }
        }
    }

    // -------------------------------------------------------------- piezas http

    /** Una respuesta del servidor de arriba, abierta y sin leer del todo. */
    static final class Upstream {
        int codigo;
        String tipo;
        InputStream in;
        HttpURLConnection c;
        void cerrar() {
            try { if (in != null) in.close(); } catch (IOException ignored) { }
            if (c != null) c.disconnect();
        }
    }

    static Upstream abrir(String url, String metodo, byte[] cuerpo, String bearer,
                          Map<String, String> cabCliente) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(metodo);
        c.setConnectTimeout(20000);
        c.setReadTimeout(900000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Authorization", "Bearer " + bearer);
        String tipo = cabCliente.get("content-type");
        c.setRequestProperty("Content-Type", tipo == null ? "application/json" : tipo);
        String acepta = cabCliente.get("accept");
        c.setRequestProperty("Accept", acepta == null ? "application/json" : acepta);
        if (cuerpo != null && cuerpo.length > 0) {
            // Sin setFixedLengthStreamingMode a proposito: con el, el JDK pierde
            // el cuerpo de un 401 y con el se va el mensaje del proveedor ("Invalid
            // API Key"), que es justo lo que hay que poder ensenar. Medido.
            c.setDoOutput(true);
            OutputStream o = c.getOutputStream();
            o.write(cuerpo);
            o.flush();
            o.close();
        }
        Upstream u = new Upstream();
        u.c = c;
        u.codigo = c.getResponseCode();
        u.tipo = c.getContentType();
        u.in = u.codigo >= 400 ? c.getErrorStream() : c.getInputStream();
        if (u.in == null && u.codigo >= 400) {
            // Algunos servidores no dejan el cuerpo de error donde se espera.
            try { u.in = c.getInputStream(); } catch (Exception ignored) { }
        }
        if (u.in == null) u.in = new java.io.ByteArrayInputStream(new byte[0]);
        return u;
    }

    /** Manda al cliente lo que contesto el servidor de arriba, tal cual y sin
     *  guardarlo entero en memoria: asi el chorreo de tokens va saliendo. */
    private void reenviar(OutputStream out, Upstream up) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(up.codigo).append(' ')
         .append(up.codigo == 200 ? "OK" : "Respuesta").append("\r\n");
        h.append("Content-Type: ").append(up.tipo == null ? "application/json" : up.tipo).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(UTF8));
        out.flush();
        byte[] buf = new byte[8192];
        int n;
        while ((n = up.in.read(buf)) > 0) {
            out.write(buf, 0, n);
            out.flush();
        }
        out.flush();
    }

    private void responderError(OutputStream out, int codigo, String texto) throws IOException {
        String cuerpo = "{\"error\":{\"message\":" + comilla(texto) + ",\"type\":\"puente\"}}";
        byte[] b = cuerpo.getBytes(UTF8);
        String h = "HTTP/1.1 " + codigo + " Error\r\nContent-Type: application/json\r\n"
                 + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(UTF8));
        out.write(b);
        out.flush();
    }

    // ------------------------------------------------------------- texto y json

    private static String comilla(String t) {
        StringBuilder o = new StringBuilder("\"");
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"' || c == '\\') o.append('\\').append(c);
            else if (c == '\n') o.append(' ');
            else if (c < 0x20) o.append(' ');
            else o.append(c);
        }
        return o.append('"').toString();
    }

    /** Cambia el modelo que pide el invitado ("local") por el de la nube. Se
     *  toca SOLO la primera clave "model" del JSON, que es la de arriba. */
    static byte[] conModelo(byte[] cuerpo, String modelo) {
        if (cuerpo == null || cuerpo.length == 0) return cuerpo;
        if (modelo == null || modelo.trim().length() == 0) return cuerpo;
        String t = new String(cuerpo, UTF8);
        int m = t.indexOf("\"model\"");
        if (m < 0) return cuerpo;
        int d = t.indexOf(':', m);
        if (d < 0) return cuerpo;
        int i = d + 1;
        while (i < t.length() && Character.isWhitespace(t.charAt(i))) i++;
        if (i >= t.length() || t.charAt(i) != '"') return cuerpo;
        int fin = i + 1;
        while (fin < t.length()) {
            char c = t.charAt(fin);
            if (c == '\\') { fin += 2; continue; }
            if (c == '"') break;
            fin++;
        }
        if (fin >= t.length()) return cuerpo;
        String nuevo = t.substring(0, i + 1) + modelo.trim() + t.substring(fin);
        return nuevo.getBytes(UTF8);
    }

    /** Saca el mensaje de error del proveedor ("Invalid API Key") del cuerpo. */
    static String mensajeDeError(String cuerpo) {
        if (cuerpo == null) return "";
        String t = cuerpo.trim();
        if (t.length() == 0) return "";
        int i = t.indexOf("\"message\"");
        if (i < 0) return recorta(t, 160);
        int d = t.indexOf(':', i);
        if (d < 0) return recorta(t, 160);
        int a = t.indexOf('"', d + 1);
        if (a < 0) return recorta(t, 160);
        int b = a + 1;
        while (b < t.length()) {
            char c = t.charAt(b);
            if (c == '\\') { b += 2; continue; }
            if (c == '"') break;
            b++;
        }
        if (b >= t.length()) return recorta(t, 160);
        return t.substring(a + 1, b);
    }

    static String recorta(String t, int n) {
        String s = t.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    static String mensajeCorto(Exception e) {
        String m = e.getMessage();
        if (m == null || m.length() == 0) m = e.getClass().getSimpleName();
        return recorta(m, 160);
    }

    static String unir(String base, String resto) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        String r = resto == null ? "" : resto.trim();
        if (r.length() > 0 && !r.startsWith("/")) r = "/" + r;
        return b + r;
    }

    // ------------------------------------------------------------ lectura cruda

    private boolean leerCabeceras(InputStream in, String[] primera, Map<String, String> cab)
            throws IOException {
        String l = leerLinea(in);
        if (l == null || l.trim().length() == 0) return false;
        primera[0] = l.trim();
        while (true) {
            String h = leerLinea(in);
            if (h == null || h.trim().length() == 0) break;
            int d = h.indexOf(':');
            if (d <= 0) continue;
            cab.put(h.substring(0, d).trim().toLowerCase(Locale.US), h.substring(d + 1).trim());
        }
        return true;
    }

    private static String leerLinea(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 65536) break;
        }
        if (c < 0 && b.size() == 0) return null;
        return new String(b.toByteArray(), UTF8);
    }

    private byte[] leerCuerpo(InputStream in, Map<String, String> cab) throws IOException {
        String te = cab.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.US).indexOf("chunked") >= 0) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            while (true) {
                String l = leerLinea(in);
                if (l == null) break;
                int p = l.indexOf(';');
                String hex = (p >= 0 ? l.substring(0, p) : l).trim();
                if (hex.length() == 0) continue;
                int n;
                try { n = Integer.parseInt(hex, 16); } catch (NumberFormatException e) { break; }
                if (n <= 0) { leerLinea(in); break; }
                byte[] trozo = new byte[n];
                leerTodo(in, trozo, 0, n);
                b.write(trozo, 0, n);
                leerLinea(in);
            }
            return b.toByteArray();
        }
        String cl = cab.get("content-length");
        if (cl == null) return new byte[0];
        int n;
        try { n = Integer.parseInt(cl.trim()); } catch (NumberFormatException e) { return new byte[0]; }
        if (n <= 0) return new byte[0];
        byte[] b = new byte[n];
        leerTodo(in, b, 0, n);
        return b;
    }

    private static void leerTodo(InputStream in, byte[] b, int desde, int n) throws IOException {
        int leido = 0;
        while (leido < n) {
            int r = in.read(b, desde + leido, n - leido);
            if (r < 0) throw new IOException("la peticion llego cortada");
            leido += r;
        }
    }

    static String texto(InputStream in, int max) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0 && b.size() < max) b.write(buf, 0, n);
            return recorta(new String(b.toByteArray(), UTF8), max);
        } catch (IOException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ avisos

    /** Un aviso repetido no se repite: el chat no se llena de la misma linea. */
    private void aviso(String texto) {
        long ahora = System.currentTimeMillis();
        if (texto.equals(ultimoAviso) && ahora - ultimoAvisoTs < 60000L) return;
        ultimoAviso = texto;
        ultimoAvisoTs = ahora;
        ajustes.aviso(texto);
    }
}
