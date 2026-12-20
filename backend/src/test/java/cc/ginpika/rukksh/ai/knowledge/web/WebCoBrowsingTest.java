package cc.ginpika.rukksh.ai.knowledge.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.ginpika.rukksh.web.controller.WebSnapshotController;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonObject;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.BoundingBox;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Covers bidirectional Playwright co-browsing, sharing ACLs, live SSE events, and HTTP endpoints. */
class WebCoBrowsingTest {
    private WebBrowserService service;
    private Browser browser;
    private final List<Page> pages = new ArrayList<>();
    private final List<BrowserContext> contexts = new ArrayList<>();

    @BeforeEach void setUp() {
        WebUrlPolicy policy = new WebUrlPolicy() {
            @Override public String validate(String url) {
                if (url == null || !url.startsWith("https://fixture.test/"))
                    throw new IllegalArgumentException("Fixture URL only");
                return url;
            }
        };
        service = new WebBrowserService(policy, new ObjectMapper(), "", true);
        browser = mock(Browser.class);
        when(browser.isConnected()).thenReturn(true);
        when(browser.newContext(any(Browser.NewContextOptions.class))).thenAnswer(invocation -> {
            BrowserContext context = mock(BrowserContext.class);
            Page page = mock(Page.class);
            Locator body = mock(Locator.class);
            Locator refTarget = mock(Locator.class);
            Mouse mouse = mock(Mouse.class);
            Keyboard keyboard = mock(Keyboard.class);
            AtomicReference<String> url = new AtomicReference<>("about:blank");
            when(context.newPage()).thenReturn(page);
            when(page.url()).thenAnswer(call -> url.get());
            when(page.title()).thenReturn("Co-Browse Fixture");
            when(page.locator("body")).thenReturn(body);
            when(page.locator(startsWith("[data-rukksh-ref="))).thenReturn(refTarget);
            when(refTarget.count()).thenReturn(1);
            BoundingBox box = new BoundingBox();
            box.x = 200; box.y = 120; box.width = 80; box.height = 40;
            when(refTarget.boundingBox()).thenReturn(box);
            when(refTarget.evaluate(anyString())).thenReturn("阅读全文");
            when(page.mouse()).thenReturn(mouse);
            when(page.keyboard()).thenReturn(keyboard);
            when(body.innerText()).thenReturn("Fixture co-browse body text");
            when(page.evaluate(anyString(), any())).thenReturn(List.of());
            when(page.screenshot(any())).thenReturn(new byte[]{1, 2, 3});
            when(page.navigate(anyString(), any())).thenAnswer(call -> {
                url.set(call.getArgument(0));
                return null;
            });
            pages.add(page);
            contexts.add(context);
            return context;
        });
        ReflectionTestUtils.setField(service, "browser", browser);
    }

    @AfterEach void tearDown() { service.close(); }

    @Test void onlyYouTubeContentReadsMayPostJsonFromTheirOwnOrigin() {
        var policy = new WebUrlPolicy();
        Request req = mock(Request.class);
        Frame frame = mock(Frame.class);
        String origin = "https://www.youtube.com";
        String api = origin + "/youtubei/v1/";
        when(req.frame()).thenReturn(frame);
        when(frame.url()).thenReturn(origin + "/results?search_query=video");
        when(req.method()).thenReturn("POST");
        when(req.resourceType()).thenReturn("fetch");
        when(req.headers()).thenReturn(Map.of("origin", origin, "content-type", "application/json; charset=UTF-8"));
        for (String path : List.of("guide", "browse", "search", "player", "next", "navigation/resolve_url")) {
            when(req.url()).thenReturn(api + path + "?prettyPrint=false");
            assertTrue(policy.allowsRequest(req), path);
        }
        for (String url : List.of(api + "comment/create_comment", api + "account", api + "like/like",
                api + "log_event", api + "search/other", api + "search%2Fother", "https://example.org/youtubei/v1/search",
                "http://www.youtube.com/youtubei/v1/search", "https://www.youtube.com:8443/youtubei/v1/search")) {
            when(req.url()).thenReturn(url);
            assertFalse(policy.allowsRequest(req), url);
        }
        when(req.url()).thenReturn(api + "search");
        when(frame.url()).thenReturn("https://example.org/");
        assertFalse(policy.allowsRequest(req));
        when(frame.url()).thenReturn(origin + "/");
        when(req.headers()).thenReturn(Map.of("origin", "https://example.org", "content-type", "application/json"));
        assertFalse(policy.allowsRequest(req));
        when(req.headers()).thenReturn(Map.of("origin", origin, "content-type", "application/x-www-form-urlencoded"));
        assertFalse(policy.allowsRequest(req));
        when(req.headers()).thenReturn(Map.of("origin", origin, "content-type", "application/json"));
        when(req.isNavigationRequest()).thenReturn(true);
        assertFalse(policy.allowsRequest(req));
        when(req.isNavigationRequest()).thenReturn(false);
        when(req.method()).thenReturn("DELETE");
        assertFalse(policy.allowsRequest(req));
        when(req.method()).thenReturn("GET");
        assertTrue(policy.allowsRequest(req));
    }

