package pl.ruview.c3;

/** State shared between the background service and the screen. */
final class Hub {
    static final MotionEstimator MOTION = new MotionEstimator();
    static volatile boolean running;
    static volatile RvFrame frame;
    static volatile long frameAt;
    static volatile long received, lost;
    static volatile double rate;
    static volatile String message = "";

    private Hub() {}
}
