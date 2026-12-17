package vn.sysinfo.monitor;

import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Callable;

/**
 * Thread nen: tu do tim PC (qua bang ARP + quet subnet USB tethering, bang GET /api/stats),
 * sau do giu 1 ket noi WebSocket ws://PC:8082/ws, server tu day JSON xuong moi giay.
 * Service ban cu khong co /ws -> quay ve GET /api/stats moi giay.
 */
public class Poller extends Thread {

    public interface Listener {
        void onData(JSONObject data, String host);
        void onStatus(String msg, boolean online);
        void onHostFound(String host);
        /** Service bao PC dang tat may (frame dong WebSocket, ly do "poweroff"). */
        void onPowerOff(String host);
    }

    private static final long INTERVAL_MS = 1000;
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC11B65";
    private static final int MAX_MSG = 1 << 20;
    private static final SecureRandom RNG = new SecureRandom();

    private final String manualHost;
    private final String lastHost;
    private final int port;
    private final Listener cb;
    private volatile boolean running = true;
    private volatile Socket ws;
    private int fails;

    public Poller(String manualHost, String lastHost, int port, Listener cb) {
        super("poller");
        this.manualHost = manualHost == null ? "" : manualHost;
        this.lastHost = lastHost == null ? "" : lastHost;
        this.port = port;
        this.cb = cb;
        setDaemon(true);
    }

    public void shutdown() {
        running = false;
        interrupt();
        Socket s = ws;               // dang doc WebSocket: dong socket de thread thoat ngay
        if (s != null) try { s.close(); } catch (Exception ignored) { }
    }

    @Override
    public void run() {
        boolean auto = manualHost.length() == 0;
        String host = auto ? null : manualHost;
        boolean useWs = true;
        long noWsAt = 0;
        fails = 0;
        while (running) {
            if (!useWs && System.currentTimeMillis() - noWsAt > 60000) useWs = true;  // service da nang cap?
            if (host == null) {
                cb.onStatus("Đang tìm máy tính qua USB...", false);
                host = discover();
                if (!running) break;
                if (host == null) {
                    cb.onStatus("Không tìm thấy PC. Kiểm tra cáp USB và service trên Ubuntu. (Nhấn giữ để nhập IP)", false);
                    sleepQuiet(3000);
                    continue;
                }
                cb.onHostFound(host);
            }
            if (useWs) {
                try {
                    stream(host);              // chi tra ve khi mat ket noi
                } catch (NoWebSocket e) {
                    useWs = false;             // service ban cu: goi HTTP moi giay
                    noWsAt = System.currentTimeMillis();
                    continue;
                } catch (Exception ignored) {
                }
                if (!running) break;
                fails++;
                cb.onStatus("Mất kết nối tới " + host + ":" + port, false);
                if (auto && fails >= 3) {
                    host = null;
                    fails = 0;
                }
                sleepQuiet(1000);
                continue;
            }
            long t0 = System.currentTimeMillis();
            try {
                String body = httpGet("http://" + host + ":" + port + "/api/stats", 2500, 3000);
                JSONObject o = new JSONObject(body);
                fails = 0;
                cb.onData(o, host);
            } catch (Exception e) {
                fails++;
                cb.onStatus("Mất kết nối tới " + host + ":" + port, false);
                if (auto && fails >= 3) {
                    host = null;   // quay lai do tim (IP co the da doi khi cam lai cap)
                    fails = 0;
                }
            }
            long wait = INTERVAL_MS - (System.currentTimeMillis() - t0);
            if (wait > 0) sleepQuiet(wait);
        }
    }

    private void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    // ------------------------------------------------------------ WebSocket

    /** Server khong nang cap len WebSocket (vd service ban cu tra 404). */
    private static class NoWebSocket extends Exception {
        NoWebSocket(String m) { super(m); }
    }

