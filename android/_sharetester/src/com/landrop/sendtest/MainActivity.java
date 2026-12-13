package com.landrop.sendtest;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Random;

/**
 * 模拟微信/QQ 的“分享到其他应用”：
 * 用自己的 FileProvider 生成 content:// uri，带 FLAG_GRANT_READ_URI_PERMISSION
 * 直接投递给 LanDrop，验证真实的跨应用授权分享链路。
 */
public class MainActivity extends Activity {

    private static final String TAG = "SendTest";
    private static final String AUTH = "content://com.landrop.sendtest.files/";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        doShare(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        doShare(intent);
    }

    private void doShare(Intent intent) {
        boolean multi = intent.getBooleanExtra("multi", false);
        boolean text = intent.getBooleanExtra("text", false);
        try {
            if (text) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, "这是一条来自其他应用的分享文本，用来测试 LanDrop 的文本分享。");
                i.putExtra(Intent.EXTRA_SUBJECT, "分享的会议要点");
                i.setClassName("com.landrop.app", "com.landrop.app.MainActivity");
                startActivity(i);
                Log.i(TAG, "sent text share");
            } else if (multi) {
                Uri u1 = makeFile("微信多图_1.jpg", 120 * 1024, 11);
                Uri u2 = makeFile("微信多图_2.jpg", 90 * 1024, 22);
                ArrayList<Uri> list = new ArrayList<Uri>();
                list.add(u1);
                list.add(u2);
                Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                i.setType("image/jpeg");
                i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, list);
                i.setClassName("com.landrop.app", "com.landrop.app.MainActivity");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(i);
                Log.i(TAG, "sent multi share");
            } else {
                Uri u = makeFile("微信分享测试.jpg", 300 * 1024, 7);
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("image/jpeg");
                i.putExtra(Intent.EXTRA_STREAM, u);
                i.setClassName("com.landrop.app", "com.landrop.app.MainActivity");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(i);
                Log.i(TAG, "sent single share");
            }
        } catch (Exception e) {
            Log.e(TAG, "share failed", e);
        }
    }

    private Uri makeFile(String name, int size, long seed) throws Exception {
        File dir = new File(getCacheDir(), "share");
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, name);
        byte[] buf = new byte[size];
        new Random(seed).nextBytes(buf);
        FileOutputStream fo = new FileOutputStream(f);
        try {
            fo.write(buf);
            fo.flush();
        } finally {
            fo.close();
        }
        return Uri.parse(AUTH + name);
    }
}
