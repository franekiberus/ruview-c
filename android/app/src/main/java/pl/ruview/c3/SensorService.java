package pl.ruview.c3;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Background receiver: listens on UDP 5005 (the board can send straight to this
 * phone) and also subscribes to the board with the access code. Keeps running
 * with the screen off, shows its state in a notification.
 */
public final class SensorService extends Service {
    static final String ACTION_STOP = "pl.ruview.c3.STOP";
    static final String EXTRA_DEVICE = "device";
    static final String EXTRA_CODE = "code";
    private static final int LISTEN_PORT = 5005, BOARD_PORT = 5006;
    private static final String CH_STATE = "state", CH_ALERT = "alert";

    private volatile boolean stop;
    private volatile DatagramSocket socket;
    private Thread worker;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private NotificationManager notifications;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;      // already running

        notifications = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        notifications.createNotificationChannel(new NotificationChannel(CH_STATE,
                "Stan czujnika", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(CH_ALERT,
                "Wykryty ruch", NotificationManager.IMPORTANCE_DEFAULT));
        Notification first = build("Uruchamianie…");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, first);
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ruview:cpu");
        cpu.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        wifi = wm.createWifiLock(Build.VERSION.SDK_INT >= 29
                ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ruview:wifi");
        wifi.acquire();

        String device = intent.getStringExtra(EXTRA_DEVICE);
        String code = intent.getStringExtra(EXTRA_CODE);
        Hub.running = true;
        Hub.message = "";
        Hub.received = 0;
        Hub.lost = 0;
        Hub.frame = null;
        worker = new Thread(() -> run(device == null ? "" : device.trim(), code == null ? "" : code.trim()));
        worker.start();
        return START_NOT_STICKY;
    }

    private void run(String device, String code) {
        byte[] subscribe = ("RVSUB " + code).getBytes(StandardCharsets.US_ASCII);
        try (DatagramSocket s = new DatagramSocket(null)) {
            socket = s;
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(LISTEN_PORT));
            s.setSoTimeout(500);
            InetAddress board = device.isEmpty() || code.isEmpty() ? null : InetAddress.getByName(device);
            byte[] buf = new byte[1500];
            long lastSub = 0, lastNote = 0, lastAlert = -60000, windowStart = SystemClock.elapsedRealtime();
            long windowCount = 0, previous = -1;
            boolean wasMoving = false;
            while (!stop) {
                long now = SystemClock.elapsedRealtime();
                if (board != null && now - lastSub >= 3000) {
                    s.send(new DatagramPacket(subscribe, subscribe.length, board, BOARD_PORT));
                    lastSub = now;
                }
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    RvFrame f = RvFrame.parse(buf, p.getLength());
                    if (f != null && f.sequence != previous) {
                        if (previous >= 0 && f.sequence > previous + 1) Hub.lost += f.sequence - previous - 1;
                        previous = f.sequence;
                        Hub.received++;
                        windowCount++;
                        Hub.MOTION.feed(f.amplitude, f.rssi, now);
                        Hub.frame = f;
                        Hub.frameAt = now;
                    }
                } catch (SocketTimeoutException ignored) {
                    // no data in this window
                }
                now = SystemClock.elapsedRealtime();
                if (now - windowStart >= 1000) {
                    Hub.rate = windowCount * 1000.0 / (now - windowStart);
                    windowStart = now;
                    windowCount = 0;
                }
                boolean moving = Hub.MOTION.moving(now);
                if (moving && !wasMoving && now - lastAlert >= 30000) {
                    lastAlert = now;
                    notifications.notify(2, alert());
                }
                wasMoving = moving;
                if (now - lastNote >= 1000) {
                    lastNote = now;
                    notifications.notify(1, build(summary(now)));
                }
            }
        } catch (IOException e) {
            Hub.message = "Błąd UDP: " + e.getMessage()
                    + (e instanceof java.net.BindException ? " (port 5005 zajęty)" : "");
        } finally {
            socket = null;
            Hub.running = false;
            stopSelf();
        }
    }

    private String summary(long now) {
        if (now - Hub.frameAt > 3000 || Hub.frame == null) return "Brak danych z płytki";
        String state = Hub.MOTION.calibrating() ? "kalibracja"
                : !Hub.MOTION.calibrated() ? "nieskalibrowany"
                : Hub.MOTION.moving(now) ? "RUCH" : "spokój";
        return String.format(Locale.US, "%s · RSSI %d dBm · %.0f ramek/s", state, Hub.frame.rssi, Hub.rate);
    }

    private PendingIntent open() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification build(String text) {
        PendingIntent stopIntent = PendingIntent.getService(this, 1,
                new Intent(this, SensorService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Zatrzymaj", stopIntent).build();
        return new Notification.Builder(this, CH_STATE)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("RuView-C3")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open())
                .addAction(stopAction)
                .build();
    }

    private Notification alert() {
        return new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("Wykryto ruch")
                .setContentText("Sygnał zmienił się względem pustego pokoju")
                .setAutoCancel(true)
                .setContentIntent(open())
                .build();
    }

    @Override
    public void onDestroy() {
        stop = true;
        DatagramSocket s = socket;
        if (s != null) s.close();
        if (cpu != null && cpu.isHeld()) cpu.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        Hub.running = false;
        super.onDestroy();
    }
}
