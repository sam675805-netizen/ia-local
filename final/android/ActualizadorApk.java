package com.mundocubos.hermes;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Compañero de {@link Actualizador}: le deja al instalador de Android leer el
 * APK que la app acaba de bajar. Android 7 o superior no acepta un archivo de
 * la carpeta privada si no viene por un content:// con permiso de lectura.
 *
 * Se declara en el manifiesto con la autoridad resuelta, con el paquete real
 * (en Hermes: "com.mundocubos.hermes.actualizador"). Android no sustituye
 * ${applicationId}: si el marcador llega al APK, dos apps quedan con la misma
 * autoridad y la instalacion se rechaza. build.sh lo resuelve y falla si sobrevive.
 */
public class ActualizadorApk extends ContentProvider {

    static Uri uri(Context c, String nombreArchivo) {
        return Uri.parse("content://" + c.getPackageName() + ".actualizador/" + nombreArchivo);
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        File f = new File(getContext().getCacheDir(), "actualizacion.apk");
        if (!f.isFile()) throw new FileNotFoundException("no hay apk");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}

