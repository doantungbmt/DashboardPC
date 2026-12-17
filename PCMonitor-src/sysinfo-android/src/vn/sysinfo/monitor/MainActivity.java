package vn.sysinfo.monitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Man hinh chinh: hien dashboard (ca khi dang khoa man hinh).
 * Giu man hinh sang khi dang cam PC hoac vua nhan du lieu; PC tat thi de man hinh tu tat.
 * Khong nhan duoc du lieu OFFLINE_EXIT_MS (10 phut), hoac service bao PC dang tat may
 * -> tu thoat va tat man hinh (can quyen AdminReceiver).
 * Nhan giu man hinh de dat IP thu cong / chuyen ve tu dong do tim.
 */
public class MainActivity extends Activity implements Poller.Listener {

    static final String PREFS = "cfg";
    static final String KEY_HOST = "manual_host";   // "" = tu dong
    static final String KEY_LAST = "last_host";     // IP tim thay lan truoc
    static final String KEY_PORT = "port";
    static final int DEFAULT_PORT = 8082;

    /** Rut USB + khong co du lieu qua ngan nay thi thoi giu man hinh sang. */
    private static final long AWAKE_AFTER_DATA_MS = 90000;

    private DashboardView dash;
    private Poller poller;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean usbHost;          // dang cam vao PC
    private long lastDataAt = -AWAKE_AFTER_DATA_MS;
    private boolean keepOn = true;
    /** Dang cam PC ma tethering van tat: thu lai toi da 1 lan / 30 giay (vd PC reset cong USB
     *  luc khoi dong lam tethering tat ngay sau khi vua bat). */
    private static final long TETHER_RETRY_MS = 30000;
    private static long lastTetherReq = -TETHER_RETRY_MS;
    private static boolean warned;           // da nhac bat Tro nang (chi nhac 1 lan moi lan cam)
    static final String EXTRA_FRESH = "fresh";
    private long usbLostAt = -1;             // elapsedRealtime luc mat ket noi USB, -1 = dang cam

    /** Tethering "dang bat" (USB o RNDIS) ma khong co du lieu qua ngan nay -> coi la duong truyen chet.
     *  Gap khi PC tat ma cong USB van cap dien: dien thoai giu RNDIS, PC bat lai thi khong gui duoc goi
     *  nao (kernel PC bao "NETDEV WATCHDOG: transmit queue timed out"). Tat roi bat lai = rut cam cap. */
    private static final long STALE_MS = 40000;
    private static final long RESET_GAP_START_MS = 30000, RESET_GAP_MAX_MS = 600000;
    private static long rndisSince = -1;          // luc thay dang cam PC + RNDIS
    private static long lastDataAny = -1;         // luc nhan du lieu gan nhat (giu qua cac lan tao lai Activity)
    private static long lastReset = -RESET_GAP_MAX_MS;
    private static long resetGap = RESET_GAP_START_MS;   // khoang cach toi thieu giua 2 lan reset, x2 moi lan
    private long watchFrom;                       // luc Activity bat dau theo doi (onResume)

    /** Khong nhan duoc du lieu tu PC qua ngan nay (PC tat / ngu / service dung) -> thoat app, tat man hinh.
     *  Dem tu lan nhan du lieu gan nhat, hoac tu luc nguoi dung mo / cham vao app. */
    static final long OFFLINE_EXIT_MS = 10 * 60 * 1000;
    /** onResume trong khoang nay sau khi chinh app nho TetherClicker mo Cai dat = quay ve tu do, khong tinh la nguoi dung mo app. */
    private static final long OWN_RETURN_MS = 30000;
    private static long offlineFrom = -1;

    /** Lan cam moi that su (PC vua bat / vua cam lai cap): thu bat tethering ngay, bo gioi han 30 giay. */
    private static void freshConnection() {
        lastTetherReq = -TETHER_RETRY_MS;
        warned = false;
        if (SystemClock.elapsedRealtime() - lastReset > 20000) {   // khong tinh lan USB doi che do do chinh minh reset
            lastReset = -RESET_GAP_MAX_MS;
            resetGap = RESET_GAP_START_MS;
        }
    }