    /** Giu ket noi ws://host:port/ws va nhan JSON server day xuong. Tra ve / nem loi khi mat ket noi. */
    private void stream(String host) throws Exception {
        Socket s = new Socket();
        ws = s;
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), 2500);
            s.setSoTimeout(5000);        // server day moi giay; im lang 5 giay = mat ket noi
            if (!running) return;

            byte[] nonce = new byte[16];
            RNG.nextBytes(nonce);
            String key = Base64.encodeToString(nonce, Base64.NO_WRAP);
            OutputStream out = s.getOutputStream();
            out.write(("GET /ws HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n"
                    + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n")
                    .getBytes("US-ASCII"));
            out.flush();

            InputStream in = new BufferedInputStream(s.getInputStream());
            String status = readLine(in);
            String accept = "";
            for (String h; (h = readLine(in)).length() > 0; ) {
                int c = h.indexOf(':');
                if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("Sec-WebSocket-Accept"))
                    accept = h.substring(c + 1).trim();
            }
            if (!status.contains(" 101 ")) throw new NoWebSocket(status);
            String expect = Base64.encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + WS_GUID).getBytes("US-ASCII")), Base64.NO_WRAP);
            if (!expect.equals(accept)) throw new NoWebSocket("Sec-WebSocket-Accept sai");

            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            while (running) {
                int b0 = readByte(in), b1 = readByte(in);
                int op = b0 & 0x0F;
                long n = b1 & 0x7F;
                if (n == 126) {
                    n = (readByte(in) << 8) | readByte(in);
                } else if (n == 127) {
                    n = 0;
                    for (int i = 0; i < 8; i++) n = (n << 8) | readByte(in);
                }
                if (n < 0 || msg.size() + n > MAX_MSG) throw new Exception("frame qua lon");
                byte[] mask = null;
                if ((b1 & 0x80) != 0) {
                    mask = new byte[4];
                    readFully(in, mask);
                }
                byte[] data = new byte[(int) n];
                readFully(in, data);
                if (mask != null) for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];

                if (op == 0x8) {                                         // server dong
                    String why = data.length > 2 ? new String(data, 2, data.length - 2, "UTF-8") : "";
                    if ("poweroff".equals(why)) cb.onPowerOff(host);     // PC dang tat may
                    return;
                }
                if (op == 0x9) { sendFrame(out, 0xA, data); continue; }  // ping -> pong
                if (op != 0x1 && op != 0x0) continue;                    // chi nhan text
                msg.write(data, 0, data.length);
                if ((b0 & 0x80) == 0) continue;                          // con frame tiep theo
                JSONObject o = new JSONObject(msg.toString("UTF-8"));
                msg.reset();
                fails = 0;
                cb.onData(o, host);
            }
        } finally {
            ws = null;
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    /** Frame tu client bat buoc co mask. */
    private static void sendFrame(OutputStream out, int op, byte[] data) throws Exception {
        if (data.length > 125) return;
        byte[] f = new byte[6 + data.length];
        f[0] = (byte) (0x80 | op);
        f[1] = (byte) (0x80 | data.length);
        byte[] mask = new byte[4];
        RNG.nextBytes(mask);
        System.arraycopy(mask, 0, f, 2, 4);
        for (int i = 0; i < data.length; i++) f[6 + i] = (byte) (data[i] ^ mask[i & 3]);
        out.write(f);
        out.flush();
    }

    private static int readByte(InputStream in) throws Exception {
        int b = in.read();
        if (b < 0) throw new EOFException();
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws Exception {
        for (int off = 0; off < buf.length; ) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int b; (b = readByte(in)) != '\n'; ) {
            if (b != '\r') sb.append((char) b);
            if (sb.length() > 8192) throw new Exception("header qua dai");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ HTTP

    static String httpGet(String url, int connectTimeout, int readTimeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(connectTimeout);
        c.setReadTimeout(readTimeout);
        c.setUseCaches(false);
        c.setRequestProperty("Connection", "close"); // tranh loi keep-alive tren Android 4
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            return readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    /** POST khong co body (vd /api/weather/refresh). */
    static String httpPost(String url, int connectTimeout, int readTimeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(connectTimeout);
        c.setReadTimeout(readTimeout);
        c.setUseCaches(false);
        c.setRequestProperty("Connection", "close");
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(0);
        try {
            c.getOutputStream().close();
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            return readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    private boolean probe(String ip, int timeout) {
        return isServer(ip, port, timeout);
    }

    /** ip:port co phai service sysinfo dang chay khong (OfflineWatch cung dung). */
    static boolean isServer(String ip, int port, int timeout) {
        try {
            String b = httpGet("http://" + ip + ":" + port + "/api/stats", timeout, timeout * 2);
            return b.contains("\"cpu_cores\"");   // service sysinfo (khong con tra hostname)
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------ Do tim PC

    private String discover() {
        // 1) IP lan truoc + cac may trong bang ARP cua dien thoai
        Set<String> cand = new LinkedHashSet<String>();
        if (lastHost.length() > 0) cand.add(lastHost);
        cand.addAll(arpHosts());
        for (String ip : cand) {
            if (!running) return null;
            if (probe(ip, 700)) return ip;
        }
        // 2) Quet toan bo /24 cua interface USB tethering (rndis0/usb0)
        for (String[] iface : localSubnets()) {
            if (!running) return null;
            cb.onStatus("Đang quét " + iface[0] + " (" + iface[1] + ".x)...", false);
            String r = scanSubnet(iface[1], iface[2]);
            if (r != null) return r;
        }
        return null;
    }

    /** Doc /proc/net/arp (doc duoc khong can root tren Android 4). */
    static List<String> arpHosts() {
        List<String> usb = new ArrayList<String>();
        List<String> other = new ArrayList<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/net/arp"));
            String line = r.readLine(); // header
            while ((line = r.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length < 6) continue;
                if ("0x0".equals(p[2]) || "00:00:00:00:00:00".equals(p[3])) continue;
                if (isUsbIface(p[5])) usb.add(p[0]);
                else other.add(p[0]);
            }
        } catch (Exception ignored) {
        } finally {
            try { if (r != null) r.close(); } catch (Exception ignored) { }
        }
        usb.addAll(other);
        return usb;
    }

    static boolean isUsbIface(String name) {
        String n = name.toLowerCase();
        return n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm");
    }

    /** Tra ve {ten interface, "a.b.c", ip cua dien thoai}; interface USB uu tien len dau. */
    private static List<String[]> localSubnets() {
        List<String[]> usb = new ArrayList<String[]>();
        List<String[]> other = new ArrayList<String[]>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            if (en == null) return usb;
            for (NetworkInterface ni : Collections.list(en)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    String ip = a.getHostAddress();
                    String prefix = ip.substring(0, ip.lastIndexOf('.'));
                    String[] item = new String[]{ni.getName(), prefix, ip};
                    if (isUsbIface(ni.getName())) usb.add(item);
                    else if (ni.getName().startsWith("wlan") || ni.getName().startsWith("eth")) other.add(item);
                }
            }
        } catch (Exception ignored) {
        }
        usb.addAll(other); // cung quet Wi-Fi neu PC va dien thoai chung mang
        return usb;
    }

    private String scanSubnet(String prefix, String self) {
        ExecutorService pool = Executors.newFixedThreadPool(32);
        ExecutorCompletionService<String> ecs = new ExecutorCompletionService<String>(pool);
        int submitted = 0;
        for (int i = 1; i < 255; i++) {
            final String ip = prefix + "." + i;
            if (ip.equals(self)) continue;
            ecs.submit(new Callable<String>() {
                @Override
                public String call() {
                    return probe(ip, 500) ? ip : null;
                }
            });
            submitted++;
        }
        String found = null;
        try {
            for (int i = 0; i < submitted && found == null && running; i++) {
                Future<String> f = ecs.take();
                found = f.get();
            }
        } catch (Exception ignored) {
        } finally {
            pool.shutdownNow();
            try { pool.awaitTermination(1, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        }
        return found;
    }
}
