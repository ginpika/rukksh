package cc.ginpika.rukksh.ai.knowledge.web;

import java.util.List;

/** Browser observations and immutable, source-backed web documents. */
public final class WebDtos {
    private WebDtos() {}
    public record Command(String browserId, String action, String url, String ref,
                          String text, Integer offset, Integer x, Integer y, Double deltaX, Double deltaY) {
        public Command(String browserId, String action, String url, String ref,
                       String text, Integer offset, Integer x, Integer y) {
            this(browserId, action, url, ref, text, offset, x, y, null, null);
        }
    }
    public record Element(String ref, String tag, String label, String href) {}
    /** Lightweight session metadata; listing never refreshes element references or takes screenshots. */
    public record BrowserTab(String browserId, String url, String title, boolean current, String openedBy) {
        public BrowserTab(String browserId, String url, String title, boolean current) {
            this(browserId, url, title, current, "agent");
        }
    }
    public record BrowserView(String browserId, String chatSessionId, String url, String title,
                              String text, int totalChars, int offset, List<Element> elements,
                              boolean blocked, String screenshot) {}
    /** Rich live co-browsing view returned to the built-in Dashboard browser window. */
    public record LiveBrowserView(String browserId, String chatSessionId, String ownerKind, String agentId,
                                  boolean shared, String url, String title, List<Element> elements,
                                  boolean blocked, String screenshot, String lastAction, String lastDetail,
                                  String lastActor, Double lastX, Double lastY, long updatedAt,
                                  int viewportWidth, int viewportHeight) {
        public LiveBrowserView(String browserId, String chatSessionId, String ownerKind, String agentId,
                               boolean shared, String url, String title, List<Element> elements,
                               boolean blocked, String screenshot, String lastAction, String lastDetail,
                               String lastActor, Double lastX, Double lastY, long updatedAt) {
            this(browserId, chatSessionId, ownerKind, agentId, shared, url, title, elements, blocked,
                    screenshot, lastAction, lastDetail, lastActor, lastX, lastY, updatedAt, 1280, 800);
        }
    }
    /** Real-time SSE event pushed whenever either Agent or User operates a Playwright tab. */
    public record BrowserEvent(long seq, String kind, String browserId, String chatSessionId,
                               String ownerKind, String actor, String agentId, String action,
                               String detail, Double x, Double y, String url, String title,
                               boolean shared, boolean blocked, String screenshot, long at,
                               int viewportWidth, int viewportHeight) {
        public BrowserEvent(long seq, String kind, String browserId, String chatSessionId,
                            String ownerKind, String actor, String agentId, String action,
                            String detail, Double x, Double y, String url, String title,
                            boolean shared, boolean blocked, String screenshot, long at) {
            this(seq, kind, browserId, chatSessionId, ownerKind, actor, agentId, action, detail,
                    x, y, url, title, shared, blocked, screenshot, at, 1280, 800);
        }
    }
    public record OpenBrowserRequest(String browserId, String url, String chatSessionId, Boolean shared,
                                     Integer viewportWidth, Integer viewportHeight) {
        public OpenBrowserRequest(String browserId, String url, String chatSessionId, Boolean shared) {
            this(browserId, url, chatSessionId, shared, null, null);
        }
    }
    public record ViewportRequest(Integer width, Integer height) {}
    public record SharingRequest(Boolean shared, String chatSessionId) {}
    public record Paragraph(String id, String text) {}
    public record MediaOptions(Boolean images, Boolean audio, Boolean video) {
        public boolean includeImages() { return images == null || images; }
        public boolean includeAudio() { return Boolean.TRUE.equals(audio); }
        public boolean includeVideo() { return Boolean.TRUE.equals(video); }
        public static MediaOptions defaults() { return new MediaOptions(true, false, false); }
    }
    public record Capture(String captureId, String browserId, String url, String title,
                          String author, String publishedAt, long capturedAt, String contentHash,
                          List<Paragraph> paragraphs, List<String> warnings, String sourceHtml) {}
    public record Claim(String text, String kind, List<String> evidence) {}
    public record SaveRequest(String captureId, String title, String summary, String rationale,
                              List<Claim> claims, String model) {}
    public record DistillRequest(String captureId, String instruction) {}
    public record Snapshot(String id, Long docId, String url, String title, String author,
                           String publishedAt, long capturedAt, long savedAt, String contentHash,
                           String summary, String rationale, List<Claim> claims, String model,
                           List<String> warnings, String indexStatus, boolean enabled,
                           String sourceHtml, String html) {}
    public record Toggle(boolean enabled) {}
    public record Rename(String title) {}
    public record Renamed(String id, String title) {}
}
