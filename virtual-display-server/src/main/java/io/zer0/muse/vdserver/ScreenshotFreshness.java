package io.zer0.muse.vdserver;

/**
 * 截图缓存年龄的纯判定。
 *
 * 服务端在 1 秒内拿不到新帧时会回退到最后一帧；但无限回退会让客户端把
 * 早已停止刷新的画面当成实时画面。这里把「有没有帧」「缓存多久」拆成
 * 可单测的判定，ServerService 只负责取帧与编码。
 */
public final class ScreenshotFreshness {

    public enum State {
        /** 本次确实拿到了新帧。 */
        FRESH,
        /** 没有新帧，但缓存帧仍在可接受窗口内。 */
        CACHED,
        /** 缓存帧超过可接受窗口。 */
        TOO_OLD,
        /** 从未成功编码过任何帧。 */
        NONE,
    }

    private ScreenshotFreshness() {
    }

    /**
     * @param nowMs       当前时间
     * @param capturedAtMs 缓存帧的编码时间（<=0 表示未知）
     * @param hasFrame    是否存在缓存字节
     * @param maxAgeMs    允许缓存的最大年龄
     */
    public static State classify(long nowMs, long capturedAtMs, boolean hasFrame, long maxAgeMs) {
        if (!hasFrame) return State.NONE;
        if (capturedAtMs <= 0L) return State.TOO_OLD;
        long age = nowMs - capturedAtMs;
        if (age < 0L) age = 0L;
        if (age <= maxAgeMs) {
            return age == 0L ? State.FRESH : State.CACHED;
        }
        return State.TOO_OLD;
    }
}