    private void warnA11y() {
        if (warned) return;
        warned = true;
        Toast.makeText(this, "Bật Cài đặt → Trợ năng → PC Monitor để app tự bật chia sẻ USB",
                Toast.LENGTH_LONG).show();
    }

    /** Dang cam PC, USB o RNDIS ma lau khong co du lieu -> nho TetherClicker tat roi bat lai tethering. */
    private void maybeResetTether(Intent s) {
        long now = SystemClock.elapsedRealtime();
        if (!UsbTether.hostConnected(s) || !UsbTether.rndisOn(s)) {
            rndisSince = -1;
            return;
        }
        if (rndisSince < 0) rndisSince = now;
        long quietFrom = Math.max(Math.max(rndisSince, lastDataAny), watchFrom);
        if (now - quietFrom < STALE_MS || now - lastReset < resetGap) return;
        lastReset = now;
        resetGap = Math.min(resetGap * 2, RESET_GAP_MAX_MS);
        Log.i(UsbTether.TAG, "Tethering bat nhung " + (now - quietFrom) / 1000
                + " giay khong co du lieu -> tat/bat lai (lan sau toi thieu " + resetGap / 1000 + " giay)");
        if (!TetherClicker.requestReset(this)) warnA11y();
    }

    private void maybeAutoTether(Intent s) {
        if (UsbTether.hostConnected(s) && !UsbTether.rndisOn(s)
                && SystemClock.elapsedRealtime() - lastTetherReq > TETHER_RETRY_MS) {
            ui.removeCallbacks(autoTether);
            ui.postDelayed(autoTether, 1500);   // cho man hinh khoa duoc bo qua truoc
        }
    }

    /** Dang cam PC ma chua chia se ket noi USB -> nho TetherClicker bam bat trong Cai dat. */
    private final Runnable autoTether = new Runnable() {
        @Override
        public void run() {
            Intent s = UsbTether.currentState(MainActivity.this);
            if (!UsbTether.hostConnected(s) || UsbTether.rndisOn(s)) return;
            lastTetherReq = SystemClock.elapsedRealtime();
            if (!TetherClicker.request(MainActivity.this)) warnA11y();
        }
    };

