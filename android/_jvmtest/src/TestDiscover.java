import com.landrop.app.Net;
import java.util.List;

/** 桌面 JVM 上验证安卓端 UDP 发现逻辑，与 Windows 端实例互通 */
public class TestDiscover {
    public static void main(String[] a) {
        System.out.println("本机IP: " + Net.localIp());
        List<Net.Dev> ds = Net.discover(1600);
        for (Net.Dev d : ds) System.out.println("发现: " + d.name + " | " + d.platform + " | " + d.ip + ":" + d.port + " | " + d.id);
        System.out.println(ds.isEmpty() ? "FAIL 未发现任何设备" : "PASS 发现 " + ds.size() + " 台");
    }
}
