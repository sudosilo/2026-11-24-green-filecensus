// BLUE PHONE EDIT
package app.filecensus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * Watches the fleet server for checkpoints: steps only Blue may do, posted by a Claude session.
 * Each new one becomes a loud notification that opens the Control tab.
 */
public class Watch extends Service {

    static final String QUIET = "watch";
    static final String LOUD = "checkpoints";
    static final int ONGOING = 41;

    private volatile boolean running;
    private Thread loop;
    private final Set<String> seen = new HashSet<>();

    public static void start(Context c) {
        Intent i = new Intent(c, Watch.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void stop(Context c) { c.stopService(new Intent(c, Watch.class)); }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel q = new NotificationChannel(QUIET, "Checkpoint watch", NotificationManager.IMPORTANCE_MIN);
            q.setDescription("Shows that FileCensus is watching for checkpoints");
            nm.createNotificationChannel(q);
            NotificationChannel l = new NotificationChannel(LOUD, "Checkpoints", NotificationManager.IMPORTANCE_HIGH);
            l.setDescription("A Claude session needs you to do a step by hand");
            l.enableVibration(true);
            nm.createNotificationChannel(l);
        }
    }

    private PendingIntent openControl(int code) {
        Intent i = new Intent(this, MainActivity.class).putExtra("view", "control")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification ongoing(int open) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, QUIET) : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle(open > 0 ? open == 1 ? "A checkpoint is waiting" : "Checkpoints are waiting" : "Watching for checkpoints")
                .setContentText("Tap to open Control")
                .setColor(0xFF1084D0)
                .setOngoing(true)
                .setContentIntent(openControl(0))
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        channels(this);
        if (Build.VERSION.SDK_INT >= 34) startForeground(ONGOING, ongoing(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(ONGOING, ongoing(0));
        if (!running) {
            running = true;
            loop = new Thread(this::run, "filecensus-watch");
            loop.start();
        }
        return START_STICKY;
    }

    private void run() {
        Fleet f = Fleet.get(this);
        long lastRegister = 0;
        while (running) {
            try {
                if (f.enabled()) {
                    if (System.currentTimeMillis() - lastRegister > 10 * 60000) { f.registerMachine(); lastRegister = System.currentTimeMillis(); }
                    Fleet.Reply r = f.request("GET", "/v1/checkpoints?state=open", null, false);
                    if (r.code == 200) {
                        JSONArray list = new JSONObject(r.body).optJSONArray("checkpoints");
                        int n = list == null ? 0 : list.length();
                        NotificationManager nm = getSystemService(NotificationManager.class);
                        Set<String> now = new HashSet<>();
                        for (int i = 0; i < n; i++) {
                            JSONObject cp = list.getJSONObject(i);
                            String id = cp.optString("id");
                            now.add(id);
                            if (seen.add(id)) alert(nm, cp);
                        }
                        for (String id : new HashSet<>(seen)) if (!now.contains(id)) { seen.remove(id); if (nm != null) nm.cancel(id.hashCode()); }
                        if (nm != null) nm.notify(ONGOING, ongoing(n));
                    }
                }
            } catch (Exception ignored) { }
            try { Thread.sleep(10000); } catch (InterruptedException e) { return; }
        }
    }

    private void alert(NotificationManager nm, JSONObject cp) {
        if (nm == null) return;
        String steps = cp.optString("steps");
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, LOUD) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(cp.optString("title", "Checkpoint"))
                .setContentText(steps.isEmpty() ? "Tap to open Control" : steps)
                .setStyle(new Notification.BigTextStyle().bigText(steps))
                .setColor(0xFF1084D0)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setContentIntent(openControl(cp.optString("id").hashCode()));
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
        nm.notify(cp.optString("id").hashCode(), b.build());
    }

    @Override
    public void onDestroy() {
        running = false;
        if (loop != null) loop.interrupt();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
