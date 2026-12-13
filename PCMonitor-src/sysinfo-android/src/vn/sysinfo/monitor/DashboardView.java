package vn.sysinfo.monitor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ve toan bo dashboard bang Canvas (khong can thu vien ngoai, muot tren may yeu).
 * Doc: CPU + RAM | GPU | Mang | Thoi tiet (kem gio, ngay)
 * Ngang: CPU + RAM + GPU | Mang + Thoi tiet (kem gio, ngay)
 */
public class DashboardView extends View {

    // Mau (giong ban web)
    static final int C_BG = 0xFF0E1116;
    static final int C_CARD = 0xFF161B22;
    static final int C_TRACK = 0xFF21262D;
    static final int C_TEXT = 0xFFD8DEE9;
    static final int C_WHITE = 0xFFFFFFFF;
    static final int C_MUTED = 0xFF8B949E;
    static final int C_BLUE = 0xFF58A6FF;
    static final int C_GREEN = 0xFF7EE787;
    static final int C_PURPLE = 0xFFBC8CFF;
    static final int C_ORANGE = 0xFFFFA657;  // mang: nhan (↓)
    static final int C_CYAN = 0xFF39C5CF;    // mang: gui (↑)
    static final int C_WARN = 0xFFD29922;
    static final int C_CRIT = 0xFFF85149;
    static final int C_LINE = 0xFF30363D;   // duong ke phan cach

    private static final int HIST = 90;

    // Loai the
    private static final int CPU = 1, RAM = 2, GPU = 3, NET = 4, WEATHER = 5;

    private final float dp;
    private final Paint pCard = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final Path path = new Path();

    private JSONObject data;
    private String host;
    private String status = "Đang khởi động...";
    private boolean online;
    private long lastOk;

    private final float[] cpuHist = new float[HIST];
    private final float[] ramHist = new float[HIST];
    private final float[] gpuHist = new float[HIST];
    private final float[] rxHist = new float[HIST];   // byte/s, tong cac card mang
    private final float[] txHist = new float[HIST];
    private int histCount, histPos;
    private int layoutSig = -1;

    /** Nut lam moi thoi tiet (dong "Do am · Gio" cua the thoi tiet). */
    public interface OnRefreshWeather {
        void onRefreshWeather();
    }

    private OnRefreshWeather onRefresh;
    private final RectF refreshHit = new RectF();   // vung bam (rong hon bieu tuong)
    private boolean refreshPressed, refreshDown;
    private boolean weatherBusy;
    private long busySince;

