package com.landrop.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** 另存到系统 Download/LanDrop 并打开 */
public class Save {

    public static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String ext = name.substring(dot + 1).toLowerCase();
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (m != null) return m;
        }
        return "application/octet-stream";
    }

    /** 复制到 系统下载/LanDrop，返回可访问的 content Uri（失败返回 null） */
    public static Uri exportToDownloads(Context ctx, File src) {
        String mime = mimeOf(src.getName());
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, src.getName());
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LanDrop");
                Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) return null;
                copyTo(ctx, src, uri);
                return uri;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LanDrop");
                if (!dir.exists() && !dir.mkdirs()) return null;
                File out = unique(dir, src.getName());
                FileInputStream in = new FileInputStream(src);
                FileOutputStream os = new FileOutputStream(out);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    os.flush();
                } finally {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        os.close();
                    } catch (IOException ignored) {
                    }
                }
                MediaScannerConnection.scanFile(ctx, new String[]{out.getAbsolutePath()}, new String[]{mime}, null);
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DATA, out.getAbsolutePath());
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, out.getName());
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                return ctx.getContentResolver().insert(MediaStore.Files.getContentUri("external"), v);
            }
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean copyTo(Context ctx, File src, Uri dst) {
        try {
            InputStream in = new FileInputStream(src);
            OutputStream os = ctx.getContentResolver().openOutputStream(dst, "w");
            if (os == null) {
                in.close();
                return false;
            }
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
                try {
                    os.close();
                } catch (IOException ignored) {
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void open(Context ctx, Uri uri, String mime) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + System.currentTimeMillis() + ext);
    }
}
