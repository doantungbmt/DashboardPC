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
 * Dich vu Tro nang: tu bam bat cong tac "USB tethering" trong Cai dat.
 *
 * Can thiet vi tren Android 5 (Kyocera KYV37) ca app thuong lan adb shell deu khong co
 * quyen MANAGE_USB de bat chia se USB; chi app Cai dat cua he thong lam duoc.
 * Chi hanh dong khi chinh app yeu cau qua request(), trong toi da WINDOW_MS,
 * va chi trong goi com.android.settings.
 */
public class TetherClicker extends AccessibilityService {
    private static final String TAG = UsbTether.TAG;
    private static final String SETTINGS = "com.android.settings";
    private static final String[] LABELS = {"USB tethering", "Chia sẻ kết nối USB", "USBテザリング"};
    private static final long WINDOW_MS = 15000;

    private static volatile boolean running;
    private static volatile long pendingUntil;
    private final Handler ui = new Handler(Looper.getMainLooper());

    static boolean isRunning() {
        return running;
    }

    /** Mo man hinh chia se ket noi; dich vu se tu bam bat USB tethering. */
    static boolean request(Context c) {
        if (!running) return false;
        pendingUntil = SystemClock.elapsedRealtime() + WINDOW_MS;
        try {
            c.startActivity(new Intent()
                    .setClassName(SETTINGS, SETTINGS + ".Settings$TetherSettingsActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                            | Intent.FLAG_ACTIVITY_NO_HISTORY | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
            Log.i(TAG, "Mo Cai dat de bat USB tethering");
            return true;
        } catch (Exception e) {
            pendingUntil = 0;
            Log.w(TAG, "Khong mo duoc man hinh chia se ket noi", e);
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        running = true;
        Log.i(TAG, "TetherClicker san sang");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        running = false;
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (SystemClock.elapsedRealtime() > pendingUntil) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !SETTINGS.equals(String.valueOf(root.getPackageName()))) return;

        int r = toggleOn(root);
        if (r == NOT_FOUND) return;            // man hinh chua ve xong, cho su kien sau
        pendingUntil = 0;
        Log.i(TAG, "USB tethering: " + (r == CLICKED ? "da bam bat" : r == ALREADY_ON ? "da bat san" : "khong bam duoc"));
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                startActivity(new Intent(TetherClicker.this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        }, 1500);
    }

    private static final int NOT_FOUND = 0, CLICKED = 1, ALREADY_ON = 2, FAILED = 3;

    private static int toggleOn(AccessibilityNodeInfo root) {
        for (String label : LABELS) {
            for (AccessibilityNodeInfo title : root.findAccessibilityNodeInfosByText(label)) {
                CharSequence t = title.getText();
                if (t == null || !label.equalsIgnoreCase(t.toString().trim())) continue;  // bo dong mo ta
                // Di len tu tieu de toi hang cua muc nay (chua Switch/CheckBox), khong vuot qua danh sach
                AccessibilityNodeInfo row = title.getParent(), sw = null;
                for (int up = 0; row != null && up < 3; up++) {
                    if (String.valueOf(row.getClassName()).endsWith("ListView")) break;
                    sw = findCheckable(row);
                    if (sw != null) break;
                    row = row.getParent();
                }
                if (sw == null) continue;
                if (sw.isChecked()) return ALREADY_ON;
                if (!sw.isEnabled()) return FAILED;   // USB chua cam vao PC
                // Bam vao hang (muc danh sach); khong duoc thi bam cong tac / tieu de
                AccessibilityNodeInfo[] targets = {row, sw, title.getParent(), title};
                for (AccessibilityNodeInfo n : targets) {
                    if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return CLICKED;
                }
                return FAILED;
            }
        }
        return NOT_FOUND;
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
