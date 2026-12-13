package cc.ginpika.rukksh.ai.computer.browser;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/** Public web policy for backend-owned browsers; never applies to the user's extension-managed Chrome. */
public final class BrowserUrls {
    private BrowserUrls() {}
    public static String validate(String raw, boolean allowFakeIp) {
        String url = http(raw);
        try {
            URI uri = URI.create(url);
            boolean publicDomain = isPublicDomainHost(uri.getHost());
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                if (allowFakeIp && publicDomain && isProxyFakeIp(address)) continue;
                if (!publicAddress(address)) throw new IllegalArgumentException("隔离浏览器不能访问本机、内网或保留地址");
            }
            return url;
        } catch (IllegalArgumentException error) { throw error; }
        catch (Exception error) { throw new IllegalArgumentException("无法解析网页地址或域名", error); }
    }

    static boolean isPublicDomainHost(String host) {
        if (host == null || host.isBlank()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".")) lower = lower.substring(0, lower.length() - 1);
        if (!lower.contains(".") || lower.contains(":") || lower.matches("[0-9.]+")) return false;
        return !(lower.equals("localhost") || lower.endsWith(".localhost")
                || lower.endsWith(".local") || lower.endsWith(".internal")
                || lower.endsWith(".lan") || lower.endsWith(".home")
                || lower.endsWith(".home.arpa") || lower.endsWith(".intranet")
                || lower.endsWith(".corp"));
    }

    static boolean isProxyFakeIp(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            // RFC 2544 (198.18.0.0/15): standard TUN Fake-IP pool used by Clash / Mihomo / Surge / sing-box.
            return (bytes[0] & 255) == 198 && ((bytes[1] & 255) == 18 || (bytes[1] & 255) == 19);
        }
        if (bytes.length == 16) {
            int b0 = bytes[0] & 255, b1 = bytes[1] & 255, b2 = bytes[2] & 255;
            // Clash Meta / Mihomo / sing-box IPv6 Fake-IP pools: fc00::/18 and fdfe:dcba:9876::/48.
            if (b0 == 0xfc && b1 == 0x00 && (b2 & 0xc0) == 0x00) return true;
            return b0 == 0xfd && b1 == 0xfe && b2 == 0xdc
                    && (bytes[3] & 255) == 0xba && (bytes[4] & 255) == 0x98 && (bytes[5] & 255) == 0x76;
        }
        return false;
    }
    public static String http(String raw) {
        URI uri = URI.create(raw == null ? "" : raw.strip());
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null)
            throw new IllegalArgumentException("仅支持不含用户名密码的 HTTP / HTTPS 地址");
        return uri.normalize().toASCIIString();
    }
    public static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] b = address.getAddress();
        if (b.length == 16) {
            if ((b[0] & 0xe0) != 0x20) return false;
            int h0 = b[0] & 255, h1 = b[1] & 255, h2 = b[2] & 255, h3 = b[3] & 255;
            // 拒绝 6to4 (2002::/16)、Teredo (2001:0000::/32)、文档保留段 (2001:0db8::/32)
            if (h0 == 0x20 && h1 == 0x02) return false;
            if (h0 == 0x20 && h1 == 0x01 && h2 == 0x00 && h3 == 0x00) return false;
            if (h0 == 0x20 && h1 == 0x01 && h2 == 0x0d && h3 == 0xb8) return false;
            return true;
        }
        int a = b[0] & 255, c = b[1] & 255, d = b[2] & 255;
        return a != 0 && a != 127 && a < 224 && a != 10
                && !(a == 100 && c >= 64 && c <= 127) && !(a == 169 && c == 254)
                && !(a == 172 && c >= 16 && c <= 31) && !(a == 192 && (c == 168 || c == 0 || c == 2))
                && !(a == 198 && (c == 18 || c == 19 || c == 51 && d == 100)) && !(a == 203 && c == 0 && d == 113);
    }
}