    @Test void navigationRetriesObservationOnlyAndStillReportsActualInputErrors() {
        var tab = service.openForUser("human:dev",
                new WebDtos.OpenBrowserRequest(null, "https://fixture.test/docs", null, true));
        Page page = pages.getFirst();
        BrowserContext context = contexts.getFirst();
        when(page.context()).thenReturn(context);
        when(context.newCDPSession(page)).thenReturn(mock(CDPSession.class));
        doAnswer(call -> { Thread.sleep(5); return null; }).when(page).waitForTimeout(anyDouble());
        // watch starts a worker calling page.waitForTimeout. Finish stubbing the shared page first.
        var navigating = new PlaywrightException("Execution context was destroyed, most likely because of a navigation");
        when(page.title()).thenThrow(navigating).thenReturn("Next page");
        when(page.evaluate(anyString())).thenReturn("Next content");
        var click = new WebDtos.Command(null, "click", null, null, null, null, 50, 60);
        var events = new CopyOnWriteArrayList<WebDtos.BrowserEvent>();
        var unsubscribe = service.subscribe("human:dev", events::add);
        try (var reader = service.watch("human:dev", tab.browserId())) {
            var result = service.interactAsUser("human:dev", tab.browserId(), click, true);
            assertEquals("Next page", result.title());
            verify(page.mouse()).click(eq(50d), eq(60d), any());
            assertEquals(1, events.size());
            assertEquals("Next page", events.getFirst().title());

            // The very same exception during dispatch must not be treated as a completed action.
            Mouse mouse = page.mouse();
            doThrow(navigating).when(mouse).click(eq(50d), eq(60d), any());
            assertThrows(IllegalStateException.class,
                    () -> service.interactAsUser("human:dev", tab.browserId(), click, true));
            verify(mouse, times(2)).click(eq(50d), eq(60d), any());
            assertEquals(1, events.size());
        } finally { unsubscribe.run(); }
    }

