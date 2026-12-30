package ru.raketo4ka.ryadom;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Отдаёт из getCacheDir() только файлы двух видов: установщику — скачанное обновление
 * (content://ru.raketo4ka.ryadom.apk/update.apk), получателю «Поделиться» — копию журнала
 * (…/report-….txt, ZhurnalApp.share). Только чтение; доступ получатель берёт разовым
 * разрешением FLAG_GRANT_READ_URI_PERMISSION, сам провайдер наружу закрыт.
 */
public final class ApkProvider extends ContentProvider {
    static final String AUTH = "ru.raketo4ka.ryadom.apk";
    static final String NAME = "update.apk";
    static final String MIME = "application/vnd.android.package-archive";

    static Uri uri() { return Uri.parse("content://" + AUTH + "/" + NAME); }

    static Uri logUri(String name) { return Uri.parse("content://" + AUTH + "/" + name); }

    /** Файл по адресу; чужое имя — null. */
    private File file(Uri u) {
        if (getContext() == null || u == null) return null;
        String n = u.getLastPathSegment();
        if (uri().equals(u)) return new File(getContext().getCacheDir(), NAME);
        if (!Zhurnal.exportName(n) || !logUri(n).equals(u)) return null;
        File f = new File(getContext().getCacheDir(), n);
        return f.isFile() && Zhurnal.recent(f) ? f : null;
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri u) {
        String n = u.getLastPathSegment();
        return NAME.equals(n) ? MIME : Zhurnal.exportName(n) ? "text/plain" : null;
    }

    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        File f = file(u);
        if (f == null || !"r".equals(mode) || !f.exists())
            throw new FileNotFoundException(u.toString());
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri u, String[] proj, String sel, String[] args, String sort) {
        File f = file(u);
        if (f == null) return null;
        MatrixCursor c = new MatrixCursor(new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE });
        c.addRow(new Object[] { Zhurnal.exportName(f.getName()) ? "ryadom-zhurnal.txt" : "ryadom.apk", f.length() });
        return c;
    }

    @Override public Uri insert(Uri u, ContentValues v) { return null; }

    @Override public int delete(Uri u, String s, String[] a) { return 0; }

    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
