package io.zer0.muse.vdserver;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.zer0.muse.vdproto.IVirtualDisplayService;
import io.zer0.muse.vdproto.ScreenshotFrame;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * v2.2.1 虚拟屏:服务端实现。
 *
 * 唯一持有 VirtualDisplay 强引用的地方 —— 只要本进程存活,虚拟屏不会被回收。
 * 截图走"显示屏 surface 直连 ImageReader"(无编码器、无镜像屏):创建虚拟屏时把
 * ImageReader 的 surface 直接作为显示屏输出面,requestScreenshot 抓最新一帧转 JPEG。
 *
 * 生命周期:idle watcher 15s 无调用即退出(主应用侧负责按需重启)。
 */
public final class ServerService extends IVirtualDisplayService.Stub {

    private static final long IDLE_TIMEOUT_MS = 120_000L;
    private static final long IDLE_SCAN_INTERVAL_MS = 5_000L;
    private static final long PUBLISH_INTERVAL_MS = 5_000L;
    private static final long SCREENSHOT_TIMEOUT_MS = 1_000L;
    /** 缓存帧的可用窗口：超过后调用方应视为「没有新帧」，而不是继续展示旧画面。 */
    private static final long MAX_CACHED_FRAME_AGE_NS = TimeUnit.SECONDS.toNanos(3);
    private static final long MAX_HANDOFF_TTL_MS = 5 * 60_000L;
    private static final long SHELL_TIMEOUT_MS = 10_000L;
    private static final Pattern LAUNCH_OK = Pattern.compile("(?m)^Status: ok[ \\t]*\\r?$");
    private static final int MAX_JPEG_BYTES = 900_000;
    private static final int MAX_ACTIVE_DISPLAYS = 3;

    private final DisplayManager displayManager;
    private final Map<Integer, DisplayState> displays = new HashMap<>();
    private int compatibleDisplayId = -1;

    private volatile long lastActiveAt = SystemClock.elapsedRealtime();

    public ServerService(FakeContext context) throws Exception {
        this.displayManager = createDisplayManager(context);
    }

    // ── IVirtualDisplayService 契约 ─────────────────────────────────────────

    @Override
    public synchronized int ensureDisplay(int width, int height, int dpi) {
        touch();
        int w = align16(width);
        int h = align16(height);
        DisplayState current = displays.get(compatibleDisplayId);
        if (current != null && !current.destroyRequested && w == current.width && h == current.height && dpi == current.dpi) {
            return current.id;
        }
        if (compatibleDisplayId >= 0) {
            if (!destroyDisplayLocked(compatibleDisplayId)) return -1;
        }
        DisplayState created = createDisplayLocked(w, h, dpi, "muse-vd-compat");
        if (created == null) return -1;
        compatibleDisplayId = created.id;
        Main.log("ensureDisplay " + w + "x" + h + " dpi=" + dpi + " -> id=" + created.id);
        return created.id;
    }

    @Override
    public synchronized int createDisplay(int width, int height, int dpi) {
        touch();
        int w = align16(width);
        int h = align16(height);
        if (displays.size() >= MAX_ACTIVE_DISPLAYS) {
            Main.log("createDisplay rejected: active display limit " + MAX_ACTIVE_DISPLAYS);
            return -1;
        }
        DisplayState created = createDisplayLocked(w, h, dpi, "muse-vd-agent");
        if (created == null) return -1;
        Main.log("createDisplay " + w + "x" + h + " dpi=" + dpi + " -> id=" + created.id);
        return created.id;
    }

