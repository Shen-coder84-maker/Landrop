package com.landrop.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_PICK = 1001;
    private static final int REQ_SAVEAS = 1002;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Net.Dev> devices = new ArrayList<Net.Dev>();
    private final List<Item> queue = new ArrayList<Item>();
    private final List<Rec> recv = new ArrayList<Rec>();

    private Net.Dev selected;
    private boolean sending = false;
    private File recvDir;
    private HttpServer server;
    private File pendingSave;
    private String devName;

    private LinearLayout devBox, queueBox, recvBox;
    private TextView meText, devStatus, queueSize, progText, dirHint;
    private Button btnSend, btnPick, btnScan, btnCopy, btnManual;
    private ProgressBar prog;

    private static class Item {
        Uri uri;
        String name;
        long size;
    }

    private static class Rec {
        File file;
        String from;
        long time;
    }

    // ------------------------------------------------------------ lifecycle
    @Override
    protected void onCreate(Bundle b) {
        installCrashLog();
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        devName = Build.MODEL == null ? "我的手机" : Build.MODEL;

        meText = (TextView) findViewById(R.id.meText);
        devStatus = (TextView) findViewById(R.id.devStatus);
        devBox = (LinearLayout) findViewById(R.id.devBox);
        queueBox = (LinearLayout) findViewById(R.id.queueBox);
        queueSize = (TextView) findViewById(R.id.queueSize);
        recvBox = (LinearLayout) findViewById(R.id.recvBox);
        dirHint = (TextView) findViewById(R.id.dirHint);
        prog = (ProgressBar) findViewById(R.id.prog);
        progText = (TextView) findViewById(R.id.progText);
        btnSend = (Button) findViewById(R.id.btnSend);
        btnPick = (Button) findViewById(R.id.btnPick);
        btnScan = (Button) findViewById(R.id.btnScan);
        btnCopy = (Button) findViewById(R.id.btnCopy);
        btnManual = (Button) findViewById(R.id.btnManual);

        recvDir = new File(getExternalFilesDir(null), "received");
        if (!recvDir.exists()) recvDir.mkdirs();

        btnPick.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pickFiles();
            }
        });
        btnSend.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                sendAll();
            }
        });
        btnScan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                scan();
            }
        });
        btnCopy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyAddr();
            }
        });
        btnManual.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                manualAdd();
            }
        });

        refreshMe();
        loadRecvFromDisk();
        startServer();
        Net.selfName = devName;
        Net.startResponder(devName);

        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2001);
        }

        ui.postDelayed(new Runnable() {
            public void run() {
                scan();
            }
        }, 200);

        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMe();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        Net.stopResponder();
        super.onDestroy();
    }

    // ------------------------------------------------------------ helpers
    /** 崩溃时把堆栈写入应用目录 crash.log，便于反馈问题 */
    private void installCrashLog() {
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    File dir = getExternalFilesDir(null);
                    if (dir != null) {
                        java.io.FileWriter fw = new java.io.FileWriter(new File(dir, "crash.log"), true);
                        fw.write("\n==== " + new java.util.Date().toString() + " ====\n");
                        java.io.PrintWriter pw = new java.io.PrintWriter(fw);
                        e.printStackTrace(pw);
                        pw.flush();
                        fw.close();
                    }
                } catch (Throwable ignored) {
                }
                if (def != null) def.uncaughtException(t, e);
            }
        });
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void refreshMe() {
        String ip = Net.localIp();
        meText.setText("本机：" + devName + " · " + ip + ":" + Net.HTTP_PORT);
    }

    private void copyAddr() {
        String addr = "http://" + Net.localIp() + ":" + Net.HTTP_PORT + "/";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("LanDrop", addr));
            toast("已复制：" + addr);
        } catch (Exception e) {
            toast("复制失败");
        }
    }

    static String fmtSize(long n) {
        if (n < 1024) return n + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double d = n;
        int i = -1;
        do {
            d /= 1024;
            i++;
        } while (d >= 1024 && i < 3);
        return String.format(Locale.US, d >= 100 ? "%.0f %s" : "%.1f %s", d, u[i]);
    }

    // ------------------------------------------------------------ 接收服务
    private void startServer() {
        server = new HttpServer(recvDir, devName);
        server.setListener(new HttpServer.Listener() {
            public void onReceived(final File f, final String from, final long size) {
                ui.post(new Runnable() {
                    public void run() {
                        addRecv(f, from);
                        toast("已收到「" + f.getName() + "」");
                    }
                });
            }
        });
        if (!server.start(Net.HTTP_PORT)) {
            toast("端口 " + Net.HTTP_PORT + " 被占用，可能无法接收文件");
        }
        dirHint.setText("保存于应用目录");
    }

    private void loadRecvFromDisk() {
        File[] fs = recvDir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (File f : fs) {
            if (f.isFile() && !f.getName().endsWith(".part")) {
                Rec r = new Rec();
                r.file = f;
                r.from = "";
                r.time = f.lastModified();
                recv.add(r);
            }
        }
        buildRecv();
    }

    private void addRecv(File f, String from) {
        Rec r = new Rec();
        r.file = f;
        r.from = from;
        r.time = f.lastModified();
        recv.add(0, r);
        buildRecv();
    }

    private void buildRecv() {
        recvBox.removeAllViews();
        if (recv.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("还没有收到文件\n其他设备发来的文件会出现在这里");
            t.setTextSize(12);
            t.setTextColor(0xFF9AA3AF);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(22), 0, dp(22));
            recvBox.addView(t);
            return;
        }
        for (int i = 0; i < recv.size(); i++) {
            recvBox.addView(buildRecvRow(recv.get(i)));
        }
    }

    private View buildRecvRow(final Rec r) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(8), dp(2), dp(8));
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                recvMenu(r);
            }
        });

        TextView th = new TextView(this);
        th.setText(extLabel(r.file.getName()));
        th.setTextSize(9.5f);
        th.setTypeface(Typeface.DEFAULT_BOLD);
        th.setTextColor(0xFF64748B);
        th.setGravity(Gravity.CENTER);
        th.setBackgroundResource(R.drawable.bg_thumb);
        row.addView(th, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = dp(11);
        row.addView(meta, mlp);

        TextView nm = new TextView(this);
        nm.setText(r.file.getName());
        nm.setTextSize(13);
        nm.setTextColor(0xFF111827);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        meta.addView(nm);

        TextView sub = new TextView(this);
        sub.setText(fmtSize(r.file.length()) + " · " + timeStr(r.time) + (TextUtils.isEmpty(r.from) ? "" : (" · " + r.from)));
        sub.setTextSize(11);
        sub.setTextColor(0xFF6B7280);
        sub.setPadding(0, dp(2), 0, 0);
        meta.addView(sub);

        TextView more = new TextView(this);
        more.setText("⋯");
        more.setTextSize(16);
        more.setTextColor(0xFF9AA3AF);
        more.setPadding(dp(8), 0, dp(8), 0);
        row.addView(more);

        return row;
    }

    static String extLabel(String name) {
        int dot = name.lastIndexOf('.');
        String e = dot > 0 ? name.substring(dot + 1).toUpperCase(Locale.US) : "FILE";
        if (e.length() > 4) e = e.substring(0, 4);
        return e;
    }

    static String timeStr(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        return f.format(new Date(ms));
    }

    private void recvMenu(final Rec r) {
        new AlertDialog.Builder(this)
                .setTitle(r.file.getName())
                .setItems(new String[]{"打开", "另存为…", "删除"}, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) openRecv(r);
                        else if (which == 1) saveAs(r);
                        else confirmDelete(r);
                    }
                })
                .show();
    }

    private void openRecv(final Rec r) {
        toast("正在准备打开…");
        new Thread(new Runnable() {
            public void run() {
                final Uri uri = Save.exportToDownloads(MainActivity.this, r.file);
                ui.post(new Runnable() {
                    public void run() {
                        if (uri == null) {
                            toast("无法打开：请检查存储权限");
                            return;
                        }
                        Save.open(MainActivity.this, uri, Save.mimeOf(r.file.getName()));
                    }
                });
            }
        }).start();
    }

    private void saveAs(Rec r) {
        pendingSave = r.file;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(Save.mimeOf(r.file.getName()));
        i.putExtra(Intent.EXTRA_TITLE, r.file.getName());
        try {
            startActivityForResult(i, REQ_SAVEAS);
        } catch (Exception e) {
            toast("系统不支持另存为");
        }
    }

    private void confirmDelete(final Rec r) {
        new AlertDialog.Builder(this)
                .setMessage("确定删除「" + r.file.getName() + "」？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (r.file.delete()) {
                            recv.remove(r);
                            buildRecv();
                            toast("已删除");
                        } else {
                            toast("删除失败");
                        }
                    }
                })
                .show();
    }

    // ------------------------------------------------------------ 发现设备
    private void scan() {
        devStatus.setText("正在搜索设备…");
        new Thread(new Runnable() {
            public void run() {
                final List<Net.Dev> list = Net.discover(1400);
                ui.post(new Runnable() {
                    public void run() {
                        devices.clear();
                        devices.addAll(list);
                        if (selected != null) {
                            boolean still = false;
                            for (Net.Dev d : devices) if (d.id.equals(selected.id)) still = true;
                            if (!still) selected = null;
                        }
                        if (selected == null && devices.size() == 1) selected = devices.get(0);
                        buildDevices();
                    }
                });
            }
        }).start();
    }

    private void buildDevices() {
        devBox.removeAllViews();
        devStatus.setText(devices.isEmpty() ? "未发现设备" : "发现 " + devices.size() + " 台设备");
        if (devices.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("请确认对方已打开 LanDrop，且在同一 Wi-Fi / 局域网");
            t.setTextSize(12);
            t.setTextColor(0xFF9AA3AF);
            t.setPadding(0, dp(12), 0, dp(6));
            devBox.addView(t);
            updateSendBtn();
            return;
        }
        for (final Net.Dev d : devices) {
            devBox.addView(buildDevRow(d));
        }
        updateSendBtn();
    }

    private View buildDevRow(final Net.Dev d) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(10), dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        boolean on = selected != null && d.id.equals(selected.id);
        row.setBackgroundResource(on ? R.drawable.bg_dev_on : R.drawable.bg_dev);

        TextView av = new TextView(this);
        av.setText("windows".equals(d.platform) ? "W" : "A");
        av.setTextSize(12);
        av.setTypeface(Typeface.DEFAULT_BOLD);
        av.setTextColor(on ? 0xFF2563EB : 0xFF475569);
        av.setGravity(Gravity.CENTER);
        av.setBackgroundResource(R.drawable.bg_avatar);
        row.addView(av, new LinearLayout.LayoutParams(dp(32), dp(32)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = dp(10);
        row.addView(meta, mlp);

        TextView nm = new TextView(this);
        nm.setText(d.name);
        nm.setTextSize(13);
        nm.setTypeface(Typeface.DEFAULT_BOLD);
        nm.setTextColor(0xFF111827);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(nm);

        TextView ip = new TextView(this);
        ip.setText(d.ip);
        ip.setTextSize(11);
        ip.setTextColor(0xFF6B7280);
        meta.addView(ip);

        TextView tag = new TextView(this);
        tag.setText("windows".equals(d.platform) ? "Windows" : "安卓");
        tag.setTextSize(10.5f);
        tag.setTextColor(on ? 0xFF2563EB : 0xFF6B7280);
        tag.setPadding(dp(7), dp(2), dp(7), dp(2));
        tag.setBackgroundResource(R.drawable.bg_tag);
        row.addView(tag);

        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                selected = d;
                buildDevices();
            }
        });
        return row;
    }

    /** 手动输入 IP:端口 添加设备（广播被路由器屏蔽时可用） */
    private void manualAdd() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setHint("192.168.1.10:39221");
        et.setText("192.168.1.");
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("手动添加设备")
                .setMessage("输入对方设备地址，端口默认 " + Net.HTTP_PORT)
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("连接", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String text = et.getText().toString().trim();
                        if (text.length() == 0) return;
                        String ip = text;
                        int port = Net.HTTP_PORT;
                        if (text.contains(":")) {
                            String[] parts = text.split(":");
                            ip = parts[0].trim();
                            try {
                                port = Integer.parseInt(parts[1].trim());
                            } catch (Exception ignored) {
                            }
                        }
                        final String fip = ip;
                        final int fport = port;
                        final String[] holder = new String[1];
                        new Thread(new Runnable() {
                            public void run() {
                                final Net.Dev d = Net.probe(fip, fport);
                                ui.post(new Runnable() {
                                    public void run() {
                                        if (d == null) {
                                            toast("连接失败，请检查地址与对方是否已开启");
                                            return;
                                        }
                                        boolean exists = false;
                                        for (Net.Dev x : devices) if (x.ip.equals(d.ip) && x.port == d.port) exists = true;
                                        if (!exists) devices.add(d);
                                        selected = d;
                                        buildDevices();
                                        toast("已添加：" + d.name);
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .show();
    }

    // ------------------------------------------------------------ 接收其他应用的分享
    /** 微信 / QQ / 相册 / 文件管理器等“分享 → 发送到其他应用”进来的内容 */
    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;

        List<Uri> uris = new ArrayList<Uri>();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                for (Uri u : list) if (u != null) uris.add(u);
            }
        }

        int added = 0;
        for (Uri u : uris) {
            if (addSharedUri(u)) added++;
        }
        if (uris.isEmpty()) {
            // 少数应用只把 Uri 放在 ClipData 里
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null && addSharedUri(u)) added++;
                }
            }
        }
        if (added == 0) {
            // 纯文本分享：生成一个 txt 再发
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            if (text != null && text.trim().length() > 0) {
                Uri tu = writeSharedText(text, subject);
                if (tu != null && addSharedUri(tu)) added++;
            }
        }
        if (added == 0) {
            toast("分享的内容读取失败，请在对方应用里重新分享一次");
            return;
        }

        if (selected == null && devices.size() == 1) selected = devices.get(0);
        buildQueue();
        buildDevices();
        toast("已加入 " + added + " 个文件，选择设备后点「发送」");
    }

    private boolean addSharedUri(Uri uri) {
        if (uri == null) return false;
        Item it = new Item();
        it.uri = uri;
        readMeta(it);
        if (it.size <= 0) {
            // 部分分享来源不给大小，先落到缓存副本，避免发送时 size 为 0
            Uri cached = copyToCache(uri, it.name);
            if (cached == null) return false;
            it.uri = cached;
            it.size = new File(cached.getPath()).length();
            if (it.size <= 0) return false;
        }
        for (Item q : queue) {
            if (q.name.equals(it.name) && q.size == it.size) return false;
        }
        queue.add(it);
        return true;
    }

    private Uri copyToCache(Uri src, String name) {
        InputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            File dir = new File(getCacheDir(), "shared");
            if (!dir.exists()) dir.mkdirs();
            File target = HttpServer.uniqueFile(dir,
                    HttpServer.sanitize(name == null || name.length() == 0 ? "shared.bin" : name));
            in = getContentResolver().openInputStream(src);
            if (in == null) return null;
            out = new java.io.FileOutputStream(target);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return Uri.fromFile(target);
        } catch (Exception e) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Exception ignored) {
            }
        }
    }

    private Uri writeSharedText(String text, String subject) {
        try {
            File dir = new File(getCacheDir(), "shared");
            if (!dir.exists()) dir.mkdirs();
            String base = subject != null && subject.trim().length() > 0 ? subject.trim() : "分享文本";
            base = HttpServer.sanitize(base);
            if (base.length() > 40) base = base.substring(0, 40);
            String stamp = new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date());
            File f = HttpServer.uniqueFile(dir, base + "_" + stamp + ".txt");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
            try {
                fo.write(text.getBytes("UTF-8"));
                fo.flush();
            } finally {
                fo.close();
            }
            return Uri.fromFile(f);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------ 选文件 & 发送
    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("无法打开文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK) {
            if (res != RESULT_OK || data == null) return;
            List<Uri> uris = new ArrayList<Uri>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            for (Uri u : uris) {
                Item it = new Item();
                it.uri = u;
                readMeta(it);
                boolean dup = false;
                for (Item q : queue) if (q.name.equals(it.name) && q.size == it.size) dup = true;
                if (!dup) queue.add(it);
            }
            buildQueue();
        } else if (req == REQ_SAVEAS) {
            if (res == RESULT_OK && data != null && data.getData() != null && pendingSave != null) {
                final Uri dst = data.getData();
                final File src = pendingSave;
                new Thread(new Runnable() {
                    public void run() {
                        final boolean ok = Save.copyTo(MainActivity.this, src, dst);
                        ui.post(new Runnable() {
                            public void run() {
                                toast(ok ? "已另存为所选位置" : "另存失败");
                            }
                        });
                    }
                }).start();
            }
            pendingSave = null;
        }
    }

    private void readMeta(Item it) {
        String name = null;
        long size = -1;
        ContentResolver cr = getContentResolver();
        Cursor c = null;
        try {
            c = cr.query(it.uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int si = c.getColumnIndex(OpenableColumns.SIZE);
                if (ni >= 0) name = c.getString(ni);
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (TextUtils.isEmpty(name)) {
            // file:// 或其他没有 DISPLAY_NAME 的来源，退回到路径末段
            String last = it.uri.getLastPathSegment();
            if (!TextUtils.isEmpty(last)) name = last;
        }
        if (TextUtils.isEmpty(name)) name = "file_" + System.currentTimeMillis();
        it.name = name;
        it.size = size;
    }

    private void buildQueue() {
        queueBox.removeAllViews();
        long total = 0;
        for (Item it : queue) total += Math.max(it.size, 0);
        queueSize.setText(queue.isEmpty() ? "" : (queue.size() + " 个 · " + fmtSize(total)));
        for (int i = 0; i < queue.size(); i++) {
            final int idx = i;
            final Item it = queue.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_row);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));

            TextView nm = new TextView(this);
            nm.setText(it.name);
            nm.setTextSize(12.5f);
            nm.setTextColor(0xFF111827);
            nm.setSingleLine(true);
            nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(nm, lp);

            TextView sz = new TextView(this);
            sz.setText(it.size < 0 ? "" : fmtSize(it.size));
            sz.setTextSize(11);
            sz.setTextColor(0xFF6B7280);
            sz.setPadding(dp(8), 0, dp(6), 0);
            row.addView(sz);

            TextView x = new TextView(this);
            x.setText("✕");
            x.setTextSize(12);
            x.setTextColor(0xFF9AA3AF);
            x.setPadding(dp(6), dp(2), dp(2), dp(2));
            x.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (sending) return;
                    queue.remove(idx);
                    buildQueue();
                }
            });
            row.addView(x);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            queueBox.addView(row, rlp);
        }
        updateSendBtn();
    }

    private void updateSendBtn() {
        btnSend.setEnabled(!sending && selected != null && !queue.isEmpty());
    }

    private void sendAll() {
        if (sending || selected == null || queue.isEmpty()) return;
        final Net.Dev target = selected;
        final List<Item> items = new ArrayList<Item>(queue);
        queue.clear();
        buildQueue();
        sending = true;
        updateSendBtn();
        prog.setVisibility(View.VISIBLE);
        progText.setVisibility(View.VISIBLE);
        prog.setProgress(0);

        new Thread(new Runnable() {
            public void run() {
                long totalBytes = 0;
                for (Item it : items) totalBytes += Math.max(it.size, 0);
                final long totalAll = totalBytes;
                long doneBytes = 0;
                int okCount = 0, failCount = 0;
                final StringBuilder errs = new StringBuilder();

                for (int i = 0; i < items.size(); i++) {
                    final Item it = items.get(i);
                    final int index = i;
                    final long base = doneBytes;
                    final String prefix = items.size() > 1 ? "(" + (i + 1) + "/" + items.size() + ") " : "";
                    ui.post(new Runnable() {
                        public void run() {
                            progText.setText(prefix + "正在发送 " + it.name);
                        }
                    });
                    InputStream in = null;
                    try {
                        in = getContentResolver().openInputStream(it.uri);
                        if (in == null) throw new Exception("无法读取文件");
                        long size = it.size;
                        if (size < 0) size = 0;
                        Net.upload(target.ip, target.port, it.name, size, in,
                                new Net.Progress() {
                                    public void onProgress(long sent, long total) {
                                        final int pct = total > 0
                                                ? (int) Math.min(100, (base + sent) * 100 / Math.max(1, totalAll))
                                                : 0;
                                        final long fSent = sent, fTotal = total;
                                        ui.post(new Runnable() {
                                            public void run() {
                                                prog.setProgress(pct);
                                                if (fTotal > 0) {
                                                    progText.setText(prefix + it.name + "  "
                                                            + (fSent * 100 / fTotal) + "% · "
                                                            + fmtSize(fSent) + " / " + fmtSize(fTotal));
                                                }
                                            }
                                        });
                                    }
                                });
                        doneBytes += Math.max(it.size, 0);
                        okCount++;
                    } catch (Exception e) {
                        failCount++;
                        if (errs.length() < 200) errs.append(it.name).append("：").append(e.getMessage()).append("\n");
                    } finally {
                        try {
                            if (in != null) in.close();
                        } catch (Exception ignored) {
                        }
                    }
                }

                final int okf = okCount, failf = failCount;
                ui.post(new Runnable() {
                    public void run() {
                        sending = false;
                        updateSendBtn();
                        prog.setProgress(100);
                        if (failf == 0) {
                            progText.setText("发送完成");
                            toast("已发送 " + okf + " 个文件到「" + target.name + "」");
                        } else {
                            progText.setText("完成 " + okf + " 个，失败 " + failf + " 个");
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("部分文件发送失败")
                                    .setMessage(errs.toString())
                                    .setPositiveButton("知道了", null)
                                    .show();
                        }
                        ui.postDelayed(new Runnable() {
                            public void run() {
                                prog.setVisibility(View.GONE);
                                progText.setVisibility(View.GONE);
                                prog.setProgress(0);
                            }
                        }, 2500);
                    }
                });
            }
        }, "landrop-send").start();
    }
}
