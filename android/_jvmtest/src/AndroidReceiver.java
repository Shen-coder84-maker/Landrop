import com.landrop.app.HttpServer;
import java.io.File;

/** 常驻的"安卓端"接收服务，用于与 Windows 端做真实互传 */
public class AndroidReceiver {
    public static void main(String[] a) throws Exception {
        File dir = new File(a.length > 0 ? a[0] : "_recv_cross");
        if (!dir.exists()) dir.mkdirs();
        HttpServer s = new HttpServer(dir, "JVM-ANDROID");
        s.setListener(new HttpServer.Listener() {
            public void onReceived(File f, String from, long size) {
                System.out.println("RECV " + f.getName() + " from=" + from + " size=" + size);
            }
        });
        System.out.println("ready=" + s.start(39321));
        Thread.sleep(120000);
    }
}
