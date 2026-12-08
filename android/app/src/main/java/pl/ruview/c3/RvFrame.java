package pl.ruview.c3;

/** Parser for RuView ADR-018 raw CSI frames. */
public final class RvFrame {
    public final int node, freqMhz, rssi, noise;
    public final long sequence;
    public final float[] amplitude;

    private RvFrame(int node, int freqMhz, long sequence, int rssi, int noise, float[] amplitude) {
        this.node = node;
        this.freqMhz = freqMhz;
        this.sequence = sequence;
        this.rssi = rssi;
        this.noise = noise;
        this.amplitude = amplitude;
    }

    private static long le(byte[] b, int off, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v |= (long) (b[off + i] & 0xFF) << (8 * i);
        return v;
    }

    /** Returns null for anything that is not a complete, valid frame. */
    public static RvFrame parse(byte[] b, int len) {
        if (b == null || len < 20 || len > b.length || le(b, 0, 4) != 0xC5110001L) return null;
        int antennas = b[5] & 0xFF;
        int subcarriers = (int) le(b, 6, 2);
        int pairs = antennas * subcarriers;
        if (pairs == 0 || pairs > 512 || len < 20 + pairs * 2) return null;
        float[] amp = new float[pairs];
        for (int k = 0; k < pairs; k++) {
            amp[k] = (float) Math.hypot(b[20 + 2 * k], b[21 + 2 * k]);
        }
        return new RvFrame(b[4] & 0xFF, (int) le(b, 8, 4), le(b, 12, 4), b[16], b[17], amp);
    }
}
