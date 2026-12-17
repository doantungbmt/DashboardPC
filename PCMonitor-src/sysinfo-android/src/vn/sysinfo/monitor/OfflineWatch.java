package vn.sysinfo.monitor;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Sau khi app tu thoat vi mat ket noi PC: moi phut thu goi service tren PC, tra loi lai thi mo dashboard.
 * Bo sung cho AutoStart (chi chay khi co su kien USB/nguon sac), vd PC thuc day tu Sleep
 * ma cap USB khong doi trang thai. Mo dashboard (onResume) thi tu huy.
 */
public class OfflineWatch extends BroadcastReceiver {
    static final long EVERY_MS = 60000;
    private static final int MAX_CANDIDATES = 4;

    private static PendingIntent pending(Context c) {
        return PendingIntent.getBroadcast(c, 0, new Intent(c, OfflineWatch.class), 0);
    }

    static void arm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.setRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + EVERY_MS,
                EVERY_MS, pending(c));
    }

    static void disarm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(pending(c));
    }

    @Override
    public void onReceive(Context ctx, Intent i) {
        final Context c = ctx.getApplicationContext();
        SharedPreferences p = c.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
        final String manual = p.getString(MainActivity.KEY_HOST, "");
        final String last = p.getString(MainActivity.KEY_LAST, "");
        final int port = p.getInt(MainActivity.KEY_PORT, MainActivity.DEFAULT_PORT);
        // Tu dong do tim ma khong cam PC: khong co gi de goi (cam lai thi AutoStart mo app)
        if (manual.length() == 0 && !UsbTether.hostConnected(UsbTether.currentState(c))) return;
        final PendingResult r = goAsync();
        new Thread("offline-watch") {
            @Override
            public void run() {
                try {
                    Set<String> cand = new LinkedHashSet<String>();
                    if (manual.length() > 0) cand.add(manual);
                    else {
                        if (last.length() > 0) cand.add(last);
                        for (String ip : Poller.arpHosts()) if (cand.size() < MAX_CANDIDATES) cand.add(ip);
                    }
                    for (String ip : cand) {
                        if (Poller.isServer(ip, port, 1000)) {
                            Log.i(UsbTether.TAG, "OfflineWatch: PC " + ip + ":" + port + " tra loi lai -> mo dashboard");
                            disarm(c);
                            MainActivity.launch(c);
                            return;
                        }
                    }
                } finally {
                    r.finish();
                }
            }
        }.start();
    }
}