    private DisplayState createDisplayLocked(int width, int height, int dpi, String name) {
        if (width < 320 || width > 1920 || height < 320 || height > 2560 || dpi < 120 || dpi > 640) {
            Main.log("create display rejected: invalid metrics " + width + "x" + height + " dpi=" + dpi);
            return null;
        }
        if (displays.size() >= MAX_ACTIVE_DISPLAYS) {
            Main.log("create display rejected: active display limit " + MAX_ACTIVE_DISPLAYS);
            return null;
        }
        ImageReader reader = null;
        VirtualDisplay virtualDisplay = null;
        try {
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
            virtualDisplay = displayManager.createVirtualDisplay(
                    name, width, height, dpi, reader.getSurface(), computeFlags());
            if (virtualDisplay == null || virtualDisplay.getDisplay() == null) {
                if (virtualDisplay != null) virtualDisplay.release();
                reader.close();
                return null;
            }
            int id = virtualDisplay.getDisplay().getDisplayId();
            DisplayState state = new DisplayState(id, width, height, dpi, virtualDisplay, reader);
            displays.put(id, state);
            applyImePolicy(id);
            return state;
        } catch (Throwable t) {
            Main.log("create display failed: " + t);
            try {
                if (virtualDisplay != null) virtualDisplay.release();
            } catch (Throwable cleanupError) {
                // Preserve the original creation failure; only log the exception type.
                Main.log("create display cleanup release failed: " + cleanupError.getClass().getSimpleName());
            }
            try {
                if (reader != null) reader.close();
            } catch (Throwable cleanupError) {
                // Preserve the original creation failure; only log the exception type.
                Main.log("create display cleanup reader close failed: " + cleanupError.getClass().getSimpleName());
            }
            return null;
        }
    }

    @Override
    public boolean launchApp(String packageName, int id) {
        touch();
        if (packageName == null || !packageName.matches("[a-zA-Z][a-zA-Z0-9_.]*")) return false;
        DisplayState state;
        synchronized (this) {
            state = displays.get(id);
            if (state == null || state.destroyRequested) {
                throw new IllegalStateException("display not found: " + id);
            }
            if (state.launching) return false;
            state.launching = true;
        }
        boolean dispatched = false;
        boolean confirmed = false;
        try {
            String component = resolveLauncherComponent(packageName);
            if (component == null) return false;
            synchronized (this) {
                if (displays.get(id) != state || state.destroyRequested) return false;
                state.freshness.beginLaunch();
                state.lastFrame = null;
                dispatched = true;
            }
            ShellCommand.Result result = ShellCommand.run(SHELL_TIMEOUT_MS,
                    "am", "start", "-W", "--display", Integer.toString(id),
                    "--activity-multiple-task", "-n", component);
            confirmed = result.succeeded() && LAUNCH_OK.matcher(result.output).find()
                    && !result.output.contains("Error:")
                    && !result.output.contains("Error type")
                    && !result.output.contains("Exception")
                    && !result.output.contains("Warning: Activity not started");
            Main.log("launchApp exit=" + result.exitCode + " timeout=" + result.timedOut);
            synchronized (this) {
                return confirmed && !state.destroyRequested;
            }
        } finally {
            synchronized (this) {
                if (dispatched) state.freshness.finishLaunch(System.nanoTime(), confirmed);
                state.launching = false;
                if (state.destroyRequested && !destroyDisplayLocked(id)) {
                    Main.log("Display release pending: " + id);
                }
            }
        }
    }

    @Override
    public synchronized void destroyDisplay(int id) {
        touch();
        if (!destroyDisplayLocked(id)) throw new IllegalStateException("display release pending: " + id);
    }

    private boolean destroyDisplayLocked(int id) {
        DisplayState state = displays.get(id);
        if (state == null) return true;
        state.destroyRequested = true;
        if (state.launching || !state.release()) return false;
        displays.remove(id);
        if (compatibleDisplayId == id) compatibleDisplayId = -1;
        return true;
    }

    @Override
    public synchronized boolean keepForHandoff(int id, long ttlMs) {
        DisplayState state = displays.get(id);
        if (state == null || state.destroyRequested || ttlMs <= 0) return false;
        state.handoffUntilMs = SystemClock.elapsedRealtime() + Math.min(ttlMs, MAX_HANDOFF_TTL_MS);
        return true;
    }

    @Override
    public byte[] requestScreenshot(int id) {
        try {
            return requestScreenshotFrame(id).jpeg;
        } catch (IllegalStateException e) {
            Main.log("requestScreenshot: " + e.getMessage());
            return null;
        }
    }

