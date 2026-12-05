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
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Man hinh chinh: hien dashboard (ca khi dang khoa man hinh).
 * Giu man hinh sang khi dang cam PC hoac vua nhan du lieu; PC tat thi de man hinh tu tat.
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

    /** Lan cam moi that su (PC vua bat / vua cam lai cap): thu bat tethering ngay, bo gioi han 30 giay. */
    private static void freshConnection() {
        lastTetherReq = -TETHER_RETRY_MS;
        warned = false;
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
            if (!TetherClicker.request(MainActivity.this) && !warned) {
                warned = true;
                Toast.makeText(MainActivity.this, "Bật Cài đặt → Trợ năng → PC Monitor để app tự bật chia sẻ USB",
                        Toast.LENGTH_LONG).show();
            }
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

    private final Runnable screenCheck = new Runnable() {
        @Override
        public void run() {
            updateKeepScreen();
            maybeAutoTether(UsbTether.currentState(MainActivity.this));   // thu lai neu tethering bi tat
            ui.postDelayed(this, 15000);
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
        maybeAutoTether(s);
        ui.post(screenCheck);
        startPolling();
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

    // ---- Poller.Listener (goi tu thread nen) ----
    @Override
    public void onData(final JSONObject data, final String host) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                lastDataAt = SystemClock.elapsedRealtime();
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

        new AlertDialog.Builder(this)
                .setTitle("Địa chỉ máy tính")
                .setMessage("Để trống để app tự dò tìm PC qua USB tethering (cổng " + DEFAULT_PORT + ").\nĐang dùng: "
                        + (dash.getHost() == null ? "chưa kết nối" : dash.getHost()))
                .setView(et)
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
