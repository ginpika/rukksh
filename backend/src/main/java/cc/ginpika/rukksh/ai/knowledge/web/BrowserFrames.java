package cc.ginpika.rukksh.ai.knowledge.web;

import com.google.gson.JsonObject;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Page;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** One Chromium screencast per watched page. Only the Playwright worker touches CDP. */
public final class BrowserFrames implements AutoCloseable {
    private final CDPSession cdp;
    private final List<Reader> readers = new ArrayList<>();
    private final BiConsumer<Integer, Integer> onFrameDimensions;
    private BrowserAudio audio;
    private byte[] latest;
    private int maxWidth;
    private int maxHeight;
    private boolean stopped;

    BrowserFrames(Page page) {
        this(page, 1280, 800, null);
    }

    BrowserFrames(Page page, int width, int height) {
        this(page, width, height, null);
    }

    BrowserFrames(Page page, int width, int height, BiConsumer<Integer, Integer> onFrameDimensions) {
        this.maxWidth = width;
        this.maxHeight = height;
        this.onFrameDimensions = onFrameDimensions;
        cdp = page.context().newCDPSession(page);
        try {
            cdp.on("Page.screencastFrame", this::frame);
            startScreencast(width, height);
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    private void startScreencast(int width, int height) {
        JsonObject options = new JsonObject();
        options.addProperty("format", "jpeg");
        options.addProperty("quality", 75);
        options.addProperty("maxWidth", width);
        options.addProperty("maxHeight", height);
        cdp.send("Page.startScreencast", options);
    }

    void resize(int width, int height) {
        if (stopped || (this.maxWidth == width && this.maxHeight == height)) return;
        this.maxWidth = width;
        this.maxHeight = height;
        this.latest = null;
        try {
            cdp.send("Page.stopScreencast");
            startScreencast(width, height);
        } catch (RuntimeException error) {
            stopped = true;
        }
    }

    void push(byte[] jpeg) {
        if (stopped || jpeg == null || jpeg.length == 0) return;
        latest = jpeg;
        for (Reader reader : readers) reader.offer(new Packet(jpeg, false));
    }

    private void frame(JsonObject event) {
        if (stopped) return;
        try {
            latest = Base64.getDecoder().decode(event.get("data").getAsString());
            for (Reader reader : readers) reader.offer(new Packet(latest, false));
            JsonObject ack = new JsonObject();
            ack.add("sessionId", event.get("sessionId"));
            cdp.send("Page.screencastFrameAck", ack);
            if (onFrameDimensions != null && event.has("metadata")) {
                var meta = event.getAsJsonObject("metadata");
                if (meta != null && meta.has("deviceWidth") && meta.has("deviceHeight")) {
                    int dw = (int) Math.round(meta.get("deviceWidth").getAsDouble());
                    int dh = (int) Math.round(meta.get("deviceHeight").getAsDouble());
                    if (dw > 0 && dh > 0 && (dw != maxWidth || dh != maxHeight)) {
                        onFrameDimensions.accept(dw, dh);
                    }
                }
            }
        } catch (RuntimeException error) {
            stopped = true;
        }
    }

    Reader subscribe(boolean withAudio) {
        readers.removeIf(reader -> reader.closed);
        if (stopped || readers.size() >= 8) throw new IllegalStateException("当前网页的实时画面暂不可用");
        Reader reader = new Reader(withAudio);
        readers.add(reader);
        if (latest != null) reader.offer(new Packet(latest, false));
        if (withAudio && audio == null) {
            audio = new BrowserAudio(cdp, bytes -> {
                var packet = new Packet(bytes, true);
                for (Reader target : readers) if (target.withAudio) target.offer(packet);
            });
        }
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
        if (audio != null && readers.stream().noneMatch(reader -> reader.withAudio)) {
            audio.close();
            audio = null;
        }
        return !stopped && !readers.isEmpty();
    }

    @Override public void close() {
        stopped = true;
        readers.forEach(Reader::close);
        readers.clear();
        latest = null;
        if (audio != null) audio.close();
        try { cdp.send("Page.stopScreencast"); } catch (RuntimeException ignored) { }
        try { cdp.detach(); } catch (RuntimeException ignored) { }
    }

    public record Packet(byte[] data, boolean audio) {}

    /** Keep the newest JPEG and a short audio window without blocking Playwright. */
    public static final class Reader implements AutoCloseable {
        private final ArrayBlockingQueue<Packet> queue = new ArrayBlockingQueue<>(10);
        private final boolean withAudio;
        private volatile boolean closed;

        private Reader(boolean withAudio) { this.withAudio = withAudio; }

        private void offer(Packet packet) {
            if (!packet.audio()) queue.removeIf(p -> !p.audio());
            if (queue.offer(packet)) return;
            for (Packet old : queue) {
                if (old.audio() && queue.remove(old)) break;
            }
            queue.offer(packet);
        }

        public boolean isClosed() { return closed; }

        public byte[] next(long timeoutMillis) throws InterruptedException {
            Packet packet = nextPacket(timeoutMillis);
            return packet == null ? null : packet.data();
        }

        public Packet nextPacket(long timeoutMillis) throws InterruptedException {
            return queue.poll(timeoutMillis, TimeUnit.MILLISECONDS);
        }

        @Override public void close() { closed = true; }
    }
}