    @Override
    public ScreenshotFrame requestScreenshotFrame(int id) {
        touch();
        DisplayState state;
        long generation;
        synchronized (this) {
            state = displays.get(id);
            if (state == null || state.destroyRequested) {
                throw new IllegalStateException("display not found: " + id);
            }
            if (!state.freshness.canCapture()) {
                throw new IllegalStateException("no fresh frame: " + id + " (launch unconfirmed)");
            }
            generation = state.freshness.generation();
        }
        Image image = null;
        try {
            long deadline = SystemClock.uptimeMillis() + SCREENSHOT_TIMEOUT_MS;
            while (image == null && SystemClock.uptimeMillis() < deadline) {
                image = state.imageReader.acquireLatestImage();
                if (image == null) {
                    Thread.sleep(20L);
                }
            }
            if (image != null) {
                long imageTimestamp = image.getTimestamp();
                boolean eligible;
                synchronized (this) {
                    eligible = canPublishFrame(id, state, generation, imageTimestamp);
                }
                EncodedFrame encoded = eligible ? imageToJpeg(image) : null;
                if (encoded != null) {
                    Point logical = new Point();
                    state.virtualDisplay.getDisplay().getRealSize(logical);
                    ScreenshotFrame frame = new ScreenshotFrame(encoded.bytes, imageTimestamp, false,
                            image.getWidth(), image.getHeight(), logical.x, logical.y, encoded.width, encoded.height);
                    synchronized (this) {
                        if (canPublishFrame(id, state, generation, imageTimestamp)
                                && (state.lastFrame == null || imageTimestamp >= state.lastFrame.timestampNanos)) {
                            state.lastFrame = frame;
                            return frame;
                        }
                    }
                }
            }
            synchronized (this) {
                ScreenshotFrame cached = state.lastFrame;
                if (canPublishFrame(id, state, generation, cached == null ? 0L : cached.timestampNanos)
                        && cached != null) {
                    return cached.cached();
                }
                throw new IllegalStateException("no fresh frame: " + id);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("no fresh frame: " + id + " (interrupted)");
        } catch (IllegalStateException e) {
            throw e;
        } catch (Throwable t) {
            Main.log("requestScreenshotFrame failed: " + t);
            throw new IllegalStateException("no fresh frame: " + id + " (" + t + ")");
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Throwable closeError) {
                    // 关闭失败不影响已生成的帧，只记录异常类型。
                    Main.log("image close failed: " + closeError.getClass().getSimpleName());
                }
            }
        }
    }

    private boolean canPublishFrame(int id, DisplayState state, long generation, long capturedAtNanos) {
        if (displays.get(id) != state || state.destroyRequested) {
            throw new IllegalStateException("display not found: " + id);
        }
        return state.freshness.accepts(generation, capturedAtNanos, System.nanoTime(), MAX_CACHED_FRAME_AGE_NS);
    }

    @Override
    public boolean isAlive() {
        touch();
        return true;
    }

    // ── 生命周期 ────────────────────────────────────────────────────────────

    public void startIdleWatcher() {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (reapDisplaysAndCanExit()) {
                    Main.log("idle timeout, exiting");
                    System.exit(0);
                }
                handler.postDelayed(this, IDLE_SCAN_INTERVAL_MS);
            }
        }, IDLE_SCAN_INTERVAL_MS);
    }

    /**
     * 周期性重发布 binder(每 5s)。服务端空闲 15s 自退,所以重发次数有界。
     * 目的:宿主进程可能晚于服务端启动/重启(instrument/崩溃),单次广播会丢;
     * 重发让注册表在任何启动顺序下都能收敛。注意:广播不刷新 lastActiveAt。
     */
    public void startPublishLoop(String hostPackage, String handoffToken) {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                BinderHandoff.publish(ServerService.this, hostPackage, handoffToken);
                handler.postDelayed(this, PUBLISH_INTERVAL_MS);
            }
        }, 0L);
    }

    private void touch() {
        lastActiveAt = SystemClock.elapsedRealtime();
    }

    private synchronized boolean reapDisplaysAndCanExit() {
        long now = SystemClock.elapsedRealtime();
        boolean hasHandoff = false;
        for (DisplayState state : displays.values().toArray(new DisplayState[0])) {
            if (state.destroyRequested || (state.handoffUntilMs > 0 && now >= state.handoffUntilMs)) {
                destroyDisplayLocked(state.id);
            } else if (state.handoffUntilMs > now) {
                hasHandoff = true;
            }
        }
        return !hasHandoff && now - lastActiveAt > IDLE_TIMEOUT_MS;
    }

    private static final class DisplayState {
        final int id;
        final int width;
        final int height;
        final int dpi;
        final VirtualDisplay virtualDisplay;
        final ImageReader imageReader;
        final ScreenshotFreshness freshness = new ScreenshotFreshness();
        ScreenshotFrame lastFrame;
        boolean launching;
        boolean destroyRequested;
        long handoffUntilMs;

        DisplayState(int id, int width, int height, int dpi, VirtualDisplay virtualDisplay, ImageReader imageReader) {
            this.id = id;
            this.width = width;
            this.height = height;
            this.dpi = dpi;
            this.virtualDisplay = virtualDisplay;
            this.imageReader = imageReader;
        }

        boolean release() {
            try {
                virtualDisplay.release();
                imageReader.close();
                return true;
            } catch (RuntimeException e) {
                Main.log("Display release failed: " + e.getClass().getSimpleName());
                return false;
            }
        }
    }

    // ── 内部工具 ────────────────────────────────────────────────────────────

    private static DisplayManager createDisplayManager(FakeContext context) throws Exception {
        Class<?> cls = Class.forName("android.hardware.display.DisplayManager");
        try {
            java.lang.reflect.Constructor<?> ctor =
                    cls.getDeclaredConstructor(android.content.Context.class);
            ctor.setAccessible(true);
            return (DisplayManager) ctor.newInstance(context);
        } catch (NoSuchMethodException notFound) {
            Class<?> globalCls = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object global = globalCls.getMethod("getInstance").invoke(null);
            java.lang.reflect.Constructor<?> ctor =
                    cls.getDeclaredConstructor(android.content.Context.class, globalCls);
            ctor.setAccessible(true);
            return (DisplayManager) ctor.newInstance(context, global);
        }
    }

    /**
     * flags 按版本加。部分位值是 @SystemApi(不在公共 SDK jar 中,编译期不可引用),
     * 这里用与 framework 一致的位字面量;PUBLIC/PRESENTATION/OWN_CONTENT_ONLY 走公共常量。
     */
    private static int computeFlags() {
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | (1 << 6)   // SUPPORTS_TOUCH
                | (1 << 7)   // ROTATES_WITH_CONTENT
                | (1 << 8);  // DESTROY_CONTENT_ON_REMOVAL
        if (Build.VERSION.SDK_INT >= 33) {
            flags |= (1 << 10)  // TRUSTED
                    | (1 << 11) // OWN_DISPLAY_GROUP
                    | (1 << 12) // ALWAYS_UNLOCKED
                    | (1 << 13); // TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 34) {
            flags |= (1 << 14)  // OWN_FOCUS
                    | (1 << 15); // DEVICE_DISPLAY_GROUP
        }
        return flags;
    }

    /** 虚拟屏 IME 策略设为 LOCAL(键盘显示在虚拟屏上);失败仅记日志。 */
    private static void applyImePolicy(int id) {
        try {
            Class<?> windowManagerGlobal = Class.forName("android.view.WindowManagerGlobal");
            Object windowManagerService = windowManagerGlobal.getMethod("getWindowManagerService").invoke(null);
            java.lang.reflect.Method target = null;
            for (java.lang.reflect.Method method : windowManagerService.getClass().getMethods()) {
                String name = method.getName();
                if (("setDisplayImePolicy".equals(name) || "setShouldShowIme".equals(name))
                        && method.getParameterTypes().length == 2) {
                    target = method;
                    if ("setDisplayImePolicy".equals(name)) {
                        break;
                    }
                }
            }
            if (target == null) {
                return;
            }
            if ("setDisplayImePolicy".equals(target.getName())) {
                // WindowManagerPolicyConstants.DISPLAY_IME_POLICY_LOCAL = 1
                target.invoke(windowManagerService, id, 1);
            } else {
                target.invoke(windowManagerService, id, true);
            }
        } catch (Throwable t) {
            Main.log("applyImePolicy skipped: " + t);
        }
    }

    private static int align16(int value) {
        return (value + 15) / 16 * 16;
    }

    private static String resolveLauncherComponent(String packageName) {
        ShellCommand.Result result = ShellCommand.run(SHELL_TIMEOUT_MS,
                "cmd", "package", "resolve-activity", "--brief", packageName);
        if (!result.succeeded()) {
            Main.log("resolveLauncherComponent exit=" + result.exitCode + " timeout=" + result.timedOut);
            return null;
        }
        for (String line : result.output.split("\r?\n")) {
            String component = line.trim();
            if (component.startsWith(packageName + "/") && component.matches("[a-zA-Z0-9_.]+/[a-zA-Z0-9_.$]+")) {
                return component;
            }
        }
        return null;
    }

    private static final class EncodedFrame {
        final byte[] bytes;
        final int width;
        final int height;

        EncodedFrame(byte[] bytes, int width, int height) {
            this.bytes = bytes;
            this.width = width;
            this.height = height;
        }
    }

    private static byte[] compress(Bitmap bitmap, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return out.toByteArray();
    }

    /** RGBA_8888 ImageReader 帧 → JPEG 字节(含 rowStride padding 处理与体积护栏)。 */
    private static EncodedFrame imageToJpeg(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        int width = image.getWidth();
        int height = image.getHeight();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadding = rowStride - pixelStride * width;
        Bitmap padded = Bitmap.createBitmap(
                width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
        padded.copyPixelsFromBuffer(plane.getBuffer());
        Bitmap cropped = Bitmap.createBitmap(padded, 0, 0, width, height);
        if (cropped != padded) {
            padded.recycle();
        }
        try {
            // 从高往低退：模型要靠这张图认按钮和数字，一上来就压到 80 对细笔画偏糊
            final byte[][] encoded = new byte[1][];
            JpegQualityLadder.chooseQuality(
                    quality -> {
                        encoded[0] = compress(cropped, quality);
                        return encoded[0].length;
                    },
                    MAX_JPEG_BYTES);
            if (encoded[0].length <= MAX_JPEG_BYTES) {
                return new EncodedFrame(encoded[0], cropped.getWidth(), cropped.getHeight());
            }
            // 质量退到底还超限：接着缩尺寸。不能把超限帧直接回给客户端 ——
            // Binder 单事务上限约 1MB，塞过去是事务失败而不是"慢一点"，
            // 而客户端只会把异常当成"屏失效"去重建兼容屏，然后同样失败。
            final Bitmap[] holder = new Bitmap[1];
            try {
                final float scale = JpegQualityLadder.chooseScale(
                        size -> {
                            // 探针每档调一次，上一张不回收就漏 native 内存
                            if (holder[0] != null && holder[0] != cropped) {
                                holder[0].recycle();
                            }
                            holder[0] = scaleOf(cropped, size);
                            encoded[0] = compress(
                                    holder[0],
                                    JpegQualityLadder.QUALITIES[JpegQualityLadder.QUALITIES.length - 1]);
                            return encoded[0].length;
                        },
                        MAX_JPEG_BYTES);
                if (scale <= 0f) {
                    // 怎么缩都超限：按契约返回 null（协议注释写的就是"超时/失败返回 null"），
                    // 让客户端明确知道"这帧拿不到"，而不是收一个注定失败的事务。
                    Main.log("screenshot dropped: still " + encoded[0].length
                            + " bytes after the whole ladder (cap " + MAX_JPEG_BYTES + ")");
                    return null;
                }
                Main.log("screenshot downscaled to " + (int) (scale * 100) + "% to fit "
                        + MAX_JPEG_BYTES + " bytes");
                return new EncodedFrame(encoded[0], holder[0].getWidth(), holder[0].getHeight());
            } finally {
                if (holder[0] != null && holder[0] != cropped) {
                    holder[0].recycle();
                }
            }
        } finally {
            cropped.recycle();
        }
    }

    /** 按系数等比缩小（最低质量仍超限时用；缩完再编一次）。 */
    private static Bitmap scaleOf(Bitmap src, float scale) {
        if (scale >= 1f) {
            return src;
        }
        int w = Math.max(1, Math.round(src.getWidth() * scale));
        int h = Math.max(1, Math.round(src.getHeight() * scale));
        return Bitmap.createScaledBitmap(src, w, h, true);
    }
}
