package io.zer0.muse.vdserver;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

final class ShellCommand {
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;

    static final class Result {
        final int exitCode;
        final boolean timedOut;
        final String output;

        Result(int exitCode, boolean timedOut, String output) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.output = output;
        }

        boolean succeeded() {
            return !timedOut && exitCode == 0;
        }
    }

    static Result run(long timeoutMs, String... command) {
        return run(timeoutMs, () -> new ProcessBuilder(command).redirectErrorStream(true).start());
    }

    interface Starter {
        Process start() throws IOException;
    }

    static Result run(long timeoutMs, Starter starter) {
        AtomicReference<Process> running = new AtomicReference<>();
        AtomicBoolean stopped = new AtomicBoolean();
        FutureTask<Result> task = new FutureTask<>(() -> {
            Process process = starter.start();
            running.set(process);
            try {
                if (stopped.get()) throw new InterruptedException("Command was cancelled");
                process.getOutputStream().close();
                try (InputStream stream = process.getInputStream()) {
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int size;
                    while ((size = stream.read(buffer)) != -1) {
                        output.write(buffer, 0, Math.min(size, MAX_OUTPUT_BYTES - output.size()));
                    }
                    return new Result(process.waitFor(), false, output.toString("UTF-8"));
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        });
        Thread worker = new Thread(task, "muse-vd-shell");
        worker.setDaemon(true);
        worker.start();
        try {
            return task.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return new Result(-1, true, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, false, "Command interrupted");
        } catch (ExecutionException e) {
            return new Result(-1, false, "Command failed: " + e.getCause().getClass().getSimpleName());
        } finally {
            stopped.set(true);
            task.cancel(true);
            Process process = running.get();
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    private ShellCommand() {}
}
