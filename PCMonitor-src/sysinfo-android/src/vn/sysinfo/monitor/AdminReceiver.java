package vn.sysinfo.monitor;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Quyen "quan tri thiet bi" CHI de tat (khoa) man hinh khi app tu thoat vi mat ket noi PC lau
 * (app thuong tren Android 5 khong co cach nao khac de tat man hinh ngay).
 * Chinh sach duy nhat: force-lock (res/xml/device_admin.xml). Nguoi dung phai tu bam "Kich hoat".
 */
public class AdminReceiver extends DeviceAdminReceiver {

    static ComponentName component(Context c) {
        return new ComponentName(c, AdminReceiver.class);
    }

    private static DevicePolicyManager dpm(Context c) {
        return (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    static boolean active(Context c) {
        DevicePolicyManager d = dpm(c);
        return d != null && d.isAdminActive(component(c));
    }

    /** Tat man hinh ngay. false = chua duoc cap quyen (hoac bi thu hoi). */
    static boolean lockNow(Context c) {
        if (!active(c)) return false;
        try {
            dpm(c).lockNow();
            return true;
        } catch (SecurityException e) {
            Log.w(UsbTether.TAG, "lockNow bi tu choi: " + e);
            return false;
        }
    }

    /** Man hinh he thong hoi nguoi dung cap quyen. */
    static Intent requestIntent(Context c) {
        return new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(c))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Chỉ dùng để tắt màn hình khi mất kết nối PC " + MainActivity.OFFLINE_EXIT_MS / 60000
                                + " phút (PC tắt hoặc ngủ). App không đặt mật khẩu, không xoá dữ liệu.");
    }
}