    /** Mo dashboard tu nen (AutoStart) va bat sang man hinh. */
    static void launch(Context c) {
        wakeScreen(c);
        c.startActivity(new Intent(c, MainActivity.class)
                .putExtra(EXTRA_FRESH, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    @SuppressWarnings("deprecation")
    private static void wakeScreen(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "PCMonitor:wake");
        wl.acquire(10000);
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            boolean was = usbHost;
            usbHost = UsbTether.hostConnected(i);
            long now = SystemClock.elapsedRealtime();
            if (was && !usbHost) usbLostAt = now;
            if (usbHost && !was) {                     // vua cam lai khi dashboard dang mo
                if (usbLostAt >= 0 && now - usbLostAt > AutoStart.REPLUG_MS) freshConnection();
                usbLostAt = -1;
                maybeAutoTether(i);
            }
            updateKeepScreen();
        }
    };

    /** Mat ket noi PC qua OFFLINE_EXIT_MS: tat man hinh, thoat app, de OfflineWatch canh PC len lai. */
    private boolean maybeExitOffline() {
        long now = SystemClock.elapsedRealtime();
        long from = Math.max(lastDataAny, offlineFrom);
        if (now - from < OFFLINE_EXIT_MS) return false;
        exitAndSleep("Khong nhan duoc du lieu tu PC " + (now - from) / 1000 + " giay",
                "mất kết nối PC " + OFFLINE_EXIT_MS / 60000 + " phút");
        return true;
    }

    /** Tat man hinh (neu da cap quyen quan tri thiet bi), thoat app; OfflineWatch mo lai khi PC len. */
    private void exitAndSleep(String why, String toast) {
        if (isFinishing()) return;
        offlineFrom = -1;
        OfflineWatch.arm(this);
        keepOn = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean locked = AdminReceiver.lockNow(this);
        Log.i(UsbTether.TAG, why + " -> thoat app, "
                + (locked ? "da tat man hinh" : "CHUA co quyen quan tri thiet bi: man hinh tat theo thoi gian cho cua he thong"));
        if (!locked) Toast.makeText(this, "PC Monitor: " + toast + ", đã thoát", Toast.LENGTH_LONG).show();
        finish();
    }

    private final Runnable screenCheck = new Runnable() {
        @Override
        public void run() {
            updateKeepScreen();
            if (maybeExitOffline()) return;
            Intent s = UsbTether.currentState(MainActivity.this);
            maybeAutoTether(s);     // thu lai neu tethering bi tat
            maybeResetTether(s);    // tethering bat ma duong truyen chet
            ui.postDelayed(this, 5000);
        }
    };

    private void updateKeepScreen() {
        boolean on = usbHost || SystemClock.elapsedRealtime() - lastDataAt < AWAKE_AFTER_DATA_MS;
        if (on == keepOn) return;
        keepOn = on;
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(DashboardView.C_BG);
        dash = new DashboardView(this);
        sv.addView(dash);
        setContentView(sv);

        dash.setOnRefreshWeather(new DashboardView.OnRefreshWeather() {
            @Override
            public void onRefreshWeather() {
                refreshWeather();
            }
        });
        dash.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showSettings();
                return true;
            }
        });
    }

    /** Toan man hinh: an thanh trang thai + thanh dieu huong (vuot tu canh de hien tam thoi). */
    private void hideSystemUi() {
        int f = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (Build.VERSION.SDK_INT >= 19) f |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        getWindow().getDecorView().setSystemUiVisibility(f);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();   // ca sau khi dong hop thoai cai dat
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        if (getIntent().getBooleanExtra(EXTRA_FRESH, false)) {   // AutoStart mo khi PC vua bat
            getIntent().removeExtra(EXTRA_FRESH);
            freshConnection();
        }
        Intent s = registerReceiver(usbReceiver, new IntentFilter(UsbTether.ACTION_USB_STATE));
        usbHost = UsbTether.hostConnected(s);
        AutoStart.sync(usbHost);
        long now = SystemClock.elapsedRealtime();
        watchFrom = now;   // dem lai 40 giay tu luc quay lai man hinh
        OfflineWatch.disarm(this);
        if (offlineFrom < 0 || now - Math.max(lastReset, lastTetherReq) > OWN_RETURN_MS)
            offlineFrom = now;   // nguoi dung / AutoStart mo app: dem lai 10 phut
        maybeAutoTether(s);
        ui.post(screenCheck);
        startPolling();
    }

    /** Nguoi dung dang dung man hinh: chua thoat. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        offlineFrom = SystemClock.elapsedRealtime();
        return super.dispatchTouchEvent(e);
    }

    @Override
    protected void onPause() {
        unregisterReceiver(usbReceiver);
        ui.removeCallbacks(screenCheck);
        ui.removeCallbacks(autoTether);
        stopPolling();
        super.onPause();
    }

    private void startPolling() {
        stopPolling();
        String manual = prefs.getString(KEY_HOST, "");
        String last = prefs.getString(KEY_LAST, "");
        int port = prefs.getInt(KEY_PORT, DEFAULT_PORT);
        poller = new Poller(manual, last, port, this);
        poller.start();
    }

    private void stopPolling() {
        if (poller != null) {
            poller.shutdown();
            poller = null;
        }
    }

    /** Nut lam moi thoi tiet: nho PC goi Open-Meteo ngay (chu ky 15 phut tren PC van giu). */
    private void refreshWeather() {
        final String host = dash.getHost();
        if (host == null || dash.isWeatherBusy()) return;
        final int port = prefs.getInt(KEY_PORT, DEFAULT_PORT);
        dash.setWeatherBusy(true);
        new Thread("weather-refresh") {
            @Override
            public void run() {
                String err;
                try {
                    JSONObject o = new JSONObject(Poller.httpPost(
                            "http://" + host + ":" + port + "/api/weather/refresh", 3000, 20000));
                    err = o.optBoolean("ok") ? null : o.optString("error", "lỗi không rõ");
                } catch (Exception e) {
                    err = "HTTP 404".equals(e.getMessage()) ? "service trên PC chưa hỗ trợ làm mới (cập nhật sysinfo_server.py)"
                            : String.valueOf(e.getMessage());
                }
                final String fe = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        dash.setWeatherBusy(false);
                        if (fe != null)
                            Toast.makeText(MainActivity.this, "Không lấy được thời tiết: " + fe, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }.start();
    }

    // ---- Poller.Listener (goi tu thread nen) ----
    @Override
    public void onData(final JSONObject data, final String host) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                lastDataAt = SystemClock.elapsedRealtime();
                lastDataAny = lastDataAt;
                resetGap = RESET_GAP_START_MS;
                updateKeepScreen();
                dash.setData(data, host);
            }
        });
    }

    @Override
    public void onStatus(final String msg, final boolean online) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                dash.setStatus(msg, online);
            }
        });
    }

    @Override
    public void onPowerOff(final String host) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                exitAndSleep("PC " + host + " bao dang tat may", "PC đang tắt");
            }
        });
    }

    @Override
    public void onHostFound(String host) {
        prefs.edit().putString(KEY_LAST, host).apply();
    }

    // ---- Cai dat ----
    private void showSettings() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        String manual = prefs.getString(KEY_HOST, "");
        int port = prefs.getInt(KEY_PORT, DEFAULT_PORT);
        et.setText(manual.length() > 0 ? manual + ":" + port
                : (port != DEFAULT_PORT ? ":" + port : ""));
        et.setHint("vd 192.168.42.100:8082, hoặc :8082 = tự động dò với cổng đó");

        final boolean admin = AdminReceiver.active(this);
        final Button bAdmin = new Button(this);
        bAdmin.setText(admin ? "Đã cho phép tự tắt màn hình" : "Cho phép tự tắt màn hình");
        bAdmin.setEnabled(!admin);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(et);
        box.addView(bAdmin);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Địa chỉ máy tính")
                .setMessage("Để trống để app tự dò tìm PC qua USB tethering (cổng " + DEFAULT_PORT + ").\nĐang dùng: "
                        + (dash.getHost() == null ? "chưa kết nối" : dash.getHost())
                        + "\nMất kết nối PC " + OFFLINE_EXIT_MS / 60000 + " phút: app tự thoát"
                        + (admin ? " và tắt màn hình." : "; muốn tắt màn hình ngay thì bấm nút dưới."))
                .setView(box)
                .setPositiveButton("Lưu", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        saveHost(et.getText().toString().trim());
                    }
                })
                .setNeutralButton("Tự động", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        saveHost("");
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
        bAdmin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
                try {
                    startActivity(AdminReceiver.requestIntent(MainActivity.this));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Mở Cài đặt → Bảo mật → Quản lý thiết bị → PC Monitor",
                            Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void saveHost(String s) {
        String host = s;
        int port = DEFAULT_PORT;
        if (s.startsWith("http://")) host = s.substring(7);
        int slash = host.indexOf('/');
        if (slash >= 0) host = host.substring(0, slash);
        int colon = host.lastIndexOf(':');
        if (colon >= 0) {               // ":8082" = tu dong do tim voi cong do
            try {
                port = Integer.parseInt(host.substring(colon + 1));
            } catch (NumberFormatException e) {
                Toast.makeText(this, "Cổng không hợp lệ", Toast.LENGTH_SHORT).show();
                return;
            }
            host = host.substring(0, colon);
        }
        prefs.edit().putString(KEY_HOST, host).putInt(KEY_PORT, port).apply();
        Toast.makeText(this, host.length() == 0 ? "Chế độ tự động dò tìm" : "Kết nối tới " + host + ":" + port,
                Toast.LENGTH_SHORT).show();
        dash.reset();
        startPolling();
    }
}
