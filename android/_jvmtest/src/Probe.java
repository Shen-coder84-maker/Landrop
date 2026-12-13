import java.net.*;
import java.util.*;
public class Probe {
    public static void main(String[] a) throws Exception {
        DatagramSocket s = new DatagramSocket();
        s.setBroadcast(true);
        s.setSoTimeout(600);
        byte[] m = "LANDROP_SCAN:1".getBytes("UTF-8");
        String[] tg = {"255.255.255.255", "239.255.42.99", "192.168.3.255"};
        for (String t : tg) {
            try { s.send(new DatagramPacket(m, m.length, InetAddress.getByName(t), 39222)); System.out.println("sent " + t); }
            catch (Exception e) { System.out.println("send fail " + t + " -> " + e); }
        }
        byte[] b = new byte[2048];
        for (int i = 0; i < 4; i++) {
            try {
                DatagramPacket p = new DatagramPacket(b, b.length);
                s.receive(p);
                System.out.println("reply from " + p.getAddress() + ":" + p.getPort() + " -> " + new String(p.getData(), 0, p.getLength(), "UTF-8"));
            } catch (SocketTimeoutException e) { System.out.println("timeout"); }
        }
        // 网卡广播地址
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback()) continue;
            for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                if (ia.getBroadcast() != null) System.out.println("iface " + ni.getName() + " bcast " + ia.getBroadcast());
            }
        }
    }
}
