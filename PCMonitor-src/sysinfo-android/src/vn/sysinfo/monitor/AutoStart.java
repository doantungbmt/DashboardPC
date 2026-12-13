package vn.sysinfo.monitor;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/**
 * Tu dong, khong can thao tac:
 *  - Dien thoai khoi dong xong -> mo dashboard.
 *  - PC vua bat len / vua cam cap -> sang man hinh, mo dashboard
 *    (MainActivity se tu bat chia se ket noi USB qua TetherClicker).
 *
 * Nhan biet "PC vua bat" bang 2 tin hieu:
 *  - USB_STATE: tu "rut" sang "cam" (da rut lau hon REPLUG_MS).
 *  - ACTION_POWER_CONNECTED khi cap USB dang noi voi may tinh: PC tat ma cong USB van cap dien
 *    thi dien thoai KHONG thay rut cap (USB_STATE giu nguyen, van RNDIS), chi thay mat nguon sac
 *    luc PC tat va co nguon lai luc PC bat (log 07/12/2026 00:06 va 18:23).
 */
public class AutoStart extends BroadcastReceiver {
    private static final String TAG = UsbTether.TAG;

    /** Rut lau hon ngan nay moi tinh la PC tat/bat lai; ngan hon la USB tu doi che do
     *  (vd luc bat/tat tethering) -> khong mo lai app. */
    static final long REPLUG_MS = 3000;

    private static boolean lastConn;
    private static long disconnectedAt;

    /** Dashboard dang mo bao trang thai USB hien tai. Sau khi app vua cai lai / process vua tao lai,
     *  lastConn = false se lam lan doi che do USB ke tiep (vd luc tat/bat lai tethering) bi tuong la cam moi. */
    static void sync(boolean conn) {
        lastConn = conn;
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)) {
            lastConn = UsbTether.hostConnected(UsbTether.currentState(c));
            Log.i(TAG, "AutoStart: dien thoai khoi dong xong -> mo dashboard");
            MainActivity.launch(c);
        } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
            Intent s = UsbTether.currentState(c);
            boolean pc = s != null && s.getBooleanExtra("connected", false);   // cap du lieu, khong phai cu sac
            Log.i(TAG, "AutoStart: co nguon sac lai, USB " + extras(s) + (pc ? " -> PC vua bat, mo dashboard" : " -> bo qua"));
            if (pc) MainActivity.launch(c);
        } else if (UsbTether.ACTION_USB_STATE.equals(a)) {
            boolean conn = UsbTether.hostConnected(i);
            long now = SystemClock.elapsedRealtime();
            boolean open = conn && !lastConn && now - disconnectedAt > REPLUG_MS;
            if (conn != lastConn)
                Log.i(TAG, "AutoStart: USB " + extras(i) + (open ? " -> cam moi, mo dashboard" : ""));
            if (open) MainActivity.launch(c);
            if (!conn && lastConn) disconnectedAt = now;
            lastConn = conn;
        }
    }

    private static String extras(Intent s) {
        if (s == null) return "?";
        return "connected=" + s.getBooleanExtra("connected", false)
                + " configured=" + s.getBooleanExtra("configured", false)
                + " rndis=" + s.getBooleanExtra("rndis", false);
    }
}
