package cc.ginpika.rukksh.web.support;

import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool.Snapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 在进入异步任务前生成快照。转发地址只供展示，不修改 Servlet 或鉴权所见的 remoteAddr。 */
@Component
public final class ClientEnvironmentReader {
    private final Set<InetAddress> trustedProxies;

    public ClientEnvironmentReader(@Value("${RUKKSH_CLIENT_TRUSTED_PROXIES:}") String proxies) {
        trustedProxies = Arrays.stream(proxies.split(",")).map(String::trim)
                .map(ClientEnvironmentReader::literal).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
    }

    public Snapshot capture(HttpServletRequest http, JsonNode client) {
        if (client == null || !client.isObject()) return Snapshot.EMPTY;
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        ZoneId clientZone = null;
        boolean desktop = "desktop".equals(client.path("client").asText());
        if (enabled(client, "basic")) {
            out.put("client", desktop ? "desktop" : "web");
            copy(client, out, "os", "macOS|Windows|Linux|Android|iOS|iPadOS|ChromeOS");
            copy(client, out, "osVersion", "[0-9]+(?:[.][0-9]+){0,3}");
            copy(client, out, "browser", "Chrome|Chromium|Firefox|Edge|Safari|Opera|Samsung Internet|WebView|Edge WebView2|WebKit");
            copy(client, out, "browserVersion", "[0-9]+(?:[.][0-9]+){0,3}");
            copy(client, out, "versionSource", "native|clientHints|userAgent");
            String zone = client.path("timeZone").asText("");
            if (ZoneId.getAvailableZoneIds().contains(zone)) {
                clientZone = ZoneId.of(zone);
                out.put("timeZone", zone);
                out.put("localTimeAtSend", OffsetDateTime.now(clientZone).withNano(0).toString());
            } else if (client.path("offsetMinutes").isInt()) {
                int minutes = client.path("offsetMinutes").intValue();
                if (minutes >= -720 && minutes <= 840) {
                    clientZone = ZoneOffset.ofTotalSeconds(minutes * 60);
                    out.put("localTimeAtSend", OffsetDateTime.now(clientZone).withNano(0).toString());
                }
            }
        }
        if (enabled(client, "hardware")) {
            ObjectNode hardware = out.putObject("hardware");
            copy(client, hardware, "architecture", "arm|arm64|aarch64|x86|x86_64|x64|riscv64");
            copy(client, hardware, "model", "[A-Za-z0-9][A-Za-z0-9 .,_()-]{0,47}");
            if (desktop) {
                copy(client, hardware, "chip", "[A-Za-z0-9][A-Za-z0-9 .,@_()+-]{0,63}");
                copy(client, hardware, "family", "MacBook Pro|MacBook Air|Mac mini|Mac Studio|Mac Pro|iMac|MacBook");
            }
            int cores = client.path("logicalProcessors").asInt();
            if (cores > 0 && cores <= 1024) hardware.put("logicalProcessors", cores);
            hardware.put("source", desktop ? "desktop" : "browser");
        }
        if (enabled(client, "proxy")) {
            String evidence = desktop ? client.path("proxySignal").asText("") : "";
            out.put("proxySignal", switch (evidence) {
                case "system" -> "系统启用了代理或自动配置，当前请求是否经过代理未知";
                case "environment" -> "客户端环境中设置了代理变量，当前请求是否经过代理未知";
                default -> "未知，无法确认是否使用代理或 VPN";
            });
        }
        if (enabled(client, "ip")) {
            InetAddress address = literal(http.getRemoteAddr());
            boolean trusted = address != null && trustedProxies.contains(address);
            if (trusted) address = literal(http.getHeader("X-Real-IP"));
            if (address != null) {
                ObjectNode network = out.putObject("network");
                network.put("ip", address.getHostAddress());
                network.put("source", trusted ? "trustedProxy" : "httpPeer");
                network.put("scope", address.isLoopbackAddress() ? "loopback"
                        : local(address) ? "local" : "observed");
                network.put("note", "仅为服务端或受信网关所见的连接地址，可能是中间节点，未验证公网出口");
            }
        }
        return out.isEmpty() ? Snapshot.EMPTY : new Snapshot(out.toString(), clientZone);
    }

    private static boolean enabled(JsonNode data, String key) {
        return data.path("share").path(key).isBoolean() && data.path("share").path(key).booleanValue();
    }

    private static void copy(JsonNode from, ObjectNode to, String key, String pattern) {
        JsonNode value = from.path(key);
        if (value.isTextual() && value.textValue().length() <= 64 && value.textValue().matches(pattern)) {
            to.put(key, value.textValue());
        }
    }

    private static boolean local(InetAddress address) {
        return address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || (address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc);
    }

    // 只接受数字地址，禁止 DNS 查询、端口、zone id 和多跳字符串。
    private static InetAddress literal(String text) {
        if (text == null || text.length() > 45) return null;
        if (!(text.contains(":") ? text.matches("[0-9a-fA-F:.]+")
                : text.matches("(?:[0-9]{1,3}[.]){3}[0-9]{1,3}"))) return null;
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException invalid) {
            return null;
        }
    }
}
