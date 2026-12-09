package pl.ruview.c3;

import android.app.Activity;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int SUB_PORT = 5006;

    private EditText device, code, ssid, pass, host, port, node;
    private TextView status, live;
    private Button liveButton;
    private ChartView rssiChart, meanChart, csiChart;
    private DashView dash;
    private final MotionEstimator motion = new MotionEstimator();
    private SharedPreferences prefs;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private volatile Thread streamThread;
    private volatile DatagramSocket socket;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("cfg", MODE_PRIVATE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(p, p, p, p);

        label(root, "Połączenie z ESP32-C3");
        device = field(root, "Adres IP urządzenia", "device", "192.168.4.1", InputType.TYPE_CLASS_TEXT);
        code = field(root, "Kod dostępu (8 cyfr z portu szeregowego)", "code", "", InputType.TYPE_CLASS_NUMBER);
        label(root, "Konfiguracja");
        ssid = field(root, "Nazwa sieci Wi-Fi (2,4 GHz)", "ssid", "", InputType.TYPE_CLASS_TEXT);
        pass = field(root, "Hasło Wi-Fi", null, "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        host = field(root, "IP serwera RuView (może być puste)", "host", "", InputType.TYPE_CLASS_TEXT);
        port = field(root, "Port UDP serwera", "port", "5005", InputType.TYPE_CLASS_NUMBER);
        node = field(root, "Numer węzła (0–255)", "node", "1", InputType.TYPE_CLASS_NUMBER);

        button(root, "Zapisz w urządzeniu", v -> saveConfig());
        button(root, "Diagnostyka połączenia", v -> diagnose());
        status = label(root, "");
        dash = new DashView(this);
        root.addView(dash, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (360 * getResources().getDisplayMetrics().density)));
        refreshDash(null, 0);
        button(root, "Kalibruj pusty pokój (10 s)", v -> {
            motion.startCalibration(SystemClock.elapsedRealtime());
            refreshDash(null, SystemClock.elapsedRealtime());
        });
        liveButton = button(root, "Start podglądu", v -> {
            if (streamThread == null) startStream();
            else stopStream();
        });
        live = label(root, "Podgląd zatrzymany");

        rssiChart = chart(root, "RSSI [dBm]", 0xFF1565C0);
        meanChart = chart(root, "Średnia amplituda CSI", 0xFF2E7D32);
        csiChart = chart(root, "Amplituda na podnośnych", 0xFF6A1B9A);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        scroll.addView(root);
        setContentView(scroll);
        bindToWifi();
    }

    /* The setup AP has no internet, so Android must be told to use Wi-Fi anyway. */
    private void bindToWifi() {
        connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                connectivity.bindProcessToNetwork(network);
            }

            @Override
            public void onLost(Network network) {
                connectivity.bindProcessToNetwork(null);
            }
        };
        connectivity.requestNetwork(request, wifiCallback);
    }

    private TextView label(LinearLayout root, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setTextIsSelectable(true);
        root.addView(t);
        return t;
    }

    private EditText field(LinearLayout root, String hint, String key, String def, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setText(key == null ? def : prefs.getString(key, def));
        e.setTag(key);
        root.addView(e);
        return e;
    }

    private Button button(LinearLayout root, String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    private ChartView chart(LinearLayout root, String title, int color) {
        ChartView c = new ChartView(this, title, color);
        int h = (int) (150 * getResources().getDisplayMetrics().density);
        root.addView(c, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h));
        return c;
    }

    private static String text(EditText e) {
        return e.getText().toString().trim();
    }

    private void remember() {
        SharedPreferences.Editor ed = prefs.edit();
        for (EditText e : new EditText[]{device, code, ssid, host, port, node}) {
            ed.putString((String) e.getTag(), text(e));
        }
        ed.apply();
    }

    private void saveConfig() {
        remember();
        if (text(ssid).isEmpty()) {
            status.setText("Podaj nazwę sieci Wi-Fi.");
            return;
        }
        String address = text(device), auth = text(code);
        String body = "ssid=" + encode(ssid.getText().toString())
                + "&pass=" + encode(pass.getText().toString())
                + "&host=" + encode(text(host))
                + "&port=" + encode(text(port))
                + "&node=" + encode(text(node));
        request(address, "/config", auth, body);
    }

    private void diagnose() {
        remember();
        request(text(device), "/status", null, null);
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    private void request(String address, String path, String auth, String body) {
        status.setText("Łączenie…");
        new Thread(() -> {
            String result;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL("http://" + address + path).openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(6000);
                if (body != null) {
                    c.setRequestMethod("POST");
                    c.setRequestProperty("X-Auth", auth);
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    c.setDoOutput(true);
                    try (OutputStream o = c.getOutputStream()) {
                        o.write(body.getBytes(StandardCharsets.UTF_8));
                    }
                }
                int http = c.getResponseCode();
                InputStream in = http < 400 ? c.getInputStream() : c.getErrorStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (in != null) {
                    byte[] chunk = new byte[512];
                    for (int n; (n = in.read(chunk)) > 0; ) out.write(chunk, 0, n);
                    in.close();
                }
                result = "HTTP " + http + "\n" + out.toString("UTF-8").replace(",\"", ",\n\"");
            } catch (IOException e) {
                result = "Błąd połączenia: " + e.getMessage();
            } finally {
                if (c != null) c.disconnect();
            }
            String shown = result;
            runOnUiThread(() -> status.setText(shown));
        }).start();
    }

    private void startStream() {
        remember();
        String address = text(device);
        byte[] subscribe = ("RVSUB " + text(code)).getBytes(StandardCharsets.US_ASCII);
        rssiChart.clear();
        meanChart.clear();
        csiChart.clear();
        liveButton.setText("Stop podglądu");
        live.setText("Czekam na dane…");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Thread t = new Thread(() -> receive(address, subscribe));
        streamThread = t;
        t.start();
    }

    private void receive(String address, byte[] subscribe) {
        Thread self = Thread.currentThread();
        try (DatagramSocket s = new DatagramSocket()) {
            socket = s;
            s.setSoTimeout(500);
            InetAddress target = InetAddress.getByName(address);
            byte[] buf = new byte[1500];
            long lastSub = 0, lastData = SystemClock.elapsedRealtime(), lastDraw = 0;
            long received = 0, lost = 0, previous = -1, windowStart = lastData, windowCount = 0;
            double rate = 0;
            while (streamThread == self) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastSub >= 3000) {
                    s.send(new DatagramPacket(subscribe, subscribe.length, target, SUB_PORT));
                    lastSub = now;
                }
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(packet);
                } catch (SocketTimeoutException e) {
                    if (now - lastData > 3000) {
                        post(self, () -> live.setText(
                                "Brak danych. Sprawdź IP, kod dostępu i diagnostykę."));
                    }
                    continue;
                }
                if (!packet.getAddress().equals(target)) continue;
                RvFrame f = RvFrame.parse(buf, packet.getLength());
                if (f == null) continue;
                now = SystemClock.elapsedRealtime();
                lastData = now;
                received++;
                windowCount++;
                if (previous >= 0 && f.sequence > previous + 1) lost += f.sequence - previous - 1;
                previous = f.sequence;
                if (now - windowStart >= 1000) {
                    rate = windowCount * 1000.0 / (now - windowStart);
                    windowStart = now;
                    windowCount = 0;
                }
                if (now - lastDraw < 100) continue;   // redraw at 10 Hz
                lastDraw = now;
                float mean = 0;
                for (float a : f.amplitude) mean += a;
                mean /= f.amplitude.length;
                float meanValue = mean;
                long frameTime = now;
                motion.feed(f.amplitude, f.rssi, now);
                String info = String.format(Locale.US,
                        "Węzeł %d, %d MHz\nRSSI %d dBm, szum %d dBm\nPodnośne: %d\n"
                                + "Ramki: %d, utracone: %d, %.1f/s",
                        f.node, f.freqMhz, f.rssi, f.noise, f.amplitude.length, received, lost, rate);
                post(self, () -> {
                    live.setText(info);
                    rssiChart.push(f.rssi);
                    meanChart.push(meanValue);
                    csiChart.series(f.amplitude);
                    refreshDash(f, frameTime);
                });
            }
        } catch (IOException e) {
            post(self, () -> {
                stopStream();
                live.setText("Błąd UDP: " + e.getMessage());
            });
        }
    }

    private void refreshDash(RvFrame f, long now) {
        String state, hint, l1 = "", l2 = "";
        int color;
        if (f == null && !motion.calibrating()) {
            state = "BRAK DANYCH";
            color = 0xFF8A94A6;
            hint = "Uruchom podgląd, potem skalibruj pusty pokój";
        } else if (motion.calibrating()) {
            state = "KALIBRACJA";
            color = 0xFFF2B84B;
            hint = "Nie ruszaj się w pobliżu płytki i routera";
        } else if (!motion.calibrated()) {
            state = "NIESKALIBROWANY";
            color = 0xFF8A94A6;
            hint = "Naciśnij: Kalibruj pusty pokój";
        } else if (motion.moving(now)) {
            state = "RUCH";
            color = 0xFFEF4444;
            hint = "Zmiana sygnału względem pustego pokoju";
        } else {
            state = "SPOKÓJ";
            color = 0xFF22C55E;
            hint = "Sygnał zgodny z pustym pokojem";
        }
        float[] bars = new float[0];
        if (f != null) {
            l1 = String.format(Locale.US, "RSSI %d dBm   szum %d dBm", f.rssi, f.noise);
            l2 = String.format(Locale.US, "wariancja RSSI %.1f   zmiana CSI %.0f%%",
                    motion.rssiVariance(), motion.level() * 100);
            bars = f.amplitude;
        }
        dash.update(state, color, motion.level(), motion.calibrationProgress(now), l1, l2, hint, bars);
    }

    private void post(Thread owner, Runnable r) {
        runOnUiThread(() -> {
            if (streamThread == owner) r.run();
        });
    }

    private void stopStream() {
        streamThread = null;
        DatagramSocket s = socket;
        if (s != null) s.close();
        liveButton.setText("Start podglądu");
        live.setText("Podgląd zatrzymany");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onStop() {
        if (streamThread != null) stopStream();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        connectivity.bindProcessToNetwork(null);
        connectivity.unregisterNetworkCallback(wifiCallback);
        super.onDestroy();
    }
}
