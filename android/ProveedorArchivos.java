package com.mundocubos.ia;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Proveedor mínimo para compartir archivos con otras apps (WhatsApp y demás).
 * Existe porque desde Android 7 no se puede pasar un archivo por file:// a otra
 * app: hay que darlo por content:// con permiso temporal.
 *
 * Las direcciones son content://<paquete>.archivos/<nombre> y solo se sirven
 * archivos que estén en la carpeta de caché "compartir" de la app.
 */
public class ProveedorArchivos extends ContentProvider {

    private File carpeta() {
        File d = new File(getContext().getCacheDir(), "compartir");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        String nombre = uri.getLastPathSegment();
        if (nombre == null || nombre.contains("/") || nombre.contains("..")) {
            throw new FileNotFoundException("nombre no válido");
        }
        File f = new File(carpeta(), nombre);
        if (!f.isFile()) throw new FileNotFoundException("no existe " + nombre);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] proyeccion, String sel, String[] args, String orden) {
        String nombre = uri.getLastPathSegment();
        File f = new File(carpeta(), nombre == null ? "" : nombre);
        String[] cols = proyeccion != null ? proyeccion
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols, 1);
        Object[] fila = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) fila[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) fila[i] = f.length();
            else fila[i] = null;
        }
        c.addRow(fila);
        return c;
    }

    @Override
    public String getType(Uri uri) {
        String n = uri.getLastPathSegment();
        if (n != null && n.toLowerCase().endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
