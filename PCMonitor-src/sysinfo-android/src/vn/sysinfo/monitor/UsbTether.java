package vn.sysinfo.monitor;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

/** Trang thai cap USB (dang cam vao PC? dang chia se ket noi USB?). */
final class UsbTether {
    static final String TAG = "PCMonitor";
    static final String ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE";

    private UsbTether() {
    }

    /** Ban tin USB_STATE hien tai (sticky broadcast), co the null. */
    static Intent currentState(Context c) {
        return c.getApplicationContext().registerReceiver(null, new IntentFilter(ACTION_USB_STATE));
    }

    /** Dang cam vao may tinh dang bat (host da cau hinh thiet bi), khong phai cu sac. */
    static boolean hostConnected(Intent s) {
        return s != null && s.getBooleanExtra("connected", false)
                && s.getBooleanExtra("configured", true);
    }

    /** USB dang o che do RNDIS = dang chia se ket noi USB. */
    static boolean rndisOn(Intent s) {
        return s != null && s.getBooleanExtra("rndis", false);
    }
}
