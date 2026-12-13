package com.landrop.app;

import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** 手机端内嵌的极简 HTTP 接收服务 */
public class HttpServer {
    private static final String TAG = "LanDrop-Server";
    private ServerSocket ss;
    private volatile boolean running;
    private final File dir;
    private final String devName;
    private Listener listener;
    private int port;

    public interface Listener {
        void onReceived(File f, String from, long size);
    }

    public HttpServer(File dir, String devName) {
        this.dir = dir;
        this.devName = devName;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public int getPort() {
        return port;
    }

    public boolean start(int wantedPort) {
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(wantedPort), 32);
            ss = s;
            port = wantedPort;
            running = true;
        } catch (IOException e) {
            Log.w(TAG, "bind " + wantedPort + " failed: " + e);
            return false;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket c = ss.accept();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handle(c);
                            }
                        }, "landrop-conn").start();
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        }, "landrop-server").start();
        return true;
    }

    public void stop() {
        running = false;
        try {
            if (ss != null) ss.close();
        } catch (IOException ignored) {
        }
    }

    private void handle(Socket c) {
        InputStream is = null;
        OutputStream os = null;
        try {
            c.setSoTimeout(60000);
            is = new BufferedInputStream(c.getInputStream(), 65536);
            os = c.getOutputStream();
            String line = readLine(is);
            if (line == null) return;
            String[] parts = line.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String path = parts.length > 1 ? parts[1] : "/";
            long len = -1;
            String from = "";

            String h;
            while ((h = readLine(is)) != null && h.length() > 0) {
                int i = h.indexOf(':');
                if (i <= 0) continue;
                String k = h.substring(0, i).trim().toLowerCase();
                String v = h.substring(i + 1).trim();
                if ("content-length".equals(k)) {
                    try {
                        len = Long.parseLong(v);
                    } catch (NumberFormatException ignored) {
                    }
                } else if ("x-from".equals(k)) {
                    from = Net.urlDecode(v);
                }
            }

            if ("GET".equals(method) && path.startsWith("/api/info")) {
                JSONObject o = new JSONObject();
                o.put("app", "LanDrop");
                o.put("id", "android-" + android.os.Build.MODEL + "-" + Net.localIp());
                o.put("name", devName);
                o.put("platform", "android");
                o.put("proto", Net.PROTO);
                respond(os, 200, o.toString());
                return;
            }

            if ("POST".equals(method) && path.startsWith("/api/upload")) {
                if (len <= 0) {
                    respond(os, 400, "{\"ok\":false,\"error\":\"缺少 Content-Length\"}");
                    return;
                }
                String q = path.indexOf('?') >= 0 ? path.substring(path.indexOf('?') + 1) : "";
                String name = Net.urlDecode(param(q, "name"));
                File target = uniqueFile(dir, sanitize(name));
                File tmp = new File(dir, target.getName() + ".part");
                long got = 0;
                FileOutputStream fos = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[65536];
                    while (got < len) {
                        int n = is.read(buf, 0, (int) Math.min(buf.length, len - got));
                        if (n < 0) break;
                        fos.write(buf, 0, n);
                        got += n;
                    }
                    fos.flush();
                } finally {
                    try {
                        fos.close();
                    } catch (IOException ignored) {
                    }
                }
                if (got != len) {
                    tmp.delete();
                    respond(os, 500, "{\"ok\":false,\"error\":\"接收不完整\"}");
                    return;
                }
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                    respond(os, 500, "{\"ok\":false,\"error\":\"写入失败\"}");
                    return;
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("saved", target.getName());
                o.put("size", got);
                respond(os, 200, o.toString());
                if (listener != null) {
                    listener.onReceived(target, from.isEmpty() ? "其他设备" : from, got);
                }
                return;
            }

            respond(os, 404, "{\"ok\":false,\"error\":\"not found\"}");
        } catch (Exception e) {
            Log.w(TAG, "handle: " + e);
        } finally {
            try {
                if (os != null) os.flush();
            } catch (Exception ignored) {
            }
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void respond(OutputStream os, int code, String body) throws IOException {
        byte[] b = body.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "Error") + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        os.write(head.getBytes("UTF-8"));
        os.write(b);
        os.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') bo.write(c);
            if (bo.size() > 8192) break;
        }
        if (c < 0 && bo.size() == 0) return null;
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String param(String query, String key) {
        if (query == null) return "";
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(key)) return kv.substring(i + 1);
        }
        return "";
    }

    static String sanitize(String name) {
        if (name == null || name.length() == 0) return "file_" + System.currentTimeMillis();
        name = name.replace('\\', '/');
        int p = name.lastIndexOf('/');
        if (p >= 0) name = name.substring(p + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch < 32 || ch == '<' || ch == '>' || ch == ':' || ch == '"' || ch == '|' || ch == '?' || ch == '*') {
                sb.append('_');
            } else {
                sb.append(ch);
            }
        }
        String out = sb.toString().trim();
        if (out.length() == 0) out = "file_" + System.currentTimeMillis();
        if (out.length() > 120) {
            String ext = "";
            int dot = out.lastIndexOf('.');
            if (dot > 0 && out.length() - dot <= 10) ext = out.substring(dot);
            out = out.substring(0, Math.min(120, out.length() - ext.length())) + ext;
        }
        return out;
    }

    static File uniqueFile(File dir, String name) {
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
        return new File(dir, base + "_" + System.currentTimeMillis() + ext);
    }
}
