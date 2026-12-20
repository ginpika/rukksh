package cc.ginpika.rukksh.ai.knowledge.web;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Opt-in local Chrome fixture, no external website, API keys or workspace data. */
@EnabledIfEnvironmentVariable(named = "RUKKSH_BROWSER_TEST", matches = "true")
class BrowserFramesIntegrationTest {
    @Test void videoAudioIsOptInAndFollowsThePlayersVolumeAndMute() throws Exception {
        int rate = 48000;
        var wav = ByteBuffer.allocate(44 + 2 * rate).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes()).putInt(36 + 2 * rate).put("WAVEfmt ".getBytes()).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2)
                .putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(rate * 2);
        for (int i = 0; i < rate; i++) wav.putShort((short) (10000 * Math.sin(2 * Math.PI * 440 * i / rate)));
        byte[] html = """
                <title>Media</title><video loop src="data:audio/wav;base64,%s"></video>
                <button style="position:fixed;inset:0" onclick="toggle()">Play or mute</button>
                <script>
                  const video = document.querySelector('video')
                  video.volume = 0.5
                  function toggle() {
                    if (video.paused) video.play()
                    else video.muted = !video.muted
                  }
                </script>
                """.formatted(Base64.getEncoder().encodeToString(wav.array())).getBytes(StandardCharsets.UTF_8);
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/";
        http.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, html.length);
            try (var output = exchange.getResponseBody()) { output.write(html); }
        });
        http.start();
        var service = new WebBrowserService(new WebUrlPolicy() {
            @Override public String validate(String raw) {
                if (!url.equals(raw)) throw new IllegalArgumentException("Fixture only");
                return raw;
            }
        }, new ObjectMapper(), System.getenv().getOrDefault("RUKKSH_WEB_EXECUTABLE_PATH", ""), true);
        try {
            String owner = "human:test";
            String id = service.openForUser(owner, new WebDtos.OpenBrowserRequest(null, url, null, true)).browserId();
            var click = new WebDtos.Command(id, "click", null, null, null, 0, 100, 100);
            assertThrows(IllegalArgumentException.class, () -> service.watch("human:other", id, true));
            try (var legacy = service.watch(owner, id); var live = service.watch(owner, id, true)) {
                service.interactAsUser(owner, id, click, true);
                assertTrue(audioPeak(live, 4000) > 4500);
                assertEquals(0, audioPeak(legacy, 300));
                service.interactAsUser(owner, id, click, true);
                // Only drain packets already dispatched before the player processed the click.
                for (int i = 0; i < 10 && live.nextPacket(0) != null; i++) { }
                assertEquals(0, audioPeak(live, 400));
                service.interactAsUser(owner, id, click, true);
                assertTrue(audioPeak(live, 3000) > 4500);
            }
            // Re-attaching to a playing page must not require another play event.
            try (var resumed = service.watch(owner, id, true)) {
                assertTrue(audioPeak(resumed, 3000) > 4500);
            }
        } finally {
            service.close();
            http.stop(0);
        }
    }

    private int audioPeak(BrowserFrames.Reader reader, long timeoutMs) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        int peak = 0;
        while (System.nanoTime() < end) {
            var packet = reader.nextPacket(100);
            if (packet == null || !packet.audio()) continue;
            var samples = ByteBuffer.wrap(packet.data()).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(48000, samples.getInt());
            assertEquals(1, samples.getInt());
            while (samples.hasRemaining()) peak = Math.max(peak, Math.abs(samples.getShort()));
            assertTrue(peak <= 5100, "player volume was ignored");
            if (peak > 4500) break;
        }
        return peak;
    }

    @Test void animationContinuesBetweenInputsAndUnwatchedTabReturnsToSnapshots() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/";
        http.createContext("/", exchange -> {
            byte[] html = """
                    <title>Animation</title><style>
                    body { height: 10000px } div { width: 120px; height: 120px; background: teal;
                    position: fixed; animation: slide 1.2s linear infinite alternate }
                    @keyframes slide { to { transform: translateX(900px) } }
                    </style><div></div><a style="position:fixed;top:300px;left:0;width:300px;height:100px"
                      href="/next" target="_blank"><span style="display:block;height:100%">Next page</span></a>
                    <script>window.open('/next', '_blank')</script>
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, html.length);
            try (var output = exchange.getResponseBody()) { output.write(html); }
        });
        http.createContext("/next", exchange -> {
            byte[] html = """
                    <title>Destination</title>
                    <button style="width:300px;height:100px" onclick="window.open('/', '_blank')">Return</button>
                    <script>setTimeout(() => {
                      document.title = 'Video';
                      document.body.append('请登录，以便我们确认你不是聊天机器人');
                    }, 500)</script>
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, html.length);
            try (var output = exchange.getResponseBody()) { output.write(html); }
        });
        http.start();
        var service = new WebBrowserService(new WebUrlPolicy() {
            @Override public String validate(String raw) {
                if (!url.equals(raw) && !(url + "next").equals(raw)) throw new IllegalArgumentException("Fixture only");
                return raw;
            }
        }, new ObjectMapper(), System.getenv().getOrDefault("RUKKSH_WEB_EXECUTABLE_PATH", ""), true);
        try {
            String owner = "human:test";
            var tab = service.openForUser(owner, new WebDtos.OpenBrowserRequest(null, url, null, true));
            String id = tab.browserId();
            var wheel = new WebDtos.Command(id, "scroll", null, null, null, 0, 640, 400, 0d, 10d);
            assertThrows(IllegalArgumentException.class, () -> service.watch("human:other", id));
            long before = measure(service, owner, id, wheel, false);
            try (var reader = service.watch(owner, id)) {
                byte[] first = reader.next(4000);
                assertNotNull(first);
                assertEquals(0xff, first[0] & 255);
                assertEquals(0xd8, first[1] & 255);
                long start = System.nanoTime();
                int changes = 0;
                while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2)) {
                    byte[] frame = reader.next(500);
                    if (frame != null && !Arrays.equals(frame, first)) changes++;
                    first = frame;
                }
                assertTrue(changes >= 5, "no continuous animation");
                long after = measure(service, owner, id, wheel, true);
                System.out.printf("Changed frames in 2s: %d. Median scroll service time: %d ms -> %d ms%n",
                        changes, before, after);
                try (var second = service.watch(owner, id)) {
                    assertNotNull(second.next(1000));
                }
                var metadata = new CompletableFuture<WebDtos.BrowserEvent>();
                var unsubscribe = service.subscribe(owner, event -> {
                    if ("metadata".equals(event.kind()) && "Video".equals(event.title())) metadata.complete(event);
                });
                var click = new WebDtos.Command(id, "click", null, null, null, 0, 100, 350);
                var destination = service.interactAsUser(owner, id, click, true);
                assertEquals("click", destination.lastAction());
                var settled = metadata.get(5, TimeUnit.SECONDS);
                assertEquals(url + "next", settled.url());
                assertTrue(settled.blocked());
                assertNull(settled.screenshot());
                unsubscribe.run();
                service.interactAsUser(owner, id, new WebDtos.Command(id, "click", null, null, null, 0, 100, 50), true);
                var tabs = service.liveViews(owner);
                assertEquals(1, tabs.size());
                assertEquals(id, tabs.getFirst().browserId());
                assertEquals("Animation", tabs.getFirst().title());
            }
            assertNotNull(service.interactAsUser(owner, id, wheel, true).screenshot());
        } finally {
            service.close();
            http.stop(0);
        }
    }

    @Test void viewportResizeUpdatesScreencastAndScreenshotDimensions() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/";
        http.createContext("/", exchange -> {
            byte[] html = "<title>Resize</title><body style='margin:0;background:#fff'><div style='height:100vh'>ok</div></body>"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, html.length);
            try (var output = exchange.getResponseBody()) { output.write(html); }
        });
        http.start();
        var service = new WebBrowserService(new WebUrlPolicy() {
            @Override public String validate(String raw) {
                if (!url.equals(raw)) throw new IllegalArgumentException("Fixture only");
                return raw;
            }
        }, new ObjectMapper(), System.getenv().getOrDefault("RUKKSH_WEB_EXECUTABLE_PATH", ""), true);
        try {
            String owner = "human:test";
            var tab = service.openForUser(owner, new WebDtos.OpenBrowserRequest(null, url, null, true, 862, 645));
            var openedImg = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(tab.screenshot())));
            System.out.printf("Opened screenshot: %dx%d%n", openedImg.getWidth(), openedImg.getHeight());
            assertEquals(862, openedImg.getWidth());
            assertEquals(645, openedImg.getHeight());
            try (var reader = service.watch(owner, tab.browserId())) {
                byte[] initial = null;
                long initEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (System.nanoTime() < initEnd) {
                    byte[] candidate = reader.next(300);
                    if (candidate == null) continue;
                    var img = ImageIO.read(new ByteArrayInputStream(candidate));
                    System.out.printf("Initial frame: %dx%d%n", img.getWidth(), img.getHeight());
                    if (img.getWidth() == 862 && img.getHeight() == 645) {
                        initial = candidate;
                        break;
                    }
                }
                assertNotNull(initial, "expected calibrated initial frame matching 862x645 viewport");

                var updated = service.updateViewport(owner, tab.browserId(), 1440, 835, true);
                assertNotNull(updated.screenshot());
                var updatedShot = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(updated.screenshot())));
                assertEquals(1440, updatedShot.getWidth());
                assertEquals(835, updatedShot.getHeight());
                byte[] resized = null;
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (System.nanoTime() < end) {
                    byte[] next = reader.next(300);
                    if (next == null) continue;
                    var img = ImageIO.read(new ByteArrayInputStream(next));
                    System.out.printf("Resized frame: %dx%d%n", img.getWidth(), img.getHeight());
                    if (img.getWidth() == 1440 && img.getHeight() == 835) {
                        resized = next;
                        break;
                    }
                }
                assertNotNull(resized, "expected screencast frame matching resized 1440x835 viewport");
                // Also verify subsequent CDP screencast frames after interaction stay 1440x835 (not clipped by chrome inset).
                service.interactAsUser(owner, tab.browserId(),
                        new WebDtos.Command(tab.browserId(), "scroll", null, null, null, 0, 100, 100, 0d, 10d), true);
                byte[] scrolled = reader.next(1500);
                if (scrolled != null) {
                    var scrolledImg = ImageIO.read(new ByteArrayInputStream(scrolled));
                    System.out.printf("After scroll frame: %dx%d%n", scrolledImg.getWidth(), scrolledImg.getHeight());
                    assertEquals(1440, scrolledImg.getWidth());
                    assertEquals(835, scrolledImg.getHeight());
                }
            }
        } finally {
            service.close();
            http.stop(0);
        }
    }

    private long measure(WebBrowserService service, String owner, String id, WebDtos.Command wheel, boolean live) {
        long[] times = new long[15];
        for (int i = 0; i < times.length; i++) {
            long start = System.nanoTime();
            var result = service.interactAsUser(owner, id, wheel, live);
            times[i] = System.nanoTime() - start;
            if (live && result != null) assertNull(result.screenshot());
            if (!live) assertNotNull(result.screenshot());
        }
        Arrays.sort(times);
        return TimeUnit.NANOSECONDS.toMillis(times[times.length / 2]);
    }
}