    public DashboardView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        pCard.setColor(C_CARD);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeWidth(1.5f * dp);
        pLine.setStrokeJoin(Paint.Join.ROUND);
        setLongClickable(true);
    }

    // ================================================================ du lieu

    public String getHost() {
        return host;
    }

    public void reset() {
        data = null;
        host = null;
        histCount = 0;
        histPos = 0;
        online = false;
        status = "Đang kết nối...";
        requestLayout();
        invalidate();
    }

    public void setData(JSONObject d, String h) {
        data = d;
        host = h;
        online = true;
        lastOk = System.currentTimeMillis();
        JSONObject mem = d.optJSONObject("mem");
        JSONArray gpus = d.optJSONArray("gpus");
        cpuHist[histPos] = (float) d.optDouble("cpu", 0);
        ramHist[histPos] = mem == null ? 0 : pct(mem.optDouble("used"), mem.optDouble("total"));
        gpuHist[histPos] = (gpus != null && gpus.length() > 0) ? (float) gpus.optJSONObject(0).optDouble("util", 0) : 0;
        double[] net = netTotal(d);
        rxHist[histPos] = (float) net[0];
        txHist[histPos] = (float) net[1];
        histPos = (histPos + 1) % HIST;
        if (histCount < HIST) histCount++;

        int sig = len(d, "gpus");
        if (sig != layoutSig) {
            layoutSig = sig;
            requestLayout();
        }
        invalidate();
    }

    public void setOnRefreshWeather(OnRefreshWeather l) {
        onRefresh = l;
    }

    /** Dang cho PC lay thoi tiet: bieu tuong quay tron. */
    public void setWeatherBusy(boolean b) {
        weatherBusy = b;
        busySince = SystemClock.uptimeMillis();
        invalidate();
    }

    public boolean isWeatherBusy() {
        return weatherBusy;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        boolean in = refreshHit.contains(e.getX(), e.getY());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                refreshDown = in && onRefresh != null;
                if (refreshDown) {          // khong goi super: nhan giu tren nut khong mo cai dat
                    refreshPressed = true;
                    invalidate();
                    return true;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (refreshDown) {
                    if (refreshPressed != in) {
                        refreshPressed = in;
                        invalidate();
                    }
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
                if (refreshDown) {
                    refreshDown = false;
                    refreshPressed = false;
                    invalidate();
                    if (in && !weatherBusy) onRefresh.onRefreshWeather();
                    return true;
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                if (refreshDown) {
                    refreshDown = false;
                    refreshPressed = false;
                    invalidate();
                }
                break;
        }
        return super.onTouchEvent(e);
    }

    public void setStatus(String s, boolean ok) {
        status = s;
        online = ok;
        invalidate();
    }

    /** {nhan, gui} byte/s cua ca PC. Service cu khong co "net_total" -> tu cong, bo tailscale (trung voi Wi-Fi). */
    private static double[] netTotal(JSONObject d) {
        JSONObject t = d.optJSONObject("net_total");
        if (t != null) return new double[]{t.optDouble("rx", 0), t.optDouble("tx", 0)};
        double rx = 0, tx = 0;
        JSONArray a = d.optJSONArray("net");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject n = a.optJSONObject(i);
            if (n == null || n.optString("iface").startsWith("tailscale")) continue;
            rx += n.optDouble("rx", 0);
            tx += n.optDouble("tx", 0);
        }
        return new double[]{rx, tx};
    }

    private static int len(JSONObject d, String k) {
        JSONArray a = d.optJSONArray(k);
        return a == null ? 0 : a.length();
    }

    // ================================================================ bo cuc

    private static class Card {
        int type, idx;
        float minH;
        RectF r = new RectF();

        Card(int t, int i, float h) {
            type = t;
            idx = i;
            minH = h;
        }
    }

    private final List<List<Card>> rows = new ArrayList<List<Card>>();
    private final float[] rowH = new float[16];

    private float d(float v) {
        return v * dp;
    }

    private float cardMinHeight(int type) {
        switch (type) {
            case CPU: return d(10 + 20 + 34 + 10 + 18 + 30 + 30 + 10);
            case RAM: return d(10 + 20 + 34 + 10 + 18 * 3 + 30 + 10);
            case GPU: return d(10 + 20 + 34 + 10 + 18 + 10 + 18 + 30 + 10);
            case NET: return d(10 + 20 + 34 + 18 + 30 + 10);
            case WEATHER: return d(10 + 18 + 42 + 4 + 20 + 3 * 18 + 6);
        }
        return d(60);
    }

    private void buildRows(boolean landscape) {
        rows.clear();
        int nGpu = data == null ? 0 : len(data, "gpus");
        List<Card> r;

        r = new ArrayList<Card>();
        r.add(new Card(CPU, 0, cardMinHeight(CPU)));
        r.add(new Card(RAM, 0, cardMinHeight(RAM)));
        int g = 0;
        if (landscape && nGpu > 0) r.add(new Card(GPU, g++, cardMinHeight(GPU)));
        rows.add(r);

        while (g < nGpu) {
            r = new ArrayList<Card>();
            r.add(new Card(GPU, g++, cardMinHeight(GPU)));
            if (landscape && g < nGpu) r.add(new Card(GPU, g++, cardMinHeight(GPU)));
            rows.add(r);
        }

        if (landscape) {
            r = new ArrayList<Card>();
            r.add(new Card(NET, 0, cardMinHeight(NET)));
            r.add(new Card(WEATHER, 0, cardMinHeight(WEATHER)));
            rows.add(r);
        } else {
            r = new ArrayList<Card>();
            r.add(new Card(NET, 0, cardMinHeight(NET)));
            rows.add(r);
            r = new ArrayList<Card>();
            r.add(new Card(WEATHER, 0, cardMinHeight(WEATHER)));
            rows.add(r);
        }
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int parentH = getResources().getDisplayMetrics().heightPixels;
        boolean landscape = w > parentH;
        buildRows(landscape);
        float gap = d(6);
        float total = gap;
        for (int i = 0; i < rows.size(); i++) {
            float h = 0;
            for (Card c : rows.get(i)) h = Math.max(h, c.minH);
            rowH[i] = h;
            total += h + gap;
        }
        // Neu con du cho, chia phan thua cho hang CPU/RAM (bieu do lon hon)
        if (total < parentH && !rows.isEmpty()) {
            rowH[0] += parentH - total;
            total = parentH;
        }
        float y = gap;
        for (int i = 0; i < rows.size(); i++) {
            List<Card> row = rows.get(i);
            float cw = (w - gap * (row.size() + 1)) / row.size();
            float x = gap;
            for (Card c : row) {
                c.r.set(x, y, x + cw, y + rowH[i]);
                x += cw + gap;
            }
            y += rowH[i] + gap;
        }
        setMeasuredDimension(w, (int) Math.ceil(total));
    }

    // ================================================================ ve

    @Override
    protected void onDraw(Canvas cv) {
        cv.drawColor(C_BG);
        for (List<Card> row : rows) {
            for (Card c : row) {
                rf.set(c.r);
                cv.drawRoundRect(rf, d(6), d(6), pCard);
                switch (c.type) {
                    case CPU: drawCpu(cv, c.r); break;
                    case RAM: drawRam(cv, c.r); break;
                    case GPU: drawGpu(cv, c.r, c.idx); break;
                    case NET: drawNet(cv, c.r); break;
                    case WEATHER: drawWeather(cv, c.r); break;
                }
            }
        }
        // Lop phu khi mat ket noi
        if (!online || data == null) {
            float top = 0;
            pFill.setColor(data == null ? C_BG : 0xCC0E1116);
            cv.drawRect(0, top, getWidth(), getHeight(), pFill);
            drawWrapped(cv, status, d(20), top + d(40), getWidth() - d(40),
                    data == null ? C_TEXT : C_CRIT, 16);
            if (data == null) {
                drawWrapped(cv, "Cách dùng:\n1. Cắm cáp USB vào máy tính Ubuntu (app tự bật \"Chia sẻ kết nối USB\")\n2. Trên Ubuntu chạy sysinfo_server.py (cổng 8082)\n\nNhấn giữ màn hình để nhập IP thủ công.",
                        d(20), top + d(130), getWidth() - d(40), C_MUTED, 13);
            }
        }
    }

    private void drawCpu(Canvas cv, RectF r) {
        if (data == null) return;
        float x = r.left + d(10), w = r.width() - d(20), y = r.top + d(10);
        double cpu = data.optDouble("cpu", 0);
        bigTitle(cv, "CPU", data.optString("cpu_name"), C_BLUE, x, y, w);
        y += d(20);
        float bx = bigNumber(cv, (int) Math.round(cpu), "%", x, y + d(28));
        double temp = data.optDouble("cpu_temp", Double.NaN);
        if (!Double.isNaN(temp))
            text(cv, Math.round(temp) + "°C", bx + d(8), y + d(28), 15, tempColor(temp), true, Paint.Align.LEFT);
        y += d(34);
        bar(cv, x, y, w, (float) cpu);
        y += d(10);
        int freq = data.optInt("cpu_freq", 0);
        String left = (freq > 0 ? freq + " MHz · " : "") + data.optInt("cores") + " luồng";
        JSONArray load = data.optJSONArray("load");
        String right = load == null ? "" : String.format(Locale.US, "load %.2f", load.optDouble(0));
        rowText(cv, left, right, x, w, y + d(13));
        y += d(18);
        // Cot tung luong
        JSONArray cores = data.optJSONArray("cpu_cores");
        if (cores != null && cores.length() > 0) {
            float ch = d(26), gap = d(2);
            float cw = Math.min(d(14), (w - gap * (cores.length() - 1)) / cores.length());
            for (int i = 0; i < cores.length(); i++) {
                float v = (float) cores.optDouble(i, 0);
                float cx = x + i * (cw + gap);
                pFill.setColor(C_TRACK);
                cv.drawRect(cx, y, cx + cw, y + ch, pFill);
                pFill.setColor(level(v, C_BLUE));
                cv.drawRect(cx, y + ch * (1 - Math.min(100, v) / 100f), cx + cw, y + ch, pFill);
            }
        }
        y += d(30);
        graph(cv, cpuHist, x, y, w, r.bottom - d(10) - y, C_BLUE);
    }

    private void drawRam(Canvas cv, RectF r) {
        if (data == null) return;
        JSONObject m = data.optJSONObject("mem");
        if (m == null) return;
        float x = r.left + d(10), w = r.width() - d(20), y = r.top + d(10);
        double used = m.optDouble("used"), total = m.optDouble("total");
        float p = pct(used, total);
        bigTitle(cv, "RAM", data.optString("ram_name"), C_PURPLE, x, y, w);
        y += d(20);
        bigNumber(cv, Math.round(p), "%", x, y + d(28));
        y += d(34);
        bar(cv, x, y, w, p);
        y += d(10);
        rowText(cv, "Dùng", fmtB(used) + " / " + fmtB(total), x, w, y + d(13));
        y += d(18);
        double st = m.optDouble("swap_total", 0), su = m.optDouble("swap_used", 0);
        rowText(cv, "Swap", st > 0 ? fmtB(su) + " / " + fmtB(st) : "không có", x, w, y + d(13));
        y += d(18);
        rowText(cv, "Uptime", fmtUptime(data.optDouble("uptime", 0)), x, w, y + d(13));
        y += d(22);
        graph(cv, ramHist, x, y, w, r.bottom - d(10) - y, C_PURPLE);
    }

    private void drawGpu(Canvas cv, RectF r, int idx) {
        if (data == null) return;
        JSONArray gpus = data.optJSONArray("gpus");
        if (gpus == null || idx >= gpus.length()) return;
        JSONObject g = gpus.optJSONObject(idx);
        float x = r.left + d(10), w = r.width() - d(20), y = r.top + d(10);
        double util = g.optDouble("util", 0);
        if (Double.isNaN(util)) util = 0;
        bigTitle(cv, "GPU", g.optString("name"), C_GREEN, x, y, w);
        y += d(20);
        float bx = bigNumber(cv, (int) Math.round(util), "%", x, y + d(28));
        double temp = g.optDouble("temp", Double.NaN), pw = g.optDouble("power", Double.NaN);
        if (!Double.isNaN(temp)) {
            String t = Math.round(temp) + "°C";
            text(cv, t, bx + d(8), y + d(28), 15, tempColor(temp), true, Paint.Align.LEFT);
            bx += d(8) + measure(t, 15, true);
        }
        if (!Double.isNaN(pw))
            text(cv, Math.round(pw) + " W", bx + d(8), y + d(28), 13, C_MUTED, false, Paint.Align.LEFT);
        y += d(34);
        bar(cv, x, y, w, (float) util);
        y += d(10);
        double mu = g.optDouble("mem_used", 0), mt = g.optDouble("mem_total", 0);
        double fan = g.optDouble("fan", Double.NaN);
        rowText(cv, "VRAM" + (Double.isNaN(fan) ? "" : " · quạt " + Math.round(fan) + "%"),
                fmtB(mu) + " / " + fmtB(mt), x, w, y + d(13));
        y += d(18);
        bar(cv, x, y, w, pct(mu, mt));
        y += d(14);
        if (idx == 0) graph(cv, gpuHist, x, y, w, r.bottom - d(10) - y, C_GREEN);
    }

    /** The mang giong the GPU: tieu de mau, so lon, 1 dong phu, bieu do 90 giay (gop moi card mang). */
    private void drawNet(Canvas cv, RectF r) {
        if (data == null || histCount == 0) return;
        float x = r.left + d(10), w = r.width() - d(20), y = r.top + d(10);
        JSONObject t = data.optJSONObject("net_total");
        String main = t == null ? "" : t.optString("main"), ip = t == null ? "" : t.optString("ip");
        bigTitle(cv, "MẠNG", main + (main.length() > 0 && ip.length() > 0 ? " · " : "") + ip, C_ORANGE, x, y, w);
        y += d(20);
        int last = (histPos - 1 + HIST) % HIST;
        String[] down = fmtB(rxHist[last]).split(" ");
        text(cv, "↓", x, y + d(28), 20, C_ORANGE, true, Paint.Align.LEFT);
        float bx = bigText(cv, down[0], down[1] + "/s", x + measure("↓", 20, true) + d(3), y + d(28));
        text(cv, "↑ " + fmtB(txHist[last]) + "/s", bx + d(12), y + d(28), 15, C_CYAN, true, Paint.Align.LEFT);
        y += d(34);
        float peakRx = peak(rxHist), peakTx = peak(txHist);
        rowText(cv, "Đỉnh 90 giây", "↓ " + fmtB(peakRx) + "/s  ·  ↑ " + fmtB(peakTx) + "/s", x, w, y + d(13));
        y += d(18);
        float scale = niceScale(Math.max(peakRx, peakTx));
        float h = r.bottom - d(10) - y;
        if (!frame(cv, x, y, w, h)) return;
        text(cv, fmtB(scale) + "/s", x + d(4), y + d(11), 10, C_MUTED, false, Paint.Align.LEFT);
        series(cv, rxHist, scale, x, y, w, h, C_ORANGE, true);
        series(cv, txHist, scale, x, y, w, h, C_CYAN, false);
    }

    private float peak(float[] hist) {
        float m = 0;
        for (int i = 0; i < histCount; i++) m = Math.max(m, hist[(histPos - 1 - i + HIST * 2) % HIST]);
        return m;
    }

    /** Thang bieu do mang: 10K, 20K, 50K, 100K ... (toi thieu 10 KB/s de luc ranh khong phong to nhieu). */
    private static float niceScale(float peak) {
        float base = 10 * 1024;
        int[] m = {1, 2, 5};
        for (int i = 0; ; i++) {
            float s = base * m[i % 3];
            if (s >= peak || s > 5e9f) return s;
            if (i % 3 == 2) base = (base == 100f * 1024 || base == 100f * 1024 * 1024) ? base / 100 * 1024 : base * 10;
        }
    }

    private void drawWeather(Canvas cv, RectF r) {
        float x = r.left + d(10), w = r.width() - d(20), y = r.top + d(10);
        float topW = w;                        // be ngang tieu de + nhiet do (ben trai o ngay gio)
        float hy = r.top + d(10 + 18 + 42);    // duong ke ngang ngay duoi o ngay gio
        // O ngay gio cua PC o goc tren ben phai: gio tren, ngay duoi;
        // ke doc ben trai + ke ngang ben duoi de tach khoi thoi tiet
        if (data != null) {
            String now = data.optString("time"), date = data.optString("date");
            float colW = Math.max(measure(now, 24, true), measure(date, 12, false)) + d(20);
            float lx = r.right - colW, cx = lx + colW / 2, cy = (r.top + hy) / 2;
            text(cv, now, cx, cy + d(1), 24, C_GREEN, true, Paint.Align.CENTER);
            text(cv, date, cx, cy + d(17), 12, C_MUTED, false, Paint.Align.CENTER);
            float t = Math.max(1f, d(1));
            pFill.setColor(C_LINE);
            cv.drawRect(lx, r.top, lx + t, hy, pFill);       // ke doc
            cv.drawRect(lx, hy, r.right, hy + t, pFill);     // ke ngang
            topW = lx - d(10) - x;
        }
        JSONObject wt = data == null ? null : data.optJSONObject("weather");
        String place = wt == null ? "" : wt.optString("place");
        refreshHit.setEmpty();
        String head = (place.length() > 0 ? "Thời tiết · " + place : "Thời tiết").toUpperCase(Locale.getDefault());
        title(cv, ellipsize(head, topW, 11), x, y);
        y += d(18);
        if (wt == null) {
            if (data == null) return;
            drawWrapped(cv, "Chưa có dữ liệu thời tiết (PC chưa lấy được từ Open-Meteo).", x, y + d(14), topW, C_MUTED, 12);
            refreshButton(cv, r, x, w, y + d(42 + 4), "thử lại");
            return;
        }
        // Bieu tuong + nhiet do hien tai + mo ta
        String icon = wt.optString("icon");
        text(cv, icon, x, y + d(30), 26, C_WHITE, false, Paint.Align.LEFT);
        float ix = x + measure(icon, 26, false) + d(8);
        float bx = bigNumber(cv, (int) Math.round(wt.optDouble("temp", 0)), "°C", ix, y + d(30));
        float tw = x + topW - bx - d(10);
        text(cv, ellipsize(wt.optString("desc"), tw, 13), bx + d(10), y + d(16), 13, C_TEXT, true, Paint.Align.LEFT);
        double feels = wt.optDouble("feels", Double.NaN);
        if (!Double.isNaN(feels))
            text(cv, ellipsize("Cảm giác " + Math.round(feels) + "°", tw, 11), bx + d(10), y + d(32), 11,
                    feels >= 40 ? C_CRIT : (feels >= 35 ? C_WARN : C_MUTED), false, Paint.Align.LEFT);
        y += d(42 + 4);
        // Tu day tro xuong trai het chieu ngang the.
        // Dong do am + gio; ben phai la nut lam moi (gio cap nhat + bieu tuong).
        String upd = wt.optString("updated");
        float left = refreshButton(cv, r, x, w, y, upd.length() > 0 ? "cập nhật " + upd : "cập nhật");
        String hw = "Độ ẩm " + wt.optInt("humidity") + "%  ·  Gió " + Math.round(wt.optDouble("wind", 0)) + " km/h";
        text(cv, ellipsize(hw, left - d(6) - x, 12), x, y + d(13), 12, C_MUTED, false, Paint.Align.LEFT);
        y += d(20);
        JSONArray days = wt.optJSONArray("days");
        for (int i = 0; days != null && i < days.length() && y + d(18) <= r.bottom; i++) {
            JSONObject dd = days.optJSONObject(i);
            String right = Math.round(dd.optDouble("min")) + "° / " + Math.round(dd.optDouble("max")) + "°";
            if (!dd.isNull("rain")) right += "  ·  mưa " + dd.optInt("rain") + "%";
            rowText(cv, dd.optString("label") + "  " + dd.optString("icon") + " " + dd.optString("desc"),
                    right, x, w, y + d(13));
            y += d(18);
        }
    }

    /** Nut lam moi o le phai dong bat dau tu y: chu + bieu tuong. Tra ve canh trai vung bam. */
    private float refreshButton(Canvas cv, RectF r, float x, float w, float y, String label) {
        float base = y + d(13), rad = d(6);
        float icx = x + w - rad - d(1), icy = base - d(4);
        if (weatherBusy) label = "đang cập nhật…";
        float lw = measure(label, 11, false), lx = icx - rad - d(6);
        refreshHit.set(lx - lw - d(8), y - d(5), r.right - d(2), y + d(21));
        if (refreshPressed) {
            pFill.setColor(C_TRACK);
            cv.drawRoundRect(refreshHit, d(4), d(4), pFill);
        }
        text(cv, label, lx, base, 11, weatherBusy ? C_TEXT : C_MUTED, false, Paint.Align.RIGHT);
        drawRefreshIcon(cv, icx, icy, rad, weatherBusy || refreshPressed ? C_GREEN : C_MUTED);
        return refreshHit.left;
    }

    /** Bieu tuong lam moi tu ve (font Android 5 co the khong co ky tu ↻); quay tron khi dang cap nhat. */
    private void drawRefreshIcon(Canvas cv, float cx, float cy, float rad, int color) {
        boolean spin = weatherBusy && SystemClock.uptimeMillis() - busySince < 30000;
        cv.save();
        if (spin) cv.rotate((SystemClock.uptimeMillis() % 900) * 360f / 900, cx, cy);
        pLine.setColor(color);
        rf.set(cx - rad, cy - rad, cx + rad, cy + rad);
        cv.drawArc(rf, 30, 290, false, pLine);           // cung tron, ho o goc tren ben phai
        double a = Math.toRadians(320);                  // dau mui ten o cuoi cung, chi theo chieu kim dong ho
        float ex = cx + rad * (float) Math.cos(a), ey = cy + rad * (float) Math.sin(a);
        float dx = -(float) Math.sin(a), dy = (float) Math.cos(a), h = d(3.2f);
        path.reset();
        path.moveTo(ex + dx * h, ey + dy * h);
        path.lineTo(ex - dy * h, ey + dx * h);
        path.lineTo(ex + dy * h, ey - dx * h);
        path.close();
        pFill.setColor(color);
        cv.drawPath(path, pFill);
        cv.restore();
        if (spin) postInvalidateDelayed(30);
    }

    // ================================================================ helpers ve

    private void title(Canvas cv, String s, float x, float y) {
        text(cv, s.toUpperCase(Locale.getDefault()), x, y + d(10), 11, C_MUTED, false, Paint.Align.LEFT);
    }

    /** Tieu de the CPU/RAM/GPU: chu lon, dam, cung mau bieu do; chu phu nho (vd ten GPU) phia sau. */
    private void bigTitle(Canvas cv, String label, String sub, int color, float x, float y, float w) {
        float base = y + d(14);
        text(cv, label, x, base, 16, color, true, Paint.Align.LEFT);
        if (sub != null && sub.length() > 0) {
            float sx = x + measure(label, 16, true) + d(8);
            text(cv, ellipsize(sub, x + w - sx, 11), sx, base, 11, C_MUTED, false, Paint.Align.LEFT);
        }
    }

    /** Ve so lon + don vi, tra ve toa do x ket thuc. */
    private float bigNumber(Canvas cv, int v, String unit, float x, float baseline) {
        return bigText(cv, String.valueOf(v), unit, x, baseline);
    }

    private float bigText(Canvas cv, String s, String unit, float x, float baseline) {
        text(cv, s, x, baseline, 28, C_WHITE, true, Paint.Align.LEFT);
        float x2 = x + measure(s, 28, true) + d(2);
        text(cv, unit, x2, baseline, 14, C_MUTED, false, Paint.Align.LEFT);
        return x2 + measure(unit, 14, false);
    }

    private void bar(Canvas cv, float x, float y, float w, float p) {
        float h = d(7), rad = h / 2;
        pFill.setColor(C_TRACK);
        rf.set(x, y, x + w, y + h);
        cv.drawRoundRect(rf, rad, rad, pFill);
        float pw = w * Math.max(0, Math.min(100, p)) / 100f;
        if (pw > 0) {
            pFill.setColor(level(p, C_BLUE));
            rf.set(x, y, x + Math.max(pw, h), y + h);
            cv.drawRoundRect(rf, rad, rad, pFill);
        }
    }

    /** Bieu do % (CPU/RAM/GPU). */
    private void graph(Canvas cv, float[] hist, float x, float y, float w, float h, int color) {
        if (frame(cv, x, y, w, h)) series(cv, hist, 100, x, y, w, h, color, true);
    }

    /** Nen bieu do + vach 50%. Tra ve false neu qua thap de ve. */
    private boolean frame(Canvas cv, float x, float y, float w, float h) {
        if (h < d(16)) return false;
        pFill.setColor(0xFF11151B);
        rf.set(x, y, x + w, y + h);
        cv.drawRoundRect(rf, d(3), d(3), pFill);
        pFill.setColor(C_TRACK);
        cv.drawRect(x, y + h / 2, x + w, y + h / 2 + 1, pFill);
        return true;
    }

    /** 1 duong lich su 90 giay, gia tri `scale` = dinh bieu do. */
    private void series(Canvas cv, float[] hist, float scale, float x, float y, float w, float h,
                        int color, boolean fill) {
        if (histCount < 2) return;
        float step = w / (HIST - 1);
        path.reset();
        int start = (histPos - histCount + HIST) % HIST;
        float px0 = x + (HIST - histCount) * step;
        for (int i = 0; i < histCount; i++) {
            float v = Math.max(0, Math.min(scale, hist[(start + i) % HIST]));
            float px = px0 + i * step, py = y + h - h * v / scale;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        pLine.setColor(color);
        cv.drawPath(path, pLine);
        if (!fill) return;
        path.lineTo(x + w, y + h);
        path.lineTo(px0, y + h);
        path.close();
        pFill.setColor((color & 0x00FFFFFF) | 0x33000000);
        cv.drawPath(path, pFill);
    }

    private void rowText(Canvas cv, String l, String r, float x, float w, float baseline) {
        float rw = measure(r, 12, false);
        text(cv, ellipsize(l, w - rw - d(6), 12), x, baseline, 12, C_MUTED, false, Paint.Align.LEFT);
        text(cv, r, x + w, baseline, 12, C_TEXT, false, Paint.Align.RIGHT);
    }

    private void text(Canvas cv, String s, float x, float y, float sp, int color, boolean bold, Paint.Align a) {
        pText.setTextSize(sp * dp);
        pText.setColor(color);
        pText.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        pText.setTextAlign(a);
        cv.drawText(s, x, y, pText);
    }

    private float measure(String s, float sp, boolean bold) {
        pText.setTextSize(sp * dp);
        pText.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return pText.measureText(s);
    }

    private String ellipsize(String s, float maxW, float sp) {
        if (measure(s, sp, false) <= maxW) return s;
        while (s.length() > 1 && measure(s + "…", sp, false) > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private void drawWrapped(Canvas cv, String s, float x, float y, float maxW, int color, float sp) {
        float lh = sp * dp * 1.4f;
        for (String para : s.split("\n")) {
            if (para.length() == 0) { y += lh * 0.6f; continue; }
            String[] words = para.split(" ");
            StringBuilder line = new StringBuilder();
            for (String wd : words) {
                String test = line.length() == 0 ? wd : line + " " + wd;
                if (measure(test, sp, false) > maxW && line.length() > 0) {
                    text(cv, line.toString(), x, y, sp, color, false, Paint.Align.LEFT);
                    y += lh;
                    line = new StringBuilder(wd);
                } else {
                    line = new StringBuilder(test);
                }
            }
            text(cv, line.toString(), x, y, sp, color, false, Paint.Align.LEFT);
            y += lh;
        }
    }

    // ================================================================ dinh dang

    private static float pct(double a, double b) {
        return b > 0 ? (float) (a * 100 / b) : 0;
    }

    private static int level(float p, int normal) {
        return p >= 90 ? C_CRIT : (p >= 70 ? C_WARN : normal);
    }

    private static int tempColor(double t) {
        return t >= 85 ? C_CRIT : (t >= 70 ? C_WARN : C_MUTED);
    }

    static String fmtB(double b) {
        String[] u = {"B", "KB", "MB", "GB", "TB"};
        int i = 0;
        if (Double.isNaN(b)) b = 0;
        while (b >= 1024 && i < u.length - 1) {
            b /= 1024;
            i++;
        }
        if (i == 0) return String.format(Locale.US, "%.0f %s", b, u[i]);
        return String.format(Locale.US, b < 10 ? "%.1f %s" : "%.0f %s", b, u[i]);
    }

    static String fmtUptime(double s) {
        long t = (long) s;
        long dd = t / 86400, hh = t % 86400 / 3600, mm = t % 3600 / 60;
        return (dd > 0 ? dd + "n " : "") + hh + "g " + mm + "p";
    }
}