    @Test void sharedCastKeepsOnlyNewestFrameAndStopsAfterLastReader() throws Exception {
        var tab = service.openForUser("human:dev",
                new WebDtos.OpenBrowserRequest(null, "https://fixture.test/docs", null, true));
        Page page = pages.getFirst();
        BrowserContext context = contexts.getFirst();
        CDPSession cdp = mock(CDPSession.class);
        when(page.context()).thenReturn(context);
        when(context.newCDPSession(page)).thenReturn(cdp);
        var listener = new AtomicReference<Consumer<JsonObject>>();
        doAnswer(call -> { listener.set(call.getArgument(1)); return null; })
                .when(cdp).on(eq("Page.screencastFrame"), any());
        doAnswer(call -> { Thread.sleep(5); return null; }).when(page).waitForTimeout(anyDouble());
        assertThrows(IllegalArgumentException.class, () -> service.watch("human:other", tab.browserId()));
        try (var first = service.watch("human:dev", tab.browserId());
             var second = service.watch("human:dev", tab.browserId())) {
            verify(cdp).send(eq("Page.startScreencast"), any());
            Mouse mouse = page.mouse();
            // Deliver the events on the same thread as the real Playwright callback.
            doAnswer(call -> {
                for (String data : List.of("AA==", "AQID")) {
                    var event = new JsonObject();
                    event.addProperty("data", data);
                    event.addProperty("sessionId", 12);
                    listener.get().accept(event);
                }
                return null;
            }).when(mouse).move(100, 120);
            service.interactAsUser("human:dev", tab.browserId(),
                    new WebDtos.Command(null, "move", null, null, null, null, 100, 120), true);
            verify(cdp, times(2)).send(eq("Page.screencastFrameAck"), any());
            assertArrayEquals(new byte[]{1,2,3}, first.next(100));
            assertArrayEquals(new byte[]{1,2,3}, second.next(100));
            assertNull(second.next(1));
            var wheel = new WebDtos.Command(null, "scroll", null, null, null, null, 20, 50, 0d, 200d);
            assertNull(service.interactAsUser("human:dev", tab.browserId(), wheel, true).screenshot());
            verify(cdp).send(eq("Input.dispatchMouseEvent"), any());
            verify(page, times(1)).screenshot(any());
            verify(page, times(1)).evaluate(anyString(), any());
        }
        verify(cdp, timeout(1000)).detach();
        verify(cdp).send("Page.stopScreencast");
    }

    @Test void userOpenedSharedTabIsVisibleToAgentAndToggleRevokesAccess() {
        List<WebDtos.BrowserEvent> events = new CopyOnWriteArrayList<>();
        Runnable unsub = service.subscribe("human:dev", events::add);
        try {
            var opened = service.openForUser("human:dev",
                    new WebDtos.OpenBrowserRequest(null, "https://fixture.test/docs", null, true));
            assertEquals("user", opened.ownerKind());
            assertTrue(opened.shared());
            assertNotNull(opened.screenshot());

            // Agent can see user-opened shared tab with openedBy="user" and operate it live.
            var tabs = service.tabs("agent:builtin:chat-1", "chat-1");
            assertEquals(1, tabs.size());
            assertEquals(opened.browserId(), tabs.getFirst().browserId());
            assertEquals("user", tabs.getFirst().openedBy());

            var agentClick = service.command("agent:builtin:chat-1", "chat-1",
                    new WebDtos.Command(opened.browserId(), "click", null, "r1234abcd-0", null, 0, null, null), false);
            assertEquals(opened.browserId(), agentClick.browserId());
            // Agent did not request screenshot in tool return, so tool return omits screenshot while SSE receives it.
            assertNull(agentClick.screenshot());

            var clickEvent = events.stream().filter(e -> "click".equals(e.action())).findFirst().orElseThrow();
            assertEquals("agent", clickEvent.actor());
            assertEquals("builtin", clickEvent.agentId());
            assertEquals(240.0, clickEvent.x());
            assertEquals(140.0, clickEvent.y());
            assertTrue(clickEvent.detail().contains("阅读全文"));
            assertNotNull(clickEvent.screenshot());

            // Turning sharing off immediately hides the tab from the Agent.
            var unshared = service.updateSharing("human:dev", opened.browserId(), false, null);
            assertFalse(unshared.shared());
            assertTrue(service.tabs("agent:builtin:chat-1", "chat-1").isEmpty());
            assertThrows(IllegalArgumentException.class, () -> service.command("agent:builtin:chat-1", "chat-1",
                    new WebDtos.Command(opened.browserId(), "read", null, null, null, 0, null, null), false));

            // Turning sharing back on restores Agent access.
            service.updateSharing("human:dev", opened.browserId(), true, null);
            assertEquals(1, service.tabs("agent:builtin:chat-1", "chat-1").size());
        } finally {
            unsub.run();
        }
    }

