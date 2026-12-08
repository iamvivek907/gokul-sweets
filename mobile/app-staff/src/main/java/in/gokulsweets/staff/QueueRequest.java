package in.gokulsweets.staff;

import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.util.concurrent.Future;

/** Owns one queue read so cancelling its UI also cancels the network work. */
final class QueueRequest {
    private volatile HttpURLConnection connection;
    private volatile boolean cancelled;
    private Future<?> task;

    /** Called on the UI thread when the worker has been submitted. */
    void setTask(Future<?> task) {
        this.task = task;
    }

    /** Called by the worker before starting I/O, even if the UI has already cancelled. */
    void attach(HttpURLConnection opened) throws InterruptedIOException {
        connection = opened;
        checkActive();
    }

    void checkActive() throws InterruptedIOException {
        if (cancelled) {
            throw new InterruptedIOException("Queue request cancelled");
        }
    }

    /** Called from the UI thread on replacement or when leaving the screen. */
    void cancel() {
        cancelled = true;
        if (task != null) task.cancel(true);
        HttpURLConnection opened = connection;
        if (opened != null) opened.disconnect();
    }

    /** The worker always closes its own connection, including when cancellation races with connect. */
    void release(HttpURLConnection opened) {
        connection = null;
        opened.disconnect();
    }
}
