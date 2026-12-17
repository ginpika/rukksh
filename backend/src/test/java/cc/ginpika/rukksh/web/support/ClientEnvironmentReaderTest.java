package cc.ginpika.rukksh.web.support;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientEnvironmentReaderTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MockHttpServletRequest http = new MockHttpServletRequest();
    private final ClientEnvironmentReader reader = new ClientEnvironmentReader("");

    @Test
    void basicOnlyAndMissingClientsDoNotExposeOptionalFields() throws Exception {
        var client = json.readTree("""
                {"share":{"basic":true,"ip":"true"},"client":"web","timeZone":"Asia/Kathmandu",
                 "os":"macOS","osVersion":"26.4","browser":"Chrome","model":"private","raw":"secret",
                 "chip":"Apple M5","proxySignal":"system","ip":"1.2.3.4"}
                """);
        var result = json.readTree(reader.capture(http, client).json());
        assertEquals("Asia/Kathmandu", reader.capture(http, client).zone().getId());
        assertNull(reader.capture(http, json.readTree("{\"timeZone\":\"Asia/Kathmandu\"}")).zone());
        assertEquals("Chrome", result.path("browser").asText());
        assertEquals("26.4", result.path("osVersion").asText());
        assertTrue(result.path("localTimeAtSend").asText().endsWith("+05:45"));
        assertFalse(result.has("network") || result.has("hardware") || result.has("proxySignal"));
        assertFalse(result.toString().contains("secret"));
        assertEquals(ClientEnvironmentTool.Snapshot.EMPTY, reader.capture(http, null));
        assertEquals(ClientEnvironmentTool.Snapshot.EMPTY, reader.capture(http, json.createObjectNode()));
        var tool = new ClientEnvironmentTool();
        assertFalse(tool.agentsMayCall());
        assertEquals(java.util.Set.of(ToolSurface.CHAT), tool.surfaces());
    }

    @Test
    void noClientChosenAddressOrUntrustedForwarding() throws Exception {
        var client = json.readTree("""
                {"share":{"ip":true},"ip":"192.0.2.3"}
                """);
        http.setRemoteAddr("127.0.0.1");
        http.addHeader("X-Forwarded-For", "192.0.2.4");
        http.addHeader("X-Real-IP", "203.0.113.1");
        var network = json.readTree(reader.capture(http, client).json()).path("network");
        assertEquals("127.0.0.1", network.path("ip").asText());
        assertEquals("loopback", network.path("scope").asText());
        var proxy = new ClientEnvironmentReader("::1, 127.0.0.1");
        network = json.readTree(proxy.capture(http, client).json()).path("network");
        assertEquals("203.0.113.1", network.path("ip").asText());
        assertEquals("trustedProxy", network.path("source").asText());
        http.removeHeader("X-Real-IP");
        http.addHeader("X-Real-IP", "localhost");
        assertFalse(json.readTree(proxy.capture(http, client).json()).has("network"));
    }

    @Test
    void desktopHardwareAndProxyEvidenceAreLimitedAndNeverInferredFromWebRequests() throws Exception {
        var client = json.readTree("""
                {"share":{"basic":true,"hardware":true,"proxy":true},"client":"desktop",
                 "model":"Mac17,2","family":"MacBook Pro","chip":"Apple M5","proxySignal":"system",
                 "timeZone":"bad","offsetMinutes":480,"osVersion":"fake","browser":"fake","serial":"private"}
                """);
        var result = json.readTree(reader.capture(http, client).json());
        assertEquals("+08:00", reader.capture(http, client).zone().getId());
        assertTrue(result.path("localTimeAtSend").asText().endsWith("+08:00"));
        assertEquals("Apple M5", result.path("hardware").path("chip").asText());
        assertTrue(result.path("proxySignal").asText().contains("未知"));
        assertFalse(result.has("browser") || result.has("osVersion") || result.has("serial"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) client).put("client", "web");
        var web = json.readTree(reader.capture(http, client).json());
        assertFalse(web.path("hardware").has("chip"));
        assertFalse(web.path("proxySignal").asText().contains("启用"));
    }
}
