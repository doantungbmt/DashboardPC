package vn.sysinfo.monitor;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Dich vu Tro nang: tu bam cong tac "USB tethering" trong Cai dat.
 *
 * Can thiet vi tren Android 5 (Kyocera KYV37) ca app thuong lan adb shell deu khong co
 * quyen MANAGE_USB de bat chia se USB; chi app Cai dat cua he thong lam duoc.
 * Chi hanh dong khi chinh app yeu cau qua request()/requestReset(), trong toi da WINDOW_MS,
 * va chi trong goi com.android.settings.
 *
 * Hai che do:
 *  - request():      dang tat -> bam bat.
 *  - requestReset(): dang bat nhung duong truyen chet (vd PC tat ma cong USB van cap dien,
 *                    PC bat lai thi khong gui duoc goi nao) -> bam tat, giu tat OFF_HOLD_MS,
 *                    bam bat lai. Tuong duong rut cap ra cam lai.
 */
public class TetherClicker extends AccessibilityService {
    private static final String TAG = UsbTether.TAG;
    private static final String SETTINGS = "com.android.settings";
    private static final String[] LABELS = {"USB tethering", "Chia sẻ kết nối USB", "USBテザリング"};
    private static final long WINDOW_MS = 15000;
    private static final long RESET_WINDOW_MS = 20000;
    /** Giu tethering tat it nhat ngan nay truoc khi bat lai, de PC nhan lai thiet bi tu dau. */
    private static final long OFF_HOLD_MS = 1500;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile TetherClicker self;
    private static Context app;
    private static volatile long pendingUntil;
    private static volatile boolean resetMode;
    private static volatile long offClickedAt;     // >0: da bam tat (che do reset), cho bam bat lai

    static boolean isRunning() {
        return self != null;
    }

    /** Mo man hinh chia se ket noi; dich vu se tu bam bat USB tethering. */
    static boolean request(Context c) {
        return open(c, false);
    }

    /** Tat roi bat lai USB tethering (duong truyen dang chet). */
    static boolean requestReset(Context c) {
        return open(c, true);
    }

    private static boolean open(Context c, boolean reset) {
        if (self == null) return false;
        app = c.getApplicationContext();
        resetMode = reset;
        offClickedAt = 0;
        long window = reset ? RESET_WINDOW_MS : WINDOW_MS;
        pendingUntil = SystemClock.elapsedRealtime() + window;
        UI.removeCallbacks(TIMEOUT);
        UI.postDelayed(TIMEOUT, window);
        try {
            c.startActivity(new Intent()
                    .setClassName(SETTINGS, SETTINGS + ".Settings$TetherSettingsActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                            | Intent.FLAG_ACTIVITY_NO_HISTORY | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
            Log.i(TAG, reset ? "Mo Cai dat de TAT ROI BAT LAI USB tethering" : "Mo Cai dat de bat USB tethering");
            return true;
        } catch (Exception e) {
            pendingUntil = 0;
            UI.removeCallbacks(TIMEOUT);
            Log.w(TAG, "Khong mo duoc man hinh chia se ket noi", e);
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        self = this;
        Log.i(TAG, "TetherClicker san sang");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        self = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        process();
    }

    /** Kiem tra lai sau OFF_HOLD_MS (co the khong con su kien nao tu Cai dat). */
    private static final Runnable RETRY = new Runnable() {
        @Override
        public void run() {
            TetherClicker s = self;
            if (s != null) s.process();
        }
    };

    /** Het WINDOW_MS ma chua xong: van dua dashboard tro lai (app se tu thu lai sau). */
    private static final Runnable TIMEOUT = new Runnable() {
        @Override
        public void run() {
            if (pendingUntil != 0) finish("het gio, chua xong");
        }
    };

    private static final Runnable BACK = new Runnable() {
        @Override
        public void run() {
            Context c = app;
            if (c != null) c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    };

    private static void finish(String what) {
        pendingUntil = 0;
        UI.removeCallbacks(TIMEOUT);
        UI.removeCallbacks(RETRY);
        Log.i(TAG, "USB tethering: " + what);
        UI.postDelayed(BACK, 1500);
    }

    private void process() {
        if (SystemClock.elapsedRealtime() > pendingUntil) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !SETTINGS.equals(String.valueOf(root.getPackageName()))) return;
        Toggle t = find(root);
        if (t == null) return;                       // man hinh chua ve xong, cho su kien sau
        boolean checked = t.sw.isChecked(), enabled = t.sw.isEnabled();
        long now = SystemClock.elapsedRealtime();

        if (resetMode && offClickedAt == 0) {        // buoc 1: tat
            if (!checked) {
                resetMode = false;                   // da tat san -> chi can bat
            } else {
                if (!enabled) return;
                if (!t.click()) {
                    finish("khong bam tat duoc");
                    return;
                }
                offClickedAt = now;
                Log.i(TAG, "USB tethering: da bam TAT, cho bat lai");
                UI.removeCallbacks(RETRY);
                UI.postDelayed(RETRY, OFF_HOLD_MS);
                return;
            }
        }
        if (resetMode) {                             // buoc 2: cho cong tac ve "tat" va giu du lau
            if (checked || !enabled) return;         // chua cap nhat / USB dang doi che do
            long wait = offClickedAt + OFF_HOLD_MS - now;
            if (wait > 0) {
                UI.removeCallbacks(RETRY);
                UI.postDelayed(RETRY, wait);
                return;
            }
        }
        if (checked) {
            finish("da bat san");
        } else if (!enabled) {
            if (!resetMode) finish("khong bam duoc (USB chua cam vao PC?)");
        } else {
            finish(t.click() ? (resetMode ? "da TAT ROI BAT LAI" : "da bam bat") : "khong bam duoc");
        }
    }

    /** Cong tac "USB tethering": hang trong danh sach, phan tu checkable, dong tieu de. */
    private static final class Toggle {
        AccessibilityNodeInfo row, sw, title;

        boolean click() {
            // Bam vao hang (muc danh sach); khong duoc thi bam cong tac / tieu de
            AccessibilityNodeInfo[] targets = {row, sw, title.getParent(), title};
            for (AccessibilityNodeInfo n : targets) {
                if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
            return false;
        }
    }

    private static Toggle find(AccessibilityNodeInfo root) {
        for (String label : LABELS) {
            for (AccessibilityNodeInfo title : root.findAccessibilityNodeInfosByText(label)) {
                CharSequence tx = title.getText();
                if (tx == null || !label.equalsIgnoreCase(tx.toString().trim())) continue;  // bo dong mo ta
                // Di len tu tieu de toi hang cua muc nay (chua Switch/CheckBox), khong vuot qua danh sach
                AccessibilityNodeInfo row = title.getParent(), sw = null;
                for (int up = 0; row != null && up < 3; up++) {
                    if (String.valueOf(row.getClassName()).endsWith("ListView")) break;
                    sw = findCheckable(row);
                    if (sw != null) break;
                    row = row.getParent();
                }
                if (sw == null) continue;
                Toggle t = new Toggle();
                t.row = row;
                t.sw = sw;
                t.title = title;
                return t;
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo findCheckable(AccessibilityNodeInfo n) {
        if (n.isCheckable()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo r = findCheckable(c);
            if (r != null) return r;
        }
        return null;
    }
}
