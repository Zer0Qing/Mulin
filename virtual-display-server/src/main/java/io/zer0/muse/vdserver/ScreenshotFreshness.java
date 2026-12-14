package io.zer0.muse.vdserver;

/** 由同一显示对象持有，调用方在服务端锁内读写。 */
final class ScreenshotFreshness {
    private long generation;
    private long completedAtNanos;
    private boolean awaitingConfirmedLaunch;

    long generation() {
        return generation;
    }

    boolean canCapture() {
        return !awaitingConfirmedLaunch;
    }

    void beginLaunch() {
        generation++;
        awaitingConfirmedLaunch = true;
    }

    void finishLaunch(long nowNanos, boolean confirmed) {
        if (confirmed && nowNanos > completedAtNanos) {
            completedAtNanos = nowNanos;
            awaitingConfirmedLaunch = false;
        }
    }

    boolean accepts(long expectedGeneration, long capturedAtNanos, long nowNanos, long maxAgeNanos) {
        return canCapture()
                && generation == expectedGeneration
                && capturedAtNanos > completedAtNanos
                && capturedAtNanos <= nowNanos
                && nowNanos - capturedAtNanos <= maxAgeNanos;
    }
}
