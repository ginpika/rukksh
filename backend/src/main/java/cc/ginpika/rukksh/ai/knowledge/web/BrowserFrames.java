package cc.ginpika.rukksh.ai.knowledge.web;

import com.google.gson.JsonObject;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Page;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** One Chromium screencast per watched page. Only the Playwright worker touches CDP. */
public final class BrowserFrames implements AutoCloseable {
    private final CDPSession cdp;
    private final List<Reader> readers = new ArrayList<>();
    private byte[] latest;
    private boolean stopped;

    BrowserFrames(Page page) {
        cdp = page.context().newCDPSession(page);
        try {
            cdp.on("Page.screencastFrame", this::frame);
            JsonObject options = new JsonObject();
            options.addProperty("format", "jpeg");
            options.addProperty("quality", 75);
            options.addProperty("maxWidth", 1280);
            options.addProperty("maxHeight", 800);
            cdp.send("Page.startScreencast", options);
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    private void frame(JsonObject event) {
        if (stopped) return;
        try {
            latest = Base64.getDecoder().decode(event.get("data").getAsString());
            for (Reader reader : readers) reader.offer(latest);
            JsonObject ack = new JsonObject();
            ack.add("sessionId", event.get("sessionId"));
            cdp.send("Page.screencastFrameAck", ack);
        } catch (RuntimeException error) {
            stopped = true;
        }
    }

    Reader subscribe() {
        readers.removeIf(reader -> reader.closed);
        if (stopped || readers.size() >= 8) throw new IllegalStateException("当前网页的实时画面暂不可用");
        Reader reader = new Reader();
        readers.add(reader);
        if (latest != null) reader.offer(latest);
        return reader;
    }

    // One compositor input instead of separate mouse move and wheel round trips.
    void wheel(double x, double y, double dx, double dy) {
        JsonObject event = new JsonObject();
        event.addProperty("type", "mouseWheel");
        event.addProperty("x", x);
        event.addProperty("y", y);
        event.addProperty("deltaX", dx);
        event.addProperty("deltaY", dy);
        cdp.send("Input.dispatchMouseEvent", event);
    }

    boolean watching() {
        readers.removeIf(reader -> reader.closed);
        return !stopped && !readers.isEmpty();
    }

    @Override public void close() {
        stopped = true;
        readers.forEach(Reader::close);
        readers.clear();
        latest = null;
        try { cdp.send("Page.stopScreencast"); } catch (RuntimeException ignored) { }
        try { cdp.detach(); } catch (RuntimeException ignored) { }
    }

    /** A slow HTTP writer can never block the browser or accumulate stale frames. */
    public static final class Reader implements AutoCloseable {
        private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(1);
        private volatile boolean closed;

        private void offer(byte[] jpeg) {
            if (!queue.offer(jpeg)) {
                queue.poll();
                queue.offer(jpeg);
            }
        }

        public boolean isClosed() { return closed; }

        public byte[] next(long timeoutMillis) throws InterruptedException {
            return queue.poll(timeoutMillis, TimeUnit.MILLISECONDS);
        }

        @Override public void close() { closed = true; }
    }
}
