package cc.ginpika.rukksh.ai.knowledge.web;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Opt-in local Chrome fixture, no external website, API keys or workspace data. */
@EnabledIfEnvironmentVariable(named = "RUKKSH_BROWSER_TEST", matches = "true")
class BrowserFramesIntegrationTest {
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
                      href="/next">Next page</a>
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, html.length);
            try (var output = exchange.getResponseBody()) { output.write(html); }
        });
        http.createContext("/next", exchange -> {
            byte[] html = "<title>Destination</title><p>Arrived</p>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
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
                var click = new WebDtos.Command(id, "click", null, null, null, 0, 100, 350);
                var destination = service.interactAsUser(owner, id, click, true);
                assertEquals("click", destination.lastAction());
                assertEquals("Destination", service.liveViews(owner).getFirst().title());
            }
            assertNotNull(service.interactAsUser(owner, id, wheel, true).screenshot());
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
