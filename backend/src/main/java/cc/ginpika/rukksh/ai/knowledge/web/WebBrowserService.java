package cc.ginpika.rukksh.ai.knowledge.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.*;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** All Playwright objects live on one dedicated thread; HTTP and Agent threads never touch them. */
@Service
public class WebBrowserService {
    private static final Logger log = LoggerFactory.getLogger(WebBrowserService.class);
    static final int DEFAULT_VIEWPORT_WIDTH = 1280;
    static final int DEFAULT_VIEWPORT_HEIGHT = 800;
    static final int MIN_VIEWPORT_WIDTH = 320;
    static final int MAX_VIEWPORT_WIDTH = 2560;
    static final int MIN_VIEWPORT_HEIGHT = 240;
    static final int MAX_VIEWPORT_HEIGHT = 1600;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "web-browser"); t.setDaemon(true); return t;
    });
    private final WebUrlPolicy policy;
    private final ObjectMapper om;
    private final String executable;
    private final boolean headless;
    @Value("${rukksh.web.proxy-server:}") private String proxyServer = "";
    @Value("${rukksh.web.locale:zh-CN}") private String locale = "zh-CN";
    @Value("${rukksh.web.timezone:Asia/Shanghai}") private String timezone = "Asia/Shanghai";
    private String userAgent;
    private int chromeInsetHeight = -1;
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private long selectionOrder;
    private boolean pumping;
    private final Map<String, OwnedCapture> captures = new LinkedHashMap<>();
    private record Subscription(String userOwner, Consumer<WebDtos.BrowserEvent> listener) {}
    private final CopyOnWriteArrayList<Subscription> eventListeners = new CopyOnWriteArrayList<>();
    private final AtomicLong eventSeq = new AtomicLong();
    private Playwright playwright;
    private Browser browser;
    private final String readability;
    private final String extraction;

    private static class Session {
        final String id = UUID.randomUUID().toString();
        final String owner;
        String chat;
        boolean shared;
        final BrowserContext context;
        final Page page;
        BrowserFrames frames;
        long metadataDue;
        String observedUrl;
        String observedTitle;
        boolean blocked;
        int status;
        long touched = System.currentTimeMillis();
        long selected;
        String lastAction;
        String lastDetail;
        String lastActor;
        Double lastX;
        Double lastY;
        int viewportWidth;
        int viewportHeight;
        long updatedAt = System.currentTimeMillis();
        Session(String owner, String chat, boolean shared, BrowserContext context, int viewportWidth, int viewportHeight) {
            this.owner = owner; this.chat = chat; this.shared = shared; this.context = context;
            this.viewportWidth = viewportWidth; this.viewportHeight = viewportHeight;
            this.page = context.newPage();
        }
        String ownerKind() { return owner != null && owner.startsWith("human:") ? "user" : "agent"; }
        String agentId() {
            if (owner == null || !owner.startsWith("agent:")) return null;
            int second = owner.indexOf(':', 6);
            return second > 6 ? owner.substring(6, second) : owner.substring(6);
        }
    }
    private record OwnedCapture(String owner, WebDtos.Capture capture) {}

    public Runnable subscribe(Consumer<WebDtos.BrowserEvent> listener) {
        return subscribe(null, listener);
    }

    public Runnable subscribe(String userOwner, Consumer<WebDtos.BrowserEvent> listener) {
        Subscription sub = new Subscription(userOwner, listener);
        eventListeners.add(sub);
        return () -> eventListeners.remove(sub);
    }

    private boolean hasListeners() {
        return !eventListeners.isEmpty();
    }

    private void publish(Session s, WebDtos.BrowserEvent event) {
        for (var sub : eventListeners) {
            if (sub.userOwner() != null && !isHumanAccessible(s, sub.userOwner())) continue;
            try { sub.listener().accept(event); }
            catch (Exception e) { log.debug("忽略浏览器事件订阅者异常：{}", e.getMessage()); }
        }
    }

    public WebBrowserService(WebUrlPolicy policy, ObjectMapper om,
            @Value("${rukksh.web.executable-path:}") String executable,
            @Value("${rukksh.web.headless:true}") boolean headless) {
        this.policy = policy; this.om = om; this.executable = executable; this.headless = headless;
        try (var input = getClass().getResourceAsStream("/web/Readability.js")) {
            if (input == null) throw new IllegalStateException("缺少网页正文提取脚本");
            readability = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            try (var extractor = getClass().getResourceAsStream("/web/SnapshotExtract.js")) {
                if (extractor == null) throw new IllegalStateException("缺少网页结构提取脚本");
                extraction = new String(extractor.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private <T> T execute(Callable<T> task) {
        Future<T> future = worker.submit(() -> { expire(); return task.call(); });
        try { return future.get(90, TimeUnit.SECONDS); }
        catch (InterruptedException e) { future.cancel(true); Thread.currentThread().interrupt(); throw new IllegalStateException("浏览器操作已中断"); }
        catch (TimeoutException e) { future.cancel(true); throw new IllegalStateException("浏览器操作超时，请稍后刷新"); }
        catch (ExecutionException e) {
            if (e.getCause() instanceof IllegalArgumentException ex) throw ex;
            if (e.getCause() instanceof IllegalStateException ex) throw ex;
            if (e.getCause() instanceof PlaywrightException ex) {
                String detail = ex.getMessage();
                String message = detail.contains("ERR_PROXY_CONNECTION_FAILED") ? "浏览器代理无法连接，请检查代理配置后重试"
                        : detail.contains("ERR_NAME_NOT_RESOLVED") ? "无法解析网页域名，请检查地址和网络"
                        : detail.contains("ERR_CONNECTION") ? "无法连接网页，请检查网络或稍后重试"
                        : "浏览器未能完成操作，请刷新网页后重试";
                throw new IllegalStateException(message, ex);
            }
            Throwable cause = e.getCause();
            String raw = cause != null && cause.getMessage() != null ? cause.getMessage() : "";
            String nested = cause != null && cause.getCause() != null && cause.getCause().getMessage() != null
                    ? cause.getCause().getMessage() : "";
            if (raw.contains("Failed to create driver") || nested.contains("Provider \"jar\" not found")) {
                throw new IllegalStateException("内置浏览器驱动初始化失败（运行时缺少 zipfs 模块或驱动文件），请重新构建或更新桌面端。", cause);
            }
            throw new IllegalStateException("浏览器操作失败：" + raw, cause);
        }
    }

    private void launch() {
        if (browser != null && browser.isConnected()) return;
        closePlaywrightQuietly();
        try {
            playwright = Playwright.create(new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
        } catch (RuntimeException e) {
            closePlaywrightQuietly();
            throw e;
        }
        BrowserType.LaunchOptions options = new BrowserType.LaunchOptions().setHeadless(headless)
                .setTimeout(30_000).setChromiumSandbox(true)
                .setIgnoreDefaultArgs(List.of("--enable-automation"))
                .setArgs(List.of("--disable-dev-shm-usage", "--disable-blink-features=AutomationControlled",
                        "--window-size=2560,1600", "--mute-audio"));
        if (!proxyServer.isBlank()) options.setProxy(proxyServer);
        Path resolvedExecutable = null;
        if (!executable.isBlank()) {
            resolvedExecutable = Path.of(executable);
        } else {
            String os = System.getProperty("os.name", "").toLowerCase();
            List<String> candidates = os.contains("win")
                    ? List.of("C:/Program Files/Google/Chrome/Application/chrome.exe",
                            "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe")
                    : os.contains("mac")
                            ? List.of("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                                    "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
                                    "/Applications/Chromium.app/Contents/MacOS/Chromium")
                            : List.of("/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser");
            for (String path : candidates) {
                if (Files.isRegularFile(Path.of(path))) { resolvedExecutable = Path.of(path); break; }
            }
        }
        if (resolvedExecutable != null) {
            options.setExecutablePath(resolvedExecutable);
        } else {
            options.setChannel("chromium");
        }
        try {
            browser = playwright.chromium().launch(options);
            CDPSession nativeBrowser = browser.newBrowserCDPSession();
            try { userAgent = nativeBrowser.send("Browser.getVersion").get("userAgent").getAsString().replace("HeadlessChrome/", "Chrome/"); }
            finally { nativeBrowser.detach(); }
        }
        catch (PlaywrightException e) {
            closePlaywrightQuietly();
            throw new IllegalStateException("浏览器未就绪：请安装 Chrome / Edge 并配置 RUKKSH_WEB_EXECUTABLE_PATH，"
                    + "或执行 backend/browser/install-browser.ps1 安装 Chromium。" + e.getMessage(), e);
        }
    }

    private void closePlaywrightQuietly() {
        if (browser != null) {
            try { browser.close(); } catch (Exception ignored) { }
            browser = null;
        }
        if (playwright != null) {
            try { playwright.close(); } catch (Exception ignored) { }
            playwright = null;
        }
    }

    private Session newSession(String owner, String chat, boolean shared) {
        return newSession(owner, chat, shared, DEFAULT_VIEWPORT_WIDTH, DEFAULT_VIEWPORT_HEIGHT);
    }

    private Session newSession(String owner, String chat, boolean shared, int viewportWidth, int viewportHeight) {
        launch();
        if (sessions.size() >= 8) throw new IllegalStateException("浏览器会话已达 8 个，请先关闭不用的浏览器");
        BrowserContext context = browser.newContext(new Browser.NewContextOptions()
                .setViewportSize(viewportWidth, viewportHeight)
                .setScreenSize(Math.max(DEFAULT_VIEWPORT_WIDTH, viewportWidth), Math.max(DEFAULT_VIEWPORT_HEIGHT, viewportHeight))
                .setDeviceScaleFactor(1)
                .setLocale(locale).setTimezoneId(timezone).setUserAgent(userAgent)
                .setColorScheme(ColorScheme.LIGHT).setIsMobile(false).setHasTouch(false)
                .setAcceptDownloads(false).setServiceWorkers(ServiceWorkerPolicy.BLOCK));
        context.route("**/*", route -> {
            try {
                if (!policy.allowsRequest(route.request())) { route.abort(); return; }
                policy.validate(route.request().url());
                route.resume();
            } catch (Exception e) { route.abort(); }
        });
        context.routeWebSocket("**/*", socket ->
                socket.close(new WebSocketRoute.CloseOptions().setCode(1008).setReason("Read-only browser")));
        // One Dashboard tab owns one Page. A regular click must not disappear into
        // a popup that the context immediately closes. Keep unsolicited popups blocked.
        context.addInitScript("""
                window.RTCPeerConnection = undefined;
                if (window === window.top) {
                  window.addEventListener('click', event => {
                    if (!event.isTrusted || event.button !== 0) return;
                    const link = event.composedPath().find(el => el instanceof HTMLAnchorElement);
                    if (!link || link.hasAttribute('download') || !/^https?:$/.test(link.protocol)) return;
                    if (link.target || document.querySelector('base[target]')?.target) link.target = '_self';
                    // Let Chromium load the full watch document. YouTube's client router
                    // can otherwise leave an empty player in a read-only session.
                    if ((location.hostname === 'www.youtube.com' || location.hostname === 'm.youtube.com')
                        && link.origin === location.origin && link.pathname === '/watch') {
                      event.stopImmediatePropagation();
                    }
                  }, true);
                  window.addEventListener('submit', event => {
                    if (!event.isTrusted || !(event.target instanceof HTMLFormElement)) return;
                    event.target.target = '_self';
                    if (event.submitter?.hasAttribute('formtarget')) event.submitter.formTarget = '_self';
                  }, true);
                  const open = window.open;
                  window.open = function(url, target, features) {
                    if (['_self', '_parent', '_top'].includes(target)) return open.call(window, url, target, features);
                    const event = window.event;
                    if (url && event?.isTrusted && (event.type === 'click' || event.key === 'Enter')) {
                      const dest = new URL(url, document.baseURI);
                      if (/^https?:$/.test(dest.protocol) && !dest.username && !dest.password) location.assign(dest.href);
                    }
                    return null;
                  };
                }
                """);
        context.setDefaultTimeout(8_000);
        context.setDefaultNavigationTimeout(25_000);
        Session session = new Session(owner, chat, shared, context, viewportWidth, viewportHeight);
        syncWindowBounds(session.page, viewportWidth, viewportHeight);
        session.page.onFrameNavigated(frame -> {
            if (frame == session.page.mainFrame()) session.metadataDue = System.currentTimeMillis() + 300;
        });
        session.page.onLoad(page -> session.metadataDue = System.currentTimeMillis() + 1000);
        session.page.onResponse(response -> {
            if (response.request().isNavigationRequest() && response.request().frame() == session.page.mainFrame()) session.status = response.status();
        });
        session.page.onDialog(Dialog::dismiss);
        context.onPage(page -> { if (page != session.page) page.close(); });
        sessions.put(session.id, session);
        touch(session);
        return session;
    }

    private void touch(Session session) {
        session.touched = System.currentTimeMillis();
        session.selected = ++selectionOrder;
    }

    private boolean isVisibleTo(Session s, String owner, String chat) {
        if (s.owner.equals(owner) && Objects.equals(chat, s.chat)) return true;
        // User-opened co-browsing tabs explicitly shared with AI are readable & operable by the Agent.
        return owner != null && owner.startsWith("agent:") && s.shared && s.owner.startsWith("human:")
                && (s.chat == null || Objects.equals(chat, s.chat));
    }

    private boolean isHumanAccessible(Session s, String userOwner) {
        return s.owner.equals(userOwner) || (userOwner != null && userOwner.startsWith("human:") && s.owner.startsWith("agent:"));
    }

    private Session session(String id, String owner) {
        Session session = sessions.get(id);
        if (session == null || !isHumanAccessible(session, owner)) throw new IllegalArgumentException("浏览器会话不存在或不属于当前执行，请重新打开");
        touch(session);
        return session;
    }

    private Session currentSession(String owner, String chat) {
        if (chat == null || chat.isBlank()) return null;
        return sessions.values().stream()
                .filter(s -> isVisibleTo(s, owner, chat))
                .max(Comparator.comparingLong(s -> s.selected)).orElse(null);
    }

    private Session resolveSession(String id, String owner, String chat) {
        if (id != null && !id.isBlank()) {
            Session s = sessions.get(id);
            if (s == null || !isVisibleTo(s, owner, chat))
                throw new IllegalArgumentException("浏览器会话不存在或不属于当前会话，请先 list 查看已有页面");
            touch(s);
            return s;
        }
        Session s = currentSession(owner, chat);
        if (s == null) throw new IllegalArgumentException("当前没有打开的网页，请先 open 一个网页");
        touch(s);
        return s;
    }

    public List<WebDtos.BrowserTab> tabs(String owner, String chat) {
        return execute(() -> {
            Session current = currentSession(owner, chat);
            return sessions.values().stream()
                    .filter(s -> isVisibleTo(s, owner, chat))
                    .map(s -> new WebDtos.BrowserTab(s.id, s.page.url(), s.page.title(), s == current, s.ownerKind()))
                    .toList();
        });
    }

    public WebDtos.BrowserView command(String owner, String chat, WebDtos.Command command, boolean screenshot) {
        if (command == null || command.action() == null) throw new IllegalArgumentException("缺少浏览器 action");
        return execute(() -> {
            boolean implicit = command.browserId() == null || command.browserId().isBlank();
            boolean opening = "open".equals(command.action()) || "new_tab".equals(command.action());
            String url = opening ? policy.validate(command.url()) : null;
            boolean creating = "new_tab".equals(command.action())
                    || ("open".equals(command.action()) && implicit && currentSession(owner, chat) == null);
            if ("new_tab".equals(command.action()) && !implicit)
                throw new IllegalArgumentException("new_tab 不接受 browser_id；导航已有页面请使用 open");
            Session s = creating ? newSession(owner, chat, false) : resolveSession(command.browserId(), owner, chat);
            String actor = owner != null && owner.startsWith("human:") ? "user" : "agent";
            String actorAgent = s.agentId() != null ? s.agentId() : parseAgentId(owner);
            return performAction(s, command, url, creating, actor, actorAgent, screenshot);
        });
    }

    public BrowserFrames.Reader watch(String userOwner, String browserId) {
        return watch(userOwner, browserId, false);
    }

    public BrowserFrames.Reader watch(String userOwner, String browserId, boolean audio) {
        return execute(() -> {
            Session s = sessions.get(browserId);
            if (s == null || !isHumanAccessible(s, userOwner))
                throw new IllegalArgumentException("浏览器会话不存在或不属于当前用户");
            if (s.frames == null) {
                s.frames = new BrowserFrames(s.page, s.viewportWidth, s.viewportHeight,
                        (dw, dh) -> calibrateChromeInset(s, dw, dh));
            }
            BrowserFrames.Reader reader = s.frames.subscribe(audio);
            s.metadataDue = System.currentTimeMillis() + 1000;
            if (!pumping) {
                pumping = true;
                worker.execute(this::pumpFrames);
            }
            return reader;
        });
    }

    // Java Playwright dispatches events only during API calls. One short wait pumps all
    // pages on this connection, then yields the worker to queued input and Agent calls.
    private void pumpFrames() {
        Session active = null;
        try {
            expire();
            for (Session s : sessions.values()) {
                if (s.frames == null) continue;
                if (s.frames.watching()) {
                    active = s;
                    if (s.metadataDue > 0 && System.currentTimeMillis() >= s.metadataDue) refreshMetadata(s);
                }
                else stopFrames(s);
            }
            if (active != null) active.page.waitForTimeout(8);
        } catch (RuntimeException e) {
            if (active != null) stopFrames(active);
            log.debug("浏览器画面流中断", e);
        } finally {
            pumping = active != null && !worker.isShutdown();
            if (pumping) worker.execute(this::pumpFrames);
        }
    }

    // A client-side route or a delayed video title can settle after the input response.
    // Update the address and verification state without another screenshot or user action.
    private void refreshMetadata(Session s) {
        s.metadataDue = 0;
        if (!hasListeners()) return;
        try {
            var view = inputView(s, "read");
            if (Objects.equals(view.url(), s.observedUrl) && Objects.equals(view.title(), s.observedTitle)
                    && s.blocked == view.blocked()) return;
            policy.validate(view.url());
            s.observedUrl = view.url();
            s.observedTitle = view.title();
            s.blocked = view.blocked();
            publish(s, new WebDtos.BrowserEvent(eventSeq.incrementAndGet(), "metadata", s.id, s.chat,
                    s.ownerKind(), "system", s.agentId(), "metadata", "", null, null,
                    view.url(), view.title(), s.shared, s.blocked, null, System.currentTimeMillis(),
                    s.viewportWidth, s.viewportHeight));
        } catch (PlaywrightException | IllegalArgumentException ignored) {
            // A new navigation will schedule its own read. Never stop the live frames for this.
        }
    }

    private void stopFrames(Session s) {
        if (s.frames == null) return;
        s.frames.close();
        s.frames = null;
    }

    public List<WebDtos.LiveBrowserView> liveViews(String userOwner) {
        return execute(() -> {
            List<WebDtos.LiveBrowserView> result = new ArrayList<>();
            for (Session s : sessions.values()) {
                if (!isHumanAccessible(s, userOwner) || s.page.isClosed()) continue;
                result.add(passiveLiveView(s, true));
            }
            return result;
        });
    }

    public WebDtos.LiveBrowserView openForUser(String userOwner, WebDtos.OpenBrowserRequest request) {
        if (request == null || request.url() == null || request.url().isBlank())
            throw new IllegalArgumentException("请输入要打开的网页地址");
        return execute(() -> {
            String url = policy.validate(request.url());
            boolean hasId = request.browserId() != null && !request.browserId().isBlank();
            boolean shared = request.shared() == null || request.shared();
            String chat = request.chatSessionId() != null && !request.chatSessionId().isBlank() ? request.chatSessionId() : null;
            int width = clampViewport(request.viewportWidth(), DEFAULT_VIEWPORT_WIDTH, MIN_VIEWPORT_WIDTH, MAX_VIEWPORT_WIDTH);
            int height = clampViewport(request.viewportHeight(), DEFAULT_VIEWPORT_HEIGHT, MIN_VIEWPORT_HEIGHT, MAX_VIEWPORT_HEIGHT);
            Session s;
            boolean creating;
            if (hasId && sessions.containsKey(request.browserId())) {
                s = session(request.browserId(), userOwner);
                if (request.shared() != null && s.owner.equals(userOwner)) s.shared = shared;
                if (request.viewportWidth() != null && request.viewportHeight() != null) {
                    applyViewportSize(s, width, height);
                }
                creating = false;
            } else {
                s = newSession(userOwner, chat, shared, width, height);
                creating = true;
            }
            WebDtos.Command cmd = new WebDtos.Command(s.id, "open", url, null, null, 0, null, null);
            WebDtos.BrowserView view = performAction(s, cmd, url, creating, "user", s.agentId(), true);
            return toLiveView(s, view);
        });
    }

    public WebDtos.LiveBrowserView interactAsUser(String userOwner, String browserId, WebDtos.Command command) {
        return interactAsUser(userOwner, browserId, command, false);
    }

    public WebDtos.LiveBrowserView interactAsUser(String userOwner, String browserId, WebDtos.Command command, boolean streaming) {
        if (command == null || command.action() == null) throw new IllegalArgumentException("缺少浏览器 action");
        return execute(() -> {
            Session s = session(browserId, userOwner);
            boolean live = streaming && s.frames != null && s.frames.watching();
            if (streaming && "move".equals(command.action())) {
                if (live) s.page.mouse().move(coordinate(command.x(), s.viewportWidth - 1), coordinate(command.y(), s.viewportHeight - 1));
                return null;
            }
            boolean opening = "open".equals(command.action());
            String url = opening ? policy.validate(command.url()) : null;
            WebDtos.BrowserView view = performAction(s, command, url, false, "user", s.agentId(), !live, live);
            return view == null ? null : toLiveView(s, view);
        });
    }

    public WebDtos.LiveBrowserView updateSharing(String userOwner, String browserId, boolean shared, String chatSessionId) {
        return execute(() -> {
            Session s = session(browserId, userOwner);
            s.shared = shared;
            if (chatSessionId != null) s.chat = chatSessionId.isBlank() ? null : chatSessionId;
            s.lastAction = "sharing";
            s.lastDetail = shared ? "已开启 AI 随行协作" : "已切换为仅自己可见";
            s.lastActor = "user";
            s.lastX = null;
            s.lastY = null;
            s.updatedAt = System.currentTimeMillis();
            WebDtos.LiveBrowserView view = passiveLiveView(s, hasListeners());
            if (hasListeners()) {
                publish(s, new WebDtos.BrowserEvent(eventSeq.incrementAndGet(), "sharing", s.id, s.chat,
                        s.ownerKind(), "user", s.agentId(), "sharing", s.lastDetail,
                        null, null, view.url(), view.title(), s.shared, view.blocked(), view.screenshot(), s.updatedAt,
                        s.viewportWidth, s.viewportHeight));
            }
            return view;
        });
    }

    public WebDtos.LiveBrowserView updateViewport(String userOwner, String browserId,
            int requestedWidth, int requestedHeight, boolean streaming) {
        int width = clampViewport(requestedWidth, DEFAULT_VIEWPORT_WIDTH, MIN_VIEWPORT_WIDTH, MAX_VIEWPORT_WIDTH);
        int height = clampViewport(requestedHeight, DEFAULT_VIEWPORT_HEIGHT, MIN_VIEWPORT_HEIGHT, MAX_VIEWPORT_HEIGHT);
        return execute(() -> {
            Session s = session(browserId, userOwner);
            boolean live = streaming && s.frames != null && s.frames.watching();
            boolean changed = applyViewportSize(s, width, height);
            byte[] jpeg = changed ? s.page.screenshot(
                    new Page.ScreenshotOptions().setType(ScreenshotType.JPEG).setQuality(70).setTimeout(8_000)) : null;
            if (jpeg != null && live && s.frames != null) {
                s.frames.push(jpeg);
            }
            String screen = jpeg != null ? Base64.getEncoder().encodeToString(jpeg) : null;
            return new WebDtos.LiveBrowserView(s.id, s.chat, s.ownerKind(), s.agentId(), s.shared,
                    s.page.url(), s.page.title(), List.of(), s.blocked, screen,
                    s.lastAction, s.lastDetail, s.lastActor, s.lastX, s.lastY, s.updatedAt,
                    s.viewportWidth, s.viewportHeight);
        });
    }

    private boolean applyViewportSize(Session s, int width, int height) {
        if (s.viewportWidth == width && s.viewportHeight == height) return false;
        boolean watching = s.frames != null && s.frames.watching();
        if (watching) {
            s.frames.resize(width, height);
        }
        s.page.setViewportSize(width, height);
        syncWindowBounds(s.page, width, height);
        s.viewportWidth = width;
        s.viewportHeight = height;
        return true;
    }

    /**
     * Headless full Chrome (--headless=new) includes native browser chrome (~87px on macOS) inside window bounds,
     * which clips CDP Page.startScreencast vertically unless outer window bounds include that exact inset.
     */
    private void calibrateChromeInset(Session s, int deviceWidth, int deviceHeight) {
        if (chromeInsetHeight >= 0 || browser == null) return;
        int inset = s.viewportHeight - deviceHeight;
        if (inset > 0 && inset <= 200) {
            chromeInsetHeight = inset;
            syncWindowBounds(s.page, s.viewportWidth, s.viewportHeight);
        }
    }

    private void syncWindowBounds(Page page, int viewportWidth, int viewportHeight) {
        if (browser == null) return;
        try {
            CDPSession cdp = page.context().newCDPSession(page);
            try {
                var target = cdp.send("Target.getTargetInfo");
                String targetId = target.getAsJsonObject("targetInfo").get("targetId").getAsString();
                CDPSession browserCdp = browser.newBrowserCDPSession();
                try {
                    var req = new com.google.gson.JsonObject();
                    req.addProperty("targetId", targetId);
                    var win = browserCdp.send("Browser.getWindowForTarget", req);
                    int windowId = win.get("windowId").getAsInt();
                    var setReq = new com.google.gson.JsonObject();
                    setReq.addProperty("windowId", windowId);
                    var bounds = new com.google.gson.JsonObject();
                    int insetH = Math.max(0, chromeInsetHeight);
                    bounds.addProperty("width", viewportWidth);
                    bounds.addProperty("height", viewportHeight + insetH);
                    setReq.add("bounds", bounds);
                    browserCdp.send("Browser.setWindowBounds", setReq);
                } finally {
                    browserCdp.detach();
                }
            } finally {
                cdp.detach();
            }
        } catch (RuntimeException ignored) {
            // Mocked Playwright pages or Chromium builds without Browser.setWindowBounds safely ignore this.
        }
    }

    private static int clampViewport(Integer value, int fallback, int min, int max) {
        if (value == null) return fallback;
        return Math.max(min, Math.min(max, value));
    }

    private static String parseAgentId(String owner) {
        if (owner == null || !owner.startsWith("agent:")) return null;
        int second = owner.indexOf(':', 6);
        return second > 6 ? owner.substring(6, second) : owner.substring(6);
    }

    private WebDtos.BrowserView performAction(Session s, WebDtos.Command command, String validatedUrl,
            boolean creating, String actor, String actorAgent, boolean requestScreenshot) {
        return performAction(s, command, validatedUrl, creating, actor, actorAgent, requestScreenshot, false);
    }

    private WebDtos.BrowserView performAction(Session s, WebDtos.Command command, String validatedUrl,
            boolean creating, String actor, String actorAgent, boolean requestScreenshot, boolean streaming) {
        Page page = s.page;
        Double actionX = command.x() == null ? null : command.x().doubleValue();
        Double actionY = command.y() == null ? null : command.y().doubleValue();
        String detail = describeAction(command, validatedUrl, null);
        try {
            switch (command.action()) {
                case "open", "new_tab" -> {
                    boolean implicit = command.browserId() == null || command.browserId().isBlank();
                    // A model may repeat open after losing tool history. Preserve the live DOM and scroll position.
                    if (!creating && implicit && validatedUrl.equals(page.url())) break;
                    Response response = page.navigate(validatedUrl, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    policy.validate(page.url());
                    if (response != null && response.status() >= 400 && response.status() != 403 && response.status() != 429)
                        throw new IllegalStateException("网页返回 HTTP " + response.status());
                }
                case "read" -> { }
                case "click" -> {
                    if (command.ref() == null && command.x() != null && command.y() != null) {
                        page.mouse().click(coordinate(command.x(), s.viewportWidth - 1), coordinate(command.y(), s.viewportHeight - 1),
                                new Mouse.ClickOptions().setClickCount("double".equals(command.text()) ? 2 : 1));
                        break;
                    }
                    Locator target = target(page, command.ref());
                    var meta = inspectLocator(target, s.viewportWidth - 1, s.viewportHeight - 1);
                    if (meta != null) {
                        actionX = meta.x(); actionY = meta.y();
                        detail = describeAction(command, validatedUrl, meta.label());
                    }
                    target.evaluate("e => { if(e.tagName === 'A') e.target='_self'; }");
                    target.click();
                }
                case "fill" -> {
                    Locator target = target(page, command.ref());
                    var meta = inspectLocator(target, s.viewportWidth - 1, s.viewportHeight - 1);
                    if (meta != null) {
                        actionX = meta.x(); actionY = meta.y();
                        detail = describeAction(command, validatedUrl, meta.label());
                    }
                    target.fill(command.text() == null ? "" : command.text());
                }
                case "press" -> {
                    String key = command.text() == null ? "Enter" : command.text();
                    if (!Set.of("Enter", "Tab", "Escape", "ArrowDown", "ArrowUp", "ArrowLeft", "ArrowRight", "Backspace", "Delete", "ControlOrMeta+A", "+", "-").contains(key)) throw new IllegalArgumentException("不支持的按键");
                    if (command.ref() == null) page.keyboard().press(key);
                    else {
                        Locator target = target(page, command.ref());
                        var meta = inspectLocator(target, s.viewportWidth - 1, s.viewportHeight - 1);
                        if (meta != null) { actionX = meta.x(); actionY = meta.y(); }
                        target.press(key);
                    }
                }
                case "type" -> {
                    if (command.text() == null || command.text().length() > 4000) throw new IllegalArgumentException("输入文字最多 4000 字符");
                    page.keyboard().insertText(command.text());
                }
                case "double_click" -> page.mouse().dblclick(coordinate(command.x(), s.viewportWidth - 1), coordinate(command.y(), s.viewportHeight - 1));
                case "drag" -> {
                    double x = coordinate(command.x(), s.viewportWidth - 1), y = coordinate(command.y(), s.viewportHeight - 1);
                    if (command.deltaX() == null || command.deltaY() == null) throw new IllegalArgumentException("缺少拖动终点");
                    double endX = coordinate(x + command.deltaX(), s.viewportWidth - 1), endY = coordinate(y + command.deltaY(), s.viewportHeight - 1);
                    page.mouse().move(x, y); page.mouse().down();
                    try { page.mouse().move(endX, endY, new Mouse.MoveOptions().setSteps(12)); }
                    finally { page.mouse().up(); }
                }
                case "scroll" -> {
                    double sx = command.x() != null ? Math.max(0, Math.min(s.viewportWidth - 1, command.x())) : s.viewportWidth / 2.0;
                    double sy = command.y() != null ? Math.max(0, Math.min(s.viewportHeight - 1, command.y())) : s.viewportHeight / 2.0;
                    actionX = sx; actionY = sy;
                    double dx = wheelDelta(command.deltaX() == null ? 0 : command.deltaX());
                    double dy = wheelDelta(command.deltaY() == null ? ("up".equals(command.text()) ? -650 : 650) : command.deltaY());
                    if (streaming) s.frames.wheel(sx, sy, dx, dy);
                    else {
                        page.mouse().move(sx, sy);
                        page.mouse().wheel(dx, dy);
                    }
                }
                case "back" -> page.goBack(new Page.GoBackOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                case "forward" -> page.goForward(new Page.GoForwardOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                case "reload" -> page.reload(new Page.ReloadOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                case "close" -> {
                    String lastUrl = page.isClosed() ? "" : page.url();
                    String lastTitle = page.isClosed() ? "" : page.title();
                    stopFrames(s);
                    s.context.close();
                    sessions.remove(s.id);
                    if (hasListeners()) {
                        publish(s, new WebDtos.BrowserEvent(eventSeq.incrementAndGet(), "closed", s.id, s.chat,
                                s.ownerKind(), actor, actorAgent, "close", "关闭网页标签",
                                null, null, lastUrl, lastTitle, s.shared, false, null, System.currentTimeMillis(),
                                s.viewportWidth, s.viewportHeight));
                    }
                    return null;
                }
                default -> throw new IllegalArgumentException("不支持的浏览器 action");
            }
            String checkedUrl = page.url();
            if (!checkedUrl.equals("about:blank")) policy.validate(checkedUrl);
            // Keep high-frequency input independent from screenshots and Agent DOM references.
            if (streaming && "scroll".equals(command.action()) && "scroll".equals(s.lastAction)
                    && "user".equals(s.lastActor) && System.currentTimeMillis() - s.updatedAt < 250) return null;
            boolean needScreen = requestScreenshot || (!streaming && hasListeners());
            WebDtos.BrowserView view = observeAfterAction(s, command, streaming, needScreen);
            if (!view.url().equals(checkedUrl) && !view.url().equals("about:blank")) policy.validate(view.url());
            s.observedUrl = view.url();
            s.observedTitle = view.title();
            s.blocked = view.blocked();
            long now = System.currentTimeMillis();
            s.lastAction = command.action();
            s.lastDetail = detail;
            s.lastActor = actor;
            s.lastX = actionX;
            s.lastY = actionY;
            s.updatedAt = now;
            if (hasListeners()) {
                publish(s, new WebDtos.BrowserEvent(eventSeq.incrementAndGet(), creating ? "opened" : "action",
                        s.id, s.chat, s.ownerKind(), actor, actorAgent, command.action(), detail,
                        actionX, actionY, view.url(), view.title(), s.shared, view.blocked(), view.screenshot(), now,
                        s.viewportWidth, s.viewportHeight));
            }
            return requestScreenshot ? view : new WebDtos.BrowserView(view.browserId(), view.chatSessionId(),
                    view.url(), view.title(), view.text(), view.totalChars(), view.offset(),
                    view.elements(), view.blocked(), null);
        } catch (Exception e) {
            if (creating) { s.context.close(); sessions.remove(s.id); }
            throw e;
        }
    }

    private record LocatorMeta(Double x, Double y, String label) {}

    private LocatorMeta inspectLocator(Locator locator, int maxX, int maxY) {
        try {
            BoundingBox box = locator.boundingBox();
            Double x = box != null ? Math.max(0, Math.min(maxX, box.x + box.width / 2.0)) : null;
            Double y = box != null ? Math.max(0, Math.min(maxY, box.y + box.height / 2.0)) : null;
            Object rawLabel = locator.evaluate("e => (e.getAttribute('aria-label') || e.innerText || e.placeholder || e.name || '').trim().slice(0, 48)");
            String label = rawLabel == null ? "" : String.valueOf(rawLabel).replaceAll("\\s+", " ").trim();
            return new LocatorMeta(x, y, label);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String describeAction(WebDtos.Command command, String url, String elementLabel) {
        String label = elementLabel != null && !elementLabel.isBlank() ? "「" + elementLabel + "」" : "";
        return switch (command.action()) {
            case "open", "new_tab" -> "打开 " + (url != null ? url : "");
            case "read" -> "阅读当前网页";
            case "click" -> label.isEmpty() ? "点击页面位置" : "点击 " + label;
            case "double_click" -> "双击页面位置";
            case "fill" -> {
                String text = command.text() == null ? "" : command.text().trim();
                String snippet = text.length() > 24 ? text.substring(0, 24) + "…" : text;
                yield "填写" + label + (snippet.isEmpty() ? "" : "：" + snippet);
            }
            case "type" -> "输入文字";
            case "press" -> "按键 " + (command.text() == null ? "Enter" : command.text());
            case "scroll" -> {
                boolean up = "up".equals(command.text()) || (command.deltaY() != null && command.deltaY() < 0);
                yield up ? "向上滚动网页" : "向下滚动网页";
            }
            case "drag" -> "拖动页面";
            case "back" -> "返回上一页";
            case "forward" -> "前进下一页";
            case "reload" -> "刷新网页";
            case "close" -> "关闭网页";
            default -> command.action();
        };
    }

    // A dispatched click/key can replace the document while title() or evaluate() is
    // reading it. Retry only the observation, never the input that caused navigation.
    private WebDtos.BrowserView observeAfterAction(Session s, WebDtos.Command command,
            boolean streaming, boolean screenshot) {
        for (int attempt = 0; ; attempt++) {
            try {
                return streaming ? inputView(s, command.action())
                        : observe(s, command.offset() == null ? 0 : command.offset(), screenshot);
            } catch (PlaywrightException e) {
                String message = Objects.toString(e.getMessage(), "");
                if (s.page.isClosed() || !(message.contains("Execution context was destroyed")
                        || message.contains("Cannot find context with specified id")
                        || message.contains("page is navigating and changing the content"))) throw e;
                if (attempt == 2) {
                    if (!streaming) throw new IllegalStateException("网页仍在跳转，暂时无法读取页面内容", e);
                    // The live frames continue even during a chain of redirects.
                    return new WebDtos.BrowserView(s.id, s.chat, s.page.url(), "", "", 0, 0,
                            List.of(), s.status == 403 || s.status == 429, null);
                }
                try {
                    s.page.waitForLoadState(LoadState.DOMCONTENTLOADED, new Page.WaitForLoadStateOptions().setTimeout(350));
                } catch (com.microsoft.playwright.TimeoutError loading) {
                    // A slow script may delay DOMContentLoaded even when the new document is readable.
                }
            }
        }
    }

    private WebDtos.BrowserView inputView(Session s, String action) {
        String title = s.page.title();
        boolean blocked = switch (action) {
            case "scroll", "type" -> s.blocked;
            default -> s.status == 403 || s.status == 429 || blocked(s.page.url(), title,
                    (String) s.page.evaluate("() => document.body?.innerText.slice(0, 1200) || ''"));
        };
        return new WebDtos.BrowserView(s.id, s.chat, s.page.url(), title, "", 0, 0, List.of(), blocked, null);
    }

    private WebDtos.LiveBrowserView passiveLiveView(Session s, boolean withScreenshot) {
        String text = s.page.locator("body").innerText();
        String screen = withScreenshot ? Base64.getEncoder().encodeToString(
                s.page.screenshot(new Page.ScreenshotOptions().setType(ScreenshotType.JPEG).setQuality(65).setTimeout(8_000))) : null;
        return new WebDtos.LiveBrowserView(s.id, s.chat, s.ownerKind(), s.agentId(), s.shared,
                s.page.url(), s.page.title(), List.of(), isBlocked(s, text), screen,
                s.lastAction, s.lastDetail, s.lastActor, s.lastX, s.lastY, s.updatedAt,
                s.viewportWidth, s.viewportHeight);
    }

    private WebDtos.LiveBrowserView toLiveView(Session s, WebDtos.BrowserView view) {
        return new WebDtos.LiveBrowserView(s.id, s.chat, s.ownerKind(), s.agentId(), s.shared,
                view.url(), view.title(), view.elements(), view.blocked(), view.screenshot(),
                s.lastAction, s.lastDetail, s.lastActor, s.lastX, s.lastY, s.updatedAt,
                s.viewportWidth, s.viewportHeight);
    }

    private Locator target(Page page, String ref) {
        if (ref == null || !ref.matches("r[0-9a-f]{8}-[0-9]{1,3}")) throw new IllegalArgumentException("请使用最近一次 read 返回的元素 ref");
        Locator locator = page.locator("[data-rukksh-ref=\"" + ref + "\"]");
        if (locator.count() != 1) throw new IllegalArgumentException("元素已过期，请重新 read");
        return locator;
    }

    private static double coordinate(Number value, int max) {
        if (value == null || !Double.isFinite(value.doubleValue()) || value.doubleValue() < 0 || value.doubleValue() > max)
            throw new IllegalArgumentException("浏览器坐标超出画面范围");
        return value.doubleValue();
    }

    private static double wheelDelta(double delta) {
        if (!Double.isFinite(delta)) throw new IllegalArgumentException("滚动距离必须为有限数字");
        return Math.max(-2000, Math.min(2000, delta));
    }

    private WebDtos.BrowserView observe(Session s, int requestedOffset, boolean screenshot) {
        String body = s.page.locator("body").innerText();
        int offset = Math.max(0, Math.min(requestedOffset, body.length()));
        String prefix = "r" + UUID.randomUUID().toString().substring(0, 8) + "-";
        Object raw = s.page.evaluate("""
                prefix => {
                  document.querySelectorAll('[data-rukksh-ref]').forEach(e=>e.removeAttribute('data-rukksh-ref'));
                  return [...document.querySelectorAll('a,button,input,textarea,select,[role=button]')]
                    .filter(e=>e.getClientRects().length && getComputedStyle(e).visibility!=='hidden')
                    .slice(0,160).map((e,i)=>{const ref=prefix+i;e.setAttribute('data-rukksh-ref',ref);
                      return {ref,tag:e.tagName.toLowerCase(),label:(e.getAttribute('aria-label')||e.innerText||e.placeholder||e.name||e.type||'').slice(0,180),href:e.href||''};});
                }
                """, prefix);
        List<WebDtos.Element> elements = om.convertValue(raw, om.getTypeFactory().constructCollectionType(List.class, WebDtos.Element.class));
        String screen = screenshot ? Base64.getEncoder().encodeToString(s.page.screenshot(
                new Page.ScreenshotOptions().setType(ScreenshotType.JPEG).setQuality(65).setTimeout(8_000))) : null;
        return new WebDtos.BrowserView(s.id, s.chat, s.page.url(), s.page.title(),
                body.substring(offset, Math.min(body.length(), offset + 20_000)), body.length(), offset,
                elements, isBlocked(s, body), screen);
    }

    private boolean isBlocked(Session s, String body) {
        return s.status == 403 || s.status == 429 || blocked(s.page.url(), s.page.title(), body);
    }

    static boolean blocked(String url, String title, String body) {
        String start = body.substring(0, Math.min(1200, body.length())).toLowerCase();
        return url.contains("/sorry/") || title.toLowerCase().matches(".*(just a moment|access denied|security check|captcha).*" )
                || start.contains("our systems have detected unusual traffic")
                || start.contains("请登录，以便我们确认你不是聊天机器人")
                || start.contains("sign in to confirm you’re not a bot") || start.contains("sign in to confirm you're not a bot")
                || start.contains("verify you are human") || start.contains("checking your browser before accessing");
    }

    public WebDtos.Capture capture(String owner, String browserId) {
        return capture(owner, browserId, WebDtos.MediaOptions.defaults());
    }

    public WebDtos.Capture capture(String owner, String browserId, WebDtos.MediaOptions options) {
        return capture(owner, null, browserId, options);
    }

    public WebDtos.Capture capture(String owner, String chat, String browserId, WebDtos.MediaOptions options) {
        WebDtos.MediaOptions media = options == null ? WebDtos.MediaOptions.defaults() : options;
        return execute(() -> {
            // Existing direct API callers identify an owned browser; Agent calls also enforce the chat boundary.
            Session s = chat == null && browserId != null && !browserId.isBlank()
                    ? session(browserId, owner) : resolveSession(browserId, owner, chat);
            policy.validate(s.page.url());
            String body = s.page.locator("body").innerText();
            if (isBlocked(s, body)) throw new IllegalStateException("当前页面为验证或访问拦截页" + (s.status >= 400 ? "（HTTP " + s.status + "）" : "") + "，请先在浏览器中处理");
            JsonNodeArticle article = extract(s.page, media);
            if (article.content().length() > 2_000_000) throw new IllegalStateException("网页正文结构过大，请选择更具体的文章页面");
            var document = Jsoup.parseBodyFragment(article.content(), s.page.url());
            List<String> warnings = new ArrayList<>();
            try (var archive = new WebMediaArchive(policy, s.context, proxyServer, userAgent, locale, s.page.url())) {
                int count = 0;
                var images = new ArrayList<>(document.select("img"));
                images.sort(Comparator.comparingInt(image -> image.closest(".snapshot-gallery") != null ? 0
                        : image.closest(".snapshot-infobox") != null ? 1 : image.hasAttr("data-snapshot-gif") ? 2 : 3));
                if (media.includeImages()) for (var image : images) {
                    if (++count > SnapshotHtml.MAX_IMAGES) { image.removeAttr("src"); continue; }
                    List<String> sources = new ArrayList<>();
                    sources.add(image.absUrl("data-snapshot-original"));
                    sources.add(image.absUrl("src"));
                    sources.add(image.absUrl("data-src"));
                    sources.add(image.absUrl("data-snapshot-fallback"));
                    String data = "";
                    for (String url : sources.stream().filter(source -> !source.isBlank()).distinct().toList()) {
                        data = archive.download(url, SnapshotHtml.IMAGE_TYPES,
                                image.hasAttr("data-snapshot-gif") ? 16_000_000 : 12_000_000, true);
                        if (!data.isBlank()) break;
                    }
                    if (image.hasAttr("data-snapshot-gif") && !data.isBlank() && !data.startsWith("data:image/gif;"))
                        warnings.add("GIF 原格式未能保留，已保存可获取的图片格式；请检查动画信息是否完整");
                    image.attr("src", data);
                }
                for (String tag : List.of("audio", "video")) {
                    count = 0;
                    for (var element : document.select(tag)) {
                        if (!(tag.equals("audio") ? media.includeAudio() : media.includeVideo())) { element.remove(); continue; }
                        String data = "";
                        if (++count <= (tag.equals("audio") ? 4 : 2)) {
                            List<String> sources = new ArrayList<>();
                            sources.add(element.absUrl("src"));
                            element.select("source").forEach(source -> sources.add(source.absUrl("src")));
                            for (String url : sources.stream().distinct().limit(3).toList()) {
                                data = archive.download(url, tag.equals("audio") ? SnapshotHtml.AUDIO_TYPES : SnapshotHtml.VIDEO_TYPES,
                                        tag.equals("audio") ? 8_000_000 : 16_000_000, false);
                                if (!data.isBlank()) break;
                            }
                        }
                        element.select("source").remove();
                        element.attr("src", data);
                        if (media.includeImages() && element.hasAttr("poster"))
                            element.attr("poster", archive.download(element.absUrl("poster"), SnapshotHtml.IMAGE_TYPES, 4_000_000, true));
                    }
                }
            } catch (IllegalArgumentException e) { warnings.add(e.getMessage()); }
            SnapshotHtml.Evidence evidence = SnapshotHtml.clean(document.body().html(), s.page.url(), media);
            int chars = evidence.paragraphs().stream().mapToInt(p -> p.text().length()).sum();
            if (chars < 80) throw new IllegalStateException("未提取到足够正文，请打开文章详情或等待加载后重试");
            if (chars > 120_000) throw new IllegalStateException("正文超过 12 万字符，请选择更具体的页面");
            warnings.addAll(evidence.warnings());
            if (article.fallback()) warnings.add("未识别到文章结构，已按页面正文提取；请检查导航和无关内容");
            if (evidence.html().length() > 128_000_000) throw new IllegalStateException("快照超过 1.28 亿字符，请减少媒体选项后重试");
            WebDtos.Capture capture = new WebDtos.Capture(UUID.randomUUID().toString(), s.id, s.page.url(),
                    article.title(), article.author(), article.publishedAt(), System.currentTimeMillis(),
                    SnapshotHtml.hash(evidence.html()), evidence.paragraphs(), warnings, evidence.html());
            if (captures.size() >= 32) captures.remove(captures.keySet().iterator().next());
            while (!captures.isEmpty() && captures.values().stream().mapToLong(c -> c.capture().sourceHtml().length()).sum()
                    + capture.sourceHtml().length() > 128_000_000) captures.remove(captures.keySet().iterator().next());
            captures.put(capture.captureId(), new OwnedCapture(owner, capture));
            return capture;
        });
    }

    private record JsonNodeArticle(String title, String author, String publishedAt, String content, boolean fallback) {}

    private JsonNodeArticle extract(Page page, WebDtos.MediaOptions media) {
        Object raw = page.evaluate("options => {\n" + readability + "\n" + extraction + "\nreturn extractSnapshot(options);\n}",
                Map.of("images",media.includeImages(),"audio",media.includeAudio(),"video",media.includeVideo(),
                    "marker", "RUKKSHMEDIA_" + UUID.randomUUID().toString().replace("-", "") + "_"));
        return om.convertValue(raw, JsonNodeArticle.class);
    }

    public WebDtos.Capture captured(String owner, String id) {
        return execute(() -> {
            OwnedCapture result = captures.get(id);
            if (result == null || !result.owner().equals(owner)) throw new IllegalArgumentException("正文提取已过期或不属于当前执行，请重新提取");
            return result.capture();
        });
    }

    /** Observation only: refresh never invalidates the Agent's current element references. */
    public List<WebDtos.BrowserView> views(String owner, String chat) {
        return execute(() -> {
            List<WebDtos.BrowserView> result = new ArrayList<>();
            for (Session s : sessions.values()) {
                if ((chat != null && chat.equals(s.chat)) || (chat == null && owner.equals(s.owner))) {
                    if (s.page.isClosed()) continue;
                    String text = s.page.locator("body").innerText();
                    result.add(new WebDtos.BrowserView(s.id, s.chat, s.page.url(), s.page.title(), "", text.length(), 0,
                            List.of(), isBlocked(s, text), Base64.getEncoder().encodeToString(
                            s.page.screenshot(new Page.ScreenshotOptions().setType(ScreenshotType.JPEG).setQuality(65).setTimeout(8_000)))));
                }
            }
            return result;
        });
    }

    private void expire() {
        long threshold = System.currentTimeMillis() - 30 * 60_000;
        var it = sessions.values().iterator();
        while (it.hasNext()) {
            Session s = it.next();
            if (s.touched < threshold || s.page.isClosed()) {
                it.remove();
                stopFrames(s);
                try { s.context.close(); } catch (Exception ignored) { }
                if (hasListeners()) {
                    publish(s, new WebDtos.BrowserEvent(eventSeq.incrementAndGet(), "closed", s.id, s.chat,
                            s.ownerKind(), "system", s.agentId(), "close", "会话超时已关闭",
                            null, null, "", "", s.shared, false, null, System.currentTimeMillis(),
                            s.viewportWidth, s.viewportHeight));
                }
            }
        }
        captures.values().removeIf(c -> c.capture().capturedAt() < threshold);
    }

    @PreDestroy
    public void close() {
        try {
            worker.submit(() -> {
                try {
                    sessions.values().forEach(this::stopFrames);
                    if (browser != null) browser.close();
                } finally {
                    if (playwright != null) playwright.close();
                }
            }).get(10, TimeUnit.SECONDS);
        }
        catch (Exception ignored) { }
        worker.shutdownNow();
    }
}
