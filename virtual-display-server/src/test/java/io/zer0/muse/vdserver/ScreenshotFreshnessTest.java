package io.zer0.muse.vdserver;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ScreenshotFreshnessTest {
    @Test
    public void ordinaryCaptureUsesOnlyPositiveNonfutureTimestampsWithinTheCacheWindow() {
        ScreenshotFreshness display = new ScreenshotFreshness();
        long generation = display.generation();
        assertTrue(display.accepts(generation, 100, 130, 30));
        assertFalse(display.accepts(generation, 99, 130, 30));
        assertFalse(display.accepts(generation, 0, 30, 30));
        assertFalse(display.accepts(generation, 131, 130, 30));
    }

    @Test
    public void completedLaunchRejectsOldRequestsAndAllFramesThroughTheCompletionBoundary() {
        ScreenshotFreshness display = new ScreenshotFreshness();
        long oldGeneration = display.generation();
        display.beginLaunch();
        long newGeneration = display.generation();
        assertFalse(display.canCapture());
        assertFalse(display.accepts(newGeneration, 160, 170, 30));

        display.finishLaunch(200, true);
        assertTrue(display.canCapture());
        assertFalse(display.accepts(oldGeneration, 201, 201, 30));
        assertFalse(display.accepts(newGeneration, 199, 201, 30));
        assertFalse(display.accepts(newGeneration, 200, 201, 30));
        assertTrue(display.accepts(newGeneration, 201, 201, 30));
    }

    @Test
    public void failedLaunchDoesNotPublishUntilAConfirmedLaunchOnTheSameDisplay() {
        ScreenshotFreshness display = new ScreenshotFreshness();
        ScreenshotFreshness otherDisplay = new ScreenshotFreshness();
        display.beginLaunch();
        display.finishLaunch(200, false);
        assertFalse(display.canCapture());
        assertFalse(display.accepts(display.generation(), 201, 202, 30));
        assertTrue(otherDisplay.accepts(otherDisplay.generation(), 201, 202, 30));

        display.beginLaunch();
        display.finishLaunch(220, true);
        assertFalse(display.accepts(display.generation(), 201, 222, 30));
        assertTrue(display.accepts(display.generation(), 221, 222, 30));

        display.beginLaunch();
        display.finishLaunch(219, true);
        assertFalse(display.canCapture());
    }
}
