import com.landrop.app.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/** 在桌面 JVM 上验证安卓端内嵌 HTTP 接收服务的协议实现 */
public class TestServer {

    static final List<String> received = new ArrayList<String>();
    static final List<Long> sizes = new ArrayList<Long>();

    public static void main(String[] args) throws Exception {
        File dir = new File("_recv_jvm");
        if (!dir.exists()) dir.mkdirs();
        for (File f : dir.listFiles()) f.delete();

        final HttpServer srv = new HttpServer(dir, "JVM-PHONE");
        srv.setListener(new HttpServer.Listener() {
            public void onReceived(File f, String from, long size) {
                synchronized (received) {
                    received.add(f.getName() + "|" + from + "|" + size);
                }
            }
        });
        if (!srv.start(39311)) {
            System.out.println("FAIL 服务无法绑定端口");
            System.exit(1);
        }
        System.out.println("[ok] server started on " + srv.getPort());

        List<String> fails = new ArrayList<String>();

        // 1) info
        String info = get("http://127.0.0.1:39311/api/info");
        System.out.println("[ok] info -> " + info);
        if (!info.contains("\"app\":\"LanDrop\"")) fails.add("info 返回异常: " + info);

        // 2) 上传 4MB 随机文件，校验字节一致
        byte[] data = new byte[4 * 1024 * 1024 + 777];
        new Random(42).nextBytes(data);
        long t0 = System.currentTimeMillis();
        String resp = upload(39311, "测试 大文件.bin", data);
        long dt = System.currentTimeMillis() - t0;
        System.out.println("[ok] upload -> " + resp + "  " + dt + "ms  "
                + (data.length / 1024.0 / 1024.0 / (dt / 1000.0)) + " MB/s");
        if (!resp.contains("\"ok\":true")) fails.add("上传响应异常: " + resp);
        File got = new File(dir, "测试 大文件.bin");
        if (!got.isFile()) {
            fails.add("文件未落盘（名称可能被清洗）: " + listNames(dir));
        } else {
            byte[] back = java.nio.file.Files.readAllBytes(got.toPath());
            if (back.length != data.length) fails.add("长度不一致 " + back.length + " vs " + data.length);
            else {
                for (int i = 0; i < back.length; i++) {
                    if (back[i] != data[i]) {
                        fails.add("内容在第 " + i + " 字节不一致");
                        break;
                    }
                }
            }
        }

        // 3) 同名文件自动改名
        upload(39311, "测试 大文件.bin", new byte[]{1, 2, 3});
        String names = listNames(dir);
        System.out.println("[ok] dir -> " + names);
        if (!names.contains("(1)")) fails.add("重名未自动改名: " + names);

        // 4) 非法文件名清洗（路径穿越）
        upload(39311, "../../evil.txt", "abc".getBytes("UTF-8"));
        System.out.println("[ok] 路径穿越后 dir -> " + listNames(dir));
        if (new File(dir.getParentFile(), "evil.txt").exists()) fails.add("存在路径穿越风险");

        // 5) 并发上传
        final AtomicInteger ok = new AtomicInteger();
        List<Thread> ts = new ArrayList<Thread>();
        for (int i = 0; i < 6; i++) {
            final int idx = i;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        upload(39311, "并发_" + idx + ".dat", new byte[256 * 1024]);
                        ok.incrementAndGet();
                    } catch (Exception e) {
                        System.out.println("并发失败 " + idx + ": " + e);
                    }
                }
            });
            ts.add(t);
            t.start();
        }
        for (Thread t : ts) t.join();
        System.out.println("[ok] 并发成功 " + ok.get() + "/6");
        if (ok.get() != 6) fails.add("并发上传失败 " + ok.get() + "/6");

        // 6) listener 回调
        System.out.println("[ok] listener events " + received.size() + " -> " + received.get(received.size() - 1));

        // 7) 404
        try {
            get("http://127.0.0.1:39311/nope");
            fails.add("404 未返回错误码");
        } catch (Exception e) {
            System.out.println("[ok] 404 -> " + e.getMessage());
        }

        srv.stop();
        System.out.println("\n==== RESULT: " + (fails.isEmpty() ? "PASS" : "FAIL"));
        for (String f : fails) System.out.println("  - " + f);
        System.exit(fails.isEmpty() ? 0 : 1);
    }

    static String listNames(File dir) {
        StringBuilder sb = new StringBuilder();
        for (File f : dir.listFiles()) sb.append(f.getName()).append(" ");
        return sb.toString().trim();
    }

    static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(10000);
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = new String(readAll(in), "UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code + " " + body);
        return body;
    }

    /** 与 Net.upload 相同的实现方式 */
    static String upload(int port, String name, byte[] data) throws Exception {
        String q = URLEncoder.encode(name, "UTF-8");
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/api/upload?name=" + q).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(8000);
        c.setReadTimeout(60000);
        c.setFixedLengthStreamingMode(data.length);
        c.setRequestProperty("Content-Type", "application/octet-stream");
        c.setRequestProperty("Connection", "close");
        c.setRequestProperty("X-From", URLEncoder.encode("Windows 电脑", "UTF-8"));
        OutputStream os = c.getOutputStream();
        os.write(data);
        os.flush();
        os.close();
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = new String(readAll(in), "UTF-8");
        c.disconnect();
        if (code != 200) throw new Exception("HTTP " + code + " " + body);
        return body;
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }
}
