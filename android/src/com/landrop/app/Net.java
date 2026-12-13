package com.landrop.app;

import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 局域网发现 + 发送 */
public class Net {
    public static final int HTTP_PORT = 39221;
    public static final int UDP_PORT = 39222;
    public static final int PROTO = 1;
    static final String TAG = "LanDrop-Net";

    public static class Dev {
        public String id = "";
        public String name = "";
        public String platform = "android";
        public String ip = "";
        public int port = HTTP_PORT;

        @Override
        public String toString() {
            return name + "@" + ip + ":" + port;
        }
    }

    public interface Progress {
        void onProgress(long sent, long total);
    }

    private static DatagramSocket responder;

    /** 本机设备标识，与 responder 上报的一致 */
    public static String selfId() {
        return "android-" + android.os.Build.MODEL + "-" + localIp();
    }

    public static String localIp() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip.startsWith("192.168.") || ip.startsWith("10.")) return ip;
                    if (fallback == null) fallback = ip;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "localIp", e);
        }
        return fallback == null ? "127.0.0.1" : fallback;
    }

    /** 响应其他端的搜索请求 */
    public static void startResponder(final String devName) {
        if (responder != null) return;
        try {
            DatagramSocket ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.bind(new InetSocketAddress(UDP_PORT));
            ds.setBroadcast(true);
            responder = ds;
        } catch (Exception e) {
            Log.w(TAG, "responder bind failed: " + e);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[1024];
                while (responder != null && !responder.isClosed()) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        responder.receive(p);
                        String s = new String(p.getData(), 0, p.getLength(), "UTF-8");
                        if (!s.startsWith("LANDROP_SCAN")) continue;
                        JSONObject o = new JSONObject();
                        o.put("type", "landrop");
                        o.put("app", "LanDrop");
                        o.put("proto", PROTO);
                        o.put("id", selfId());
                        o.put("name", devName);
                        o.put("platform", "android");
                        o.put("port", HTTP_PORT);
                        o.put("ip", localIp());
                        byte[] out = o.toString().getBytes("UTF-8");
                        responder.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
                    } catch (SocketTimeoutException e) {
                        // ignore
                    } catch (Exception e) {
                        if (responder == null || responder.isClosed()) break;
                        Log.w(TAG, "responder loop", e);
                        break;
                    }
                }
            }
        }, "landrop-responder").start();
    }

    public static void stopResponder() {
        try {
            if (responder != null) responder.close();
        } catch (Exception ignored) {
        }
        responder = null;
    }

    /** 广播搜索，返回发现的设备（不含自己） */
    public static List<Dev> discover(int timeoutMs) {
        Map<String, Dev> map = new LinkedHashMap<String, Dev>();
        String me = localIp();
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            s.setBroadcast(true);
            s.setSoTimeout(150);
            byte[] msg = ("LANDROP_SCAN:" + PROTO).getBytes("UTF-8");
            Set<String> targets = new LinkedHashSet<String>();
            targets.add("255.255.255.255");
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null) targets.add(b.getHostAddress());
                }
            }
            for (String t : targets) {
                for (int i = 0; i < 2; i++) {
                    try {
                        s.send(new DatagramPacket(msg, msg.length, InetAddress.getByName(t), UDP_PORT));
                    } catch (Exception ignored) {
                    }
                }
            }
            long end = System.currentTimeMillis() + timeoutMs;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                String json = new String(p.getData(), 0, p.getLength(), "UTF-8");
                try {
                    JSONObject o = new JSONObject(json);
                    if (!"landrop".equals(o.optString("type"))) continue;
                    Dev d = new Dev();
                    d.ip = p.getAddress().getHostAddress();
                    d.name = o.optString("name", d.ip);
                    d.platform = o.optString("platform", "android");
                    d.port = o.optInt("port", HTTP_PORT);
                    d.id = o.optString("id", d.ip);
                    // 过滤自己：设备 id 相同（自身回应）或同 IP 同端口
                    if (d.id.equals(selfId()) || (d.ip.equals(me) && d.port == HTTP_PORT)) continue;
                    map.put(d.id + "@" + d.ip, d);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "discover", e);
        } finally {
            if (s != null) s.close();
        }
        return new ArrayList<Dev>(map.values());
    }

    /** 手动输入地址时探测设备信息 */
    public static Dev probe(String ip, int port) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(
                    String.format(Locale.US, "http://%s:%d/api/info", ip, port)).openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(2500);
            String body = readAll(c.getInputStream());
            JSONObject o = new JSONObject(body);
            Dev d = new Dev();
            d.ip = ip;
            d.port = port;
            d.name = o.optString("name", ip);
            d.platform = o.optString("platform", "windows");
            d.id = o.optString("id", ip);
            c.disconnect();
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** 把 in 的 size 字节流式 POST 到目标 /api/upload */
    public static String selfName = "";

    public static void upload(String ip, int port, String name, long size,
                              InputStream in, Progress cb) throws IOException {
        if (size <= 0) throw new IOException("无法获取文件大小");
        HttpURLConnection c = null;
        try {
            String q = URLEncoder.encode(name, "UTF-8");
            URL url = new URL(String.format(Locale.US, "http://%s:%d/api/upload?name=%s", ip, port, q));
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(120000);
            c.setFixedLengthStreamingMode(size);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            if (selfName != null && selfName.length() > 0) {
                c.setRequestProperty("X-From", URLEncoder.encode(selfName, "UTF-8"));
            }
            c.setRequestProperty("Connection", "close");
            OutputStream os = c.getOutputStream();
            byte[] buf = new byte[65536];
            long sent = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                sent += n;
                if (cb != null) cb.onProgress(sent, size);
            }
            os.flush();
            os.close();
            int code = c.getResponseCode();
            if (code != 200) {
                String body = readAll(c.getErrorStream());
                throw new IOException("对方返回 " + code + (body.isEmpty() ? "" : (" " + body)));
            }
            readAll(c.getInputStream());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[2048];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }
}
