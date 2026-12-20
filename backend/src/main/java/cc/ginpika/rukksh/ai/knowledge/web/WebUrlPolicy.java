package cc.ginpika.rukksh.ai.knowledge.web;

import com.microsoft.playwright.Request;
import java.net.InetAddress;
import java.net.URI;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

/** Validate navigations, redirects and browser subresources, not just the initial URL. */
@Component
public class WebUrlPolicy {
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    // YouTube's interactive UI fetches public content via JSON POST. Keep account,
    // engagement, telemetry and arbitrary form submissions outside this list.
    private static final Set<String> YOUTUBE_READS = Set.of(
            "/youtubei/v1/guide", "/youtubei/v1/browse", "/youtubei/v1/search",
            "/youtubei/v1/next", "/youtubei/v1/player", "/youtubei/v1/navigation/resolve_url");

    boolean allowsRequest(Request request) {
        if (READ_METHODS.contains(request.method())) return true;
        if (!"POST".equals(request.method()) || request.isNavigationRequest()
                || !("fetch".equals(request.resourceType()) || "xhr".equals(request.resourceType()))) return false;
        URI uri = URI.create(request.url());
        if (!isYouTube(uri) || !YOUTUBE_READS.contains(uri.getRawPath())) return false;
        var headers = request.headers();
        String type = headers.getOrDefault("content-type", "");
        if (!type.split(";", 2)[0].strip().equalsIgnoreCase("application/json")
                || !("https://" + uri.getHost()).equals(headers.get("origin"))) return false;
        URI page = URI.create(request.frame().url());
        return isYouTube(page) && page.getHost().equals(uri.getHost());
    }

    private static boolean isYouTube(URI uri) {
        return "https".equals(uri.getScheme()) && uri.getUserInfo() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && ("www.youtube.com".equals(uri.getHost()) || "m.youtube.com".equals(uri.getHost()));
    }

    @Value("${rukksh.web.allow-fake-ip:true}")
    private boolean allowFakeIp = true;
    public String validate(String raw) {
        return cc.ginpika.rukksh.ai.computer.browser.BrowserUrls.validate(raw, allowFakeIp);
    }

    static boolean publicAddress(InetAddress address) {
        return cc.ginpika.rukksh.ai.computer.browser.BrowserUrls.publicAddress(address);
    }
}