    @Test void userCanObserveAndControlAgentTabAndNoScreenshotWithoutSubscribers() {
        // Without subscribers, Agent actions never capture screenshots.
        var agentTab = service.command("agent:researcher:chat-9", "chat-9",
                new WebDtos.Command(null, "open", "https://fixture.test/paper", null, null, 0, null, null), false);
        verify(pages.getFirst(), never()).screenshot(any());

        List<WebDtos.BrowserEvent> devEvents = new CopyOnWriteArrayList<>();
        List<WebDtos.BrowserEvent> otherEvents = new CopyOnWriteArrayList<>();
        Runnable unsubDev = service.subscribe("human:dev", devEvents::add);
        Runnable unsubOther = service.subscribe("human:other", otherEvents::add);
        try {
            // Human sees Agent-opened tab in liveViews.
            var live = service.liveViews("human:dev");
            assertEquals(1, live.size());
            assertEquals("agent", live.getFirst().ownerKind());
            assertEquals("researcher", live.getFirst().agentId());

            // Human can interact directly with the Agent's tab (click, scroll, reload, forward, close).
            var clicked = service.interactAsUser("human:dev", agentTab.browserId(),
                    new WebDtos.Command(agentTab.browserId(), "click", null, null, null, 0, 320, 220));
            assertEquals("user", clicked.lastActor());
            assertEquals(320.0, clicked.lastX());
            assertEquals(220.0, clicked.lastY());

            service.interactAsUser("human:dev", agentTab.browserId(),
                    new WebDtos.Command(agentTab.browserId(), "reload", null, null, null, 0, null, null));
            service.interactAsUser("human:dev", agentTab.browserId(),
                    new WebDtos.Command(agentTab.browserId(), "forward", null, null, null, 0, null, null));
            verify(pages.getFirst()).reload(any());
            verify(pages.getFirst()).goForward(any());

            // Private user tab events stay isolated from another human subscriber.
            var privateTab = service.openForUser("human:dev",
                    new WebDtos.OpenBrowserRequest(null, "https://fixture.test/private", null, false));
            assertTrue(devEvents.stream().anyMatch(e -> privateTab.browserId().equals(e.browserId())));
            assertFalse(otherEvents.stream().anyMatch(e -> privateTab.browserId().equals(e.browserId())));
            assertThrows(IllegalArgumentException.class, () -> service.interactAsUser("human:other", privateTab.browserId(),
                    new WebDtos.Command(privateTab.browserId(), "read", null, null, null, 0, null, null)));

            // Closing Agent tab via user interact returns null and emits closed event.
            assertNull(service.interactAsUser("human:dev", agentTab.browserId(),
                    new WebDtos.Command(agentTab.browserId(), "close", null, null, null, 0, null, null)));
            assertTrue(devEvents.stream().anyMatch(e -> "closed".equals(e.kind()) && agentTab.browserId().equals(e.browserId())));
        } finally {
            unsubDev.run();
            unsubOther.run();
        }
    }

