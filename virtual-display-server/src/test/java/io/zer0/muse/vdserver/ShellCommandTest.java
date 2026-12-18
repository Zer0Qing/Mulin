package io.zer0.muse.vdserver;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class ShellCommandTest {
    @Test
    public void stalledOutputTimesOutAndKillsTheProcess() {
        FakeProcess process = new FakeProcess(true, 0);
        ShellCommand.Result result = ShellCommand.run(300, () -> process);
        assertTrue(result.timedOut);
        assertFalse(result.succeeded());
        assertFalse(process.isAlive());
    }

    @Test
    public void emptyOutputWithNonzeroExitIsAFailure() {
        FakeProcess process = new FakeProcess(false, 7);
        ShellCommand.Result result = ShellCommand.run(1_000, () -> process);
        assertFalse(result.timedOut);
        assertFalse(result.succeeded());
        assertEquals(7, result.exitCode);
    }

    private static final class FakeProcess extends Process {
        private final boolean stalled;
        private final int code;
        private final CountDownLatch stopped = new CountDownLatch(1);

        FakeProcess(boolean stalled, int code) {
            this.stalled = stalled;
            this.code = code;
            if (!stalled) stopped.countDown();
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream getInputStream() {
            if (!stalled) return new ByteArrayInputStream(new byte[0]);
            return new InputStream() {
                @Override public int read() {
                    try {
                        stopped.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return -1;
                }
            };
        }
        @Override public int waitFor() throws InterruptedException { stopped.await(); return code; }
        @Override public int exitValue() {
            if (isAlive()) throw new IllegalThreadStateException();
            return code;
        }
        @Override public void destroy() { stopped.countDown(); }
        @Override public boolean isAlive() { return stopped.getCount() > 0; }
    }
}
