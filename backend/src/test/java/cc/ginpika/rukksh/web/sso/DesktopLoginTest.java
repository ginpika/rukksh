package cc.ginpika.rukksh.web.sso;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cc.ginpika.rukksh.config.Branding;
import cc.ginpika.rukksh.config.DesktopProps;
import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.web.controller.AuthController;
import cc.ginpika.rukksh.web.controller.DesktopLoginController;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class DesktopLoginTest {
    private static final String LOGIN = "/api/auth/desktop/login";
    private static final String EXCHANGE = "/api/auth/desktop/exchange";
    private static final String STATE = "s".repeat(43);
    // RFC 7636 appendix B
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    private final SsoProps props = new SsoProps();
    private final SsoService sso = mock(SsoService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = mock(Clock.class);
    private final DesktopSessions sessions = new DesktopSessions(clock);
    private final Cookie browser = new Cookie("sso_token", "host-secret");
    private MockMvc mvc;

    @BeforeEach
    void setup() throws Exception {
        props.setServerUrl("https://id.example");
        when(sso.isEnabled()).thenReturn(true);
        when(sso.desktop()).thenReturn(sessions);
        when(sso.loginUrl(anyString())).thenReturn("https://id.example/fallback");
        var user = new SsoUser("42", "test", "<script>", "", "member", "");
        when(sso.session("host-secret")).thenReturn(Optional.of(user));
        when(sso.session("other")).thenReturn(Optional.of(user));
        var interceptor = new SsoInterceptor(props, new DesktopProps(), sso, mapper);
        mvc = MockMvcBuilders.standaloneSetup(new DesktopLoginController(sso, new Branding()),
                new AuthController(sso, props))
                .addMappedInterceptors(new String[]{LOGIN, "/api/auth/me"}, interceptor).build();
    }

    @Test
    void browserHandsOffOnceWithoutLeakingHostIdOrBypassingOwnerGate() throws Exception {
        String query = "?port=49812&state=" + STATE + "&challenge=" + CHALLENGE;
        when(sso.loginUrl("http://localhost" + LOGIN + query + "&returned=1")).thenReturn("https://id.example/sso/login");
        mvc.perform(get(LOGIN + query).accept(MediaType.TEXT_HTML))
                .andExpect(status().isFound()).andExpect(redirectedUrl("https://id.example/sso/login"));
        mvc.perform(get(LOGIN + query + "&returned=1").accept(MediaType.TEXT_HTML))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));
        var html = mvc.perform(get(LOGIN + query).cookie(browser).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(html.contains("host-secret"));
        assertTrue(html.contains("&lt;script&gt;"));
        var matcher = Pattern.compile("name=\"nonce\" value=\"([^\"]+)\"").matcher(html);
        assertTrue(matcher.find());
        String nonce = matcher.group(1);
        mvc.perform(post(LOGIN).cookie(new Cookie("sso_token", "other"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("nonce", nonce))
                .andExpect(status().isForbidden());
        String callback = mvc.perform(post(LOGIN).cookie(browser)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("nonce", nonce))
                .andExpect(status().isSeeOther()).andReturn().getResponse().getHeader("Location");
        assertTrue(callback.startsWith("http://127.0.0.1:49812/callback?state=" + STATE + "&code="));
        assertFalse(callback.contains("host-secret"));
        String code = callback.split("&code=")[1];
        String payload = "{\"code\":\"" + code + "\",\"verifier\":\"" + VERIFIER + "\"}";
        mvc.perform(post(EXCHANGE).contentType(MediaType.APPLICATION_JSON).content(payload.replace(VERIFIER, STATE)))
                .andExpect(status().isUnauthorized());
        var grant = mvc.perform(post(EXCHANGE).contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(grant.contains("host-secret"));
        mvc.perform(post(EXCHANGE).contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isUnauthorized());
        Cookie desktop = new Cookie(sessions.cookieName(), mapper.readTree(grant).get("session").asText());
        mvc.perform(get("/api/auth/me").cookie(desktop)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value("42"));
        props.setOwnerUsernames(List.of("owner"));
        mvc.perform(get("/api/auth/me").cookie(desktop)).andExpect(status().isForbidden());
        mvc.perform(get(LOGIN + query).cookie(browser)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").cookie(desktop)).andExpect(status().isOk());
        verify(sso, never()).revoke(any());
        assertNull(sessions.resolve(desktop.getValue()));
    }

    @Test
    void validatesPortStateAndExpiryAtEveryStep() {
        assertThrows(ResponseStatusException.class, () -> sessions.begin("t", CHALLENGE, STATE, 80));
        assertThrows(ResponseStatusException.class, () -> sessions.begin("t", CHALLENGE, STATE + "&x", 41000));
        String nonce = sessions.begin("t", CHALLENGE, STATE, 41000);
        when(clock.millis()).thenReturn(300_000L);
        assertThrows(ResponseStatusException.class, () -> sessions.approve(nonce, "t"));
        String code = issue();
        when(clock.millis()).thenReturn(360_000L);
        assertThrows(ResponseStatusException.class, () -> sessions.exchange(code, VERIFIER));
        String id = sessions.exchange(issue(), VERIFIER);
        when(clock.millis()).thenReturn(360_000L + DesktopSessions.TTL_SECONDS * 1000);
        assertNull(sessions.resolve(id));
    }

    private String issue() {
        String nonce = sessions.begin("t", CHALLENGE, STATE, 41000);
        String callback = sessions.approve(nonce, "t");
        assertThrows(ResponseStatusException.class, () -> sessions.approve(nonce, "t"));
        return callback.split("&code=")[1];
    }

    @Test
    void revokingUpstreamInvalidatesAllGrantsAndSessions() {
        String id = sessions.exchange(issue(), VERIFIER);
        String code = issue();
        sessions.revoke("t");
        assertNull(sessions.resolve(id));
        assertThrows(ResponseStatusException.class, () -> sessions.exchange(code, VERIFIER));
    }

    @Test
    void disabledSsoDoesNotIssueDesktopSessions() throws Exception {
        when(sso.isEnabled()).thenReturn(false);
        mvc.perform(post(EXCHANGE).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/auth/sso")).andExpect(jsonPath("$.enabled").value(false));
    }
}