    @Test void controllerExposesLiveOpenInteractSharingAndSseStreamEndpoints() throws Exception {
        var mockBrowser = mock(WebBrowserService.class);
        var controller = new WebSnapshotController(mockBrowser, mock(WebSnapshotService.class),
                mock(WebSnapshotStore.class), new ObjectMapper());
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        var sampleView = new WebDtos.LiveBrowserView("tab-1", "chat-1", "user", null, true,
                "https://fixture.test/", "Title", List.of(), false, "AQID",
                "open", "打开 https://fixture.test/", "user", null, null, 1000L);
        when(mockBrowser.liveViews("human:local-dev")).thenReturn(List.of(sampleView));
        when(mockBrowser.openForUser(eq("human:local-dev"), any())).thenReturn(sampleView);
        when(mockBrowser.interactAsUser(eq("human:local-dev"), eq("tab-1"), any())).thenReturn(null);
        when(mockBrowser.updateSharing("human:local-dev", "tab-1", false, "chat-1")).thenReturn(
                new WebDtos.LiveBrowserView("tab-1", "chat-1", "user", null, false,
                        "https://fixture.test/", "Title", List.of(), false, "AQID",
                        "sharing", "已切换为仅自己可见", "user", null, null, 2000L));
        when(mockBrowser.updateViewport("human:local-dev", "tab-1", 960, 640, true)).thenReturn(
                new WebDtos.LiveBrowserView("tab-1", "chat-1", "user", null, true,
                        "https://fixture.test/", "Title", List.of(), false, null,
                        "open", "打开 https://fixture.test/", "user", null, null, 1000L, 960, 640));
        when(mockBrowser.subscribe(eq("human:local-dev"), any())).thenReturn(() -> {});

        mvc.perform(get("/api/web/browser/live").requestAttr(SsoInterceptor.ATTR, SsoUser.dev()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].browserId").value("tab-1"))
                .andExpect(jsonPath("$[0].shared").value(true));

        mvc.perform(post("/api/web/browser/open").requestAttr(SsoInterceptor.ATTR, SsoUser.dev())
                        .contentType("application/json")
                        .content("{\"url\":\"https://fixture.test/\",\"shared\":true,\"viewportWidth\":960,\"viewportHeight\":640}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.browserId").value("tab-1"));

        mvc.perform(post("/api/web/browser/tab-1/interact").requestAttr(SsoInterceptor.ATTR, SsoUser.dev())
                        .contentType("application/json")
                        .content("{\"action\":\"close\"}"))
                .andExpect(status().isOk())
                .andExpect(content().string("null"));

        mvc.perform(patch("/api/web/browser/tab-1/sharing").requestAttr(SsoInterceptor.ATTR, SsoUser.dev())
                        .contentType("application/json")
                        .content("{\"shared\":false,\"chatSessionId\":\"chat-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shared").value(false));

        mvc.perform(patch("/api/web/browser/tab-1/viewport?streaming=true").requestAttr(SsoInterceptor.ATTR, SsoUser.dev())
                        .contentType("application/json")
                        .content("{\"width\":960,\"height\":640}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewportWidth").value(960))
                .andExpect(jsonPath("$.viewportHeight").value(640));

        mvc.perform(get("/api/web/browser/stream").requestAttr(SsoInterceptor.ATTR, SsoUser.dev()))
                .andExpect(request().asyncStarted());
    }

    @Test void viewportSyncUpdatesPageScreencastAndCoordinateBoundsWithoutReplacingActor() throws Exception {
        var opened = service.openForUser("human:dev",
                new WebDtos.OpenBrowserRequest(null, "https://fixture.test/docs", null, true, 900, 620));
        assertEquals(900, opened.viewportWidth());
        assertEquals(620, opened.viewportHeight());

        Page page = pages.getFirst();
        BrowserContext context = contexts.getFirst();
        CDPSession cdp = mock(CDPSession.class);
        when(page.context()).thenReturn(context);
        when(context.newCDPSession(page)).thenReturn(cdp);
        doAnswer(call -> { Thread.sleep(5); return null; }).when(page).waitForTimeout(anyDouble());

        // Non-streaming resize updates Playwright viewport and captures a fresh screenshot.
        var resized = service.updateViewport("human:dev", opened.browserId(), 1440, 900, false);
        assertEquals(1440, resized.viewportWidth());
        assertEquals(900, resized.viewportHeight());
        assertNotNull(resized.screenshot());
        assertEquals("open", resized.lastAction());
        verify(page).setViewportSize(1440, 900);

        // Coordinates beyond old 1280x800 are now valid inside the resized 1440x900 viewport.
        service.interactAsUser("human:dev", opened.browserId(),
                new WebDtos.Command(opened.browserId(), "click", null, null, null, 0, 1400, 860));
        verify(page.mouse()).click(eq(1400d), eq(860d), any());

        // Streaming resize restarts CDP screencast and also pushes a fresh screenshot for static pages.
        try (var reader = service.watch("human:dev", opened.browserId())) {
            var liveResized = service.updateViewport("human:dev", opened.browserId(), 390, 720, true);
            assertEquals(390, liveResized.viewportWidth());
            assertEquals(720, liveResized.viewportHeight());
            assertNotNull(liveResized.screenshot());
            assertArrayEquals(new byte[]{1, 2, 3}, reader.next(200));
            verify(page).setViewportSize(390, 720);
            verify(cdp, times(1)).send("Page.stopScreencast");
            verify(cdp, times(2)).send(eq("Page.startScreencast"), any());
        }
    }
}
