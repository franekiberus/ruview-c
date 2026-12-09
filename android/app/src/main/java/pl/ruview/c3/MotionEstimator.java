package pl.ruview.c3;

/**
 * Detects change in the Wi-Fi channel between a calibrated "quiet" baseline
 * and now. It reports movement near the radio path only: no people count, no
 * positions, no vital signs.
 */
public final class MotionEstimator {
    public static final long CALIBRATION_MS = 10000;
    private static final double MOVING_SCORE = 4.0;
    private static final long HOLD_MS = 2000;

    private final float[] rssiWindow = new float[50];
    private int rssiCount, rssiIndex, frames, calSamples;
    private float[] previous;
    private double smooth, calSum, calSumSq, mean, spread, score;
    private boolean calibrating, calibrated;
    private long calStart, lastMotion = -1;

    public synchronized void startCalibration(long now) {
        calibrating = true;
        calStart = now;
        calSum = 0;
        calSumSq = 0;
        calSamples = 0;
    }

    public synchronized void feed(float[] amp, int rssi, long now) {
        rssiWindow[rssiIndex] = rssi;
        rssiIndex = (rssiIndex + 1) % rssiWindow.length;
        if (rssiCount < rssiWindow.length) rssiCount++;

        double level = 0;
        for (float a : amp) level += a;
        level /= amp.length;
        if (level < 1e-3) return;                 // empty or invalid frame

        if (previous == null || previous.length != amp.length) {
            previous = new float[amp.length];
            for (int i = 0; i < amp.length; i++) previous[i] = (float) (amp[i] / level);
            return;
        }
        double delta = 0;                         // gain-independent change per frame
        for (int i = 0; i < amp.length; i++) {
            float v = (float) (amp[i] / level);
            delta += Math.abs(v - previous[i]);
            previous[i] = v;
        }
        delta /= amp.length;
        smooth = frames++ == 0 ? delta : smooth + 0.2 * (delta - smooth);

        if (calibrating) {
            calSum += smooth;
            calSumSq += smooth * smooth;
            calSamples++;
            if (now - calStart >= CALIBRATION_MS) {
                calibrating = false;
                if (calSamples >= 20) {
                    mean = calSum / calSamples;
                    spread = Math.sqrt(Math.max(0, calSumSq / calSamples - mean * mean));
                    calibrated = true;
                    lastMotion = -1;
                }
            }
        }
        if (calibrated) {
            score = Math.max(0, (smooth - mean) / Math.max(spread, 0.05 * mean + 1e-3));
            if (score >= MOVING_SCORE) lastMotion = now;
        }
    }

    public synchronized boolean calibrating() { return calibrating; }
    public synchronized boolean calibrated() { return calibrated; }

    public synchronized float calibrationProgress(long now) {
        return calibrating ? Math.min(1f, (now - calStart) / (float) CALIBRATION_MS) : 0f;
    }

    /** 0 = as quiet as the baseline; 1 = very strong change. */
    public synchronized float level() { return (float) Math.min(1.0, score / 12.0); }

    public synchronized boolean moving(long now) {
        return calibrated && lastMotion >= 0 && now - lastMotion < HOLD_MS;
    }

    public synchronized float rssiVariance() {
        if (rssiCount < 2) return 0;
        double m = 0, s = 0;
        for (int i = 0; i < rssiCount; i++) m += rssiWindow[i];
        m /= rssiCount;
        for (int i = 0; i < rssiCount; i++) s += (rssiWindow[i] - m) * (rssiWindow[i] - m);
        return (float) (s / rssiCount);
    }
}
