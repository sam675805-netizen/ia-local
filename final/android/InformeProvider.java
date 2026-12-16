package com.mundocubos.hermes;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Deja compartir un solo archivo, el informe de diagnóstico, sin dependencias
 * externas. La app escribe informe.txt en su carpeta de caché y este proveedor
 * lo entrega a la app que el usuario elija (correo, mensajería, lo que sea).
 * No expone nada más: solo ese nombre, y solo mientras el permiso de lectura
 * viaje con el intent.
 */
public class InformeProvider extends ContentProvider {

    static final String AUTORIDAD = "com.mundocubos.hermes.informe";
    static final String NOMBRE = "informe.txt";

    static Uri uri() {
        return Uri.parse("content://" + AUTORIDAD + "/" + NOMBRE);
    }

    static File archivo(android.content.Context c) {
        return new File(c.getCacheDir(), NOMBRE);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        File f = archivo(getContext());
        if (!f.isFile()) throw new FileNotFoundException("no hay informe");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "text/plain";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
