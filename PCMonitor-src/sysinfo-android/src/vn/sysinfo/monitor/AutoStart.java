package vn.sysinfo.monitor;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Tu dong, khong can thao tac:
 *  - Dien thoai khoi dong xong -> mo dashboard.
 *  - PC vua bat len / vua cam cap -> sang man hinh, mo dashboard
 *    (MainActivity se tu bat chia se ket noi USB qua TetherClicker).
 */
public class AutoStart extends BroadcastReceiver {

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
            MainActivity.launch(c);
        } else if (UsbTether.ACTION_USB_STATE.equals(a)) {
            boolean conn = UsbTether.hostConnected(i);
            long now = SystemClock.elapsedRealtime();
            if (conn && !lastConn && now - disconnectedAt > REPLUG_MS) MainActivity.launch(c);
            if (!conn && lastConn) disconnectedAt = now;
            lastConn = conn;
        }
    }
}
