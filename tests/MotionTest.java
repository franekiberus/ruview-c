import pl.ruview.c3.MotionEstimator;

public class MotionTest {
    static long seed = 12345;
    static float rnd() { seed = (seed * 6364136223846793005L + 1442695040888963407L); return ((seed >>> 33) % 1000) / 1000f; }
    static float[] frame(float noise, float gain) {
        float[] a = new float[64];
        for (int i = 0; i < 64; i++) a[i] = gain * (20 + 5 * (float) Math.sin(i * 0.3) + noise * rnd());
        return a;
    }
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); }

    public static void main(String[] args) {
        MotionEstimator m = new MotionEstimator();
        long t = 0;
        check(!m.calibrated() && !m.moving(t), "starts uncalibrated");
        m.startCalibration(t);
        for (int i = 0; i < 300; i++, t += 50) m.feed(frame(0.3f, 1f), -50, t);
        check(m.calibrated() && !m.calibrating(), "calibrated after 10 s");
        for (int i = 0; i < 100; i++, t += 50) m.feed(frame(0.3f, 1f + 0.5f * rnd()), -50, t);
        check(!m.moving(t), "quiet room with gain drift stays quiet");
        for (int i = 0; i < 40; i++, t += 50) m.feed(frame(14f, 1f), -55 - (i % 5), t);
        check(m.moving(t) && m.level() > 0.3f, "strong channel change detected");
        for (int i = 0; i < 100; i++, t += 50) m.feed(frame(0.3f, 1f), -50, t);
        check(!m.moving(t), "returns to quiet");
        m.feed(new float[64], -50, t);
        System.out.println("Motion: OK");
    }
}
