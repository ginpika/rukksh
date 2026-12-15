package cc.ginpika.rukksh.ai.llm;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.ai.core.tool.ToolOutput;
import cc.ginpika.rukksh.ai.runtime.CalibratedTokenEstimator;
import cc.ginpika.rukksh.ai.runtime.ContextWindowManager;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.config.*;
import cc.ginpika.rukksh.config.dto.SettingsDtos;
import cc.ginpika.rukksh.config.store.SettingsStore;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class GoogleAiProtocolTest {
    private static final String PNG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl1sAAAAASUVORK5CYII=";
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void urlResolutionSupportsOfficialRootsProxiesAndPastedEndpoints() {
        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-neon:streamGenerateContent?alt=sse",
                GoogleGenerateContentRequest.generateUrl("https://generativelanguage.googleapis.com", "gemini-4-neon").toString());
        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-neon:streamGenerateContent?alt=sse",
                GoogleGenerateContentRequest.generateUrl("https://generativelanguage.googleapis.com/v1beta/", "models/gemini-4-neon").toString());
        assertEquals(
                "https://generativelanguage.googleapis.com/v1/models/gemini-4-neon:streamGenerateContent?alt=sse",
                GoogleGenerateContentRequest.generateUrl("https://generativelanguage.googleapis.com/v1", "gemini-4-neon").toString());
        assertEquals(
                "https://proxy.example.test/gemini/v1beta/models/gemini-4-neon:streamGenerateContent?alt=sse",
                GoogleGenerateContentRequest.generateUrl("https://proxy.example.test/gemini", "gemini-4-neon").toString());
        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-neon:streamGenerateContent?alt=sse",
                GoogleGenerateContentRequest.generateUrl(
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-neon:generateContent",
                        "gemini-4-neon").toString());
        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-neon",
                GoogleGenerateContentRequest.modelInfoUrl("https://generativelanguage.googleapis.com/v1beta/", "models/gemini-4-neon").toString());
        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models",
                GoogleGenerateContentRequest.modelsListUrl("https://generativelanguage.googleapis.com").toString());
        assertThrows(IllegalArgumentException.class,
                () -> GoogleGenerateContentRequest.generateUrl("https://generativelanguage.googleapis.com", "../secret"));
    }

    @Test
    void modelFormatAndReasoningCapabilitiesExposeGemini4NeonLevels() {
        assertEquals(ModelApiFormat.GOOGLE_AI, ModelApiFormat.fromWireValue("google-ai"));
        assertEquals("google", ModelApiFormat.GOOGLE_AI.calibrationPrefix());
        assertEquals(List.of("low", "medium", "high", "xhigh"),
                ModelReasoning.efforts("gemini-4-neon", ModelApiFormat.GOOGLE_AI));
        assertEquals(List.of("low", "medium", "high", "xhigh"),
                ModelReasoning.efforts("models/gemini-4-neon", ModelApiFormat.GOOGLE_AI));
        assertEquals(List.of("low", "medium", "high"),
                ModelReasoning.efforts("gemini-3.1-pro-preview", ModelApiFormat.GOOGLE_AI));
        assertEquals(List.of(), ModelReasoning.efforts("gemini-2.0-flash", ModelApiFormat.GOOGLE_AI));
        assertEquals(List.of(), ModelReasoning.efforts("gemini-4-neon", ModelApiFormat.ANTHROPIC_MESSAGES));
        assertTrue(ModelReasoning.supportsGoogleThoughts("gemini-4-neon"));
        assertTrue(ModelReasoning.supportsGoogleThoughts("gemini-2.5-pro"));
        assertFalse(ModelReasoning.supportsGoogleThoughts("gemini-2.0-flash"));
        assertFalse(ModelReasoning.supportsGoogleThoughts("gemini-2.5-flash-image"));
    }

    @Test
    void requestBodyMapsSystemMultimodalToolsThinkingAndSkipSignatureForHistoricalCalls() {
        ModelTarget neon = new ModelTarget("https://generativelanguage.googleapis.com/v1beta",
                "AIza-fixture", "gemini-4-neon", ModelApiFormat.GOOGLE_AI, 65536);

        ObjectNode source = json.createObjectNode();
        source.put("reasoning_effort", "xhigh");
        source.put("temperature", 0.3);
        source.put("top_p", 0.9);
        source.put("stop", "END");
        ArrayNode messages = source.putArray("messages");
        messages.addObject().put("role", "system").put("content", "你是 rukksh 助手。");
        ObjectNode user = messages.addObject().put("role", "user");
        ArrayNode userParts = user.putArray("content");
        userParts.addObject().put("type", "text").put("text", "看看这张截图");
        userParts.addObject().put("type", "image_url").putObject("image_url").put("url", PNG);

        // Historical tool call without _google_content (e.g. replayed from SQLite or switched from another model)
        ObjectNode histAsst = messages.addObject().put("role", "assistant").put("content", "我先查一下。");
        ArrayNode histCalls = histAsst.putArray("tool_calls");
        histCalls.addObject().put("id", "old_call_1").put("type", "function")
                .putObject("function").put("name", "list_files").put("arguments", "{\"path\":\".\"}");
        histCalls.addObject().put("id", "old_call_2").put("type", "function")
                .putObject("function").put("name", "list_terminals").put("arguments", "{}");

        messages.addObject().put("role", "tool").put("tool_call_id", "old_call_1").put("content", "{\"files\":[\"a.txt\"]}");
        messages.addObject().put("role", "tool").put("tool_call_id", "old_call_2").put("content", "no active terminals");
        messages.add(ToolOutput.observation(json, "old_call_1", List.of(PNG)));

        ArrayNode tools = source.putArray("tools");
        ObjectNode fn1 = tools.addObject().put("type", "function").putObject("function")
                .put("name", "list_files").put("description", "列出文件");
        ObjectNode schema1 = fn1.putObject("parameters").put("type", "object").put("$schema", "http://json-schema.org/draft-07/schema#");
        schema1.putObject("properties").putObject("path").put("type", "string");
        schema1.putArray("required").add("path");

        ObjectNode fn2 = tools.addObject().put("type", "function").putObject("function")
                .put("name", "list_terminals").put("description", "列出终端");
        fn2.putObject("parameters").put("type", "object").putObject("properties");
        source.put("tool_choice", "none");

        ObjectNode wire = GoogleGenerateContentRequest.body(source, neon);

        assertEquals("你是 rukksh 助手。", wire.path("systemInstruction").path("parts").get(0).path("text").asText());
        assertEquals("image/png", wire.path("contents").get(0).path("parts").get(1).path("inlineData").path("mimeType").asText());
        assertTrue(ToolOutput.isImageBlock(wire.path("contents").get(0).path("parts").get(1)));
        assertTrue(CalibratedTokenEstimator.containsImage(wire));

        JsonNode modelTurn = wire.path("contents").get(1);
        assertEquals("model", modelTurn.path("role").asText());
        assertEquals("list_files", modelTurn.path("parts").get(1).path("functionCall").path("name").asText());
        assertEquals(GoogleGenerateContentRequest.SKIP_THOUGHT_SIGNATURE,
                modelTurn.path("parts").get(1).path("thoughtSignature").asText());
        assertTrue(modelTurn.path("parts").get(2).path("thoughtSignature").isMissingNode());

        JsonNode toolTurn = wire.path("contents").get(2);
        assertEquals("user", toolTurn.path("role").asText());
        assertEquals("list_files", toolTurn.path("parts").get(0).path("functionResponse").path("name").asText());
        assertEquals("a.txt", toolTurn.path("parts").get(0).path("functionResponse").path("response").path("files").get(0).asText());
        assertTrue(toolTurn.path("parts").get(0).path("functionResponse").path("id").isMissingNode());
        assertEquals("list_terminals", toolTurn.path("parts").get(1).path("functionResponse").path("name").asText());
        assertEquals("no active terminals", toolTurn.path("parts").get(1).path("functionResponse").path("response").path("result").asText());
        // Observation text + inlineData appear right after functionResponse parts in the same user turn
        assertTrue(toolTurn.path("parts").get(2).path("text").asText().contains("截图观察"));
        assertEquals("image/png", toolTurn.path("parts").get(3).path("inlineData").path("mimeType").asText());

        // Tool declarations: parametersJsonSchema present for fn1 ($schema stripped), omitted for zero-arg fn2
        JsonNode decls = wire.path("tools").get(0).path("functionDeclarations");
        assertTrue(decls.get(0).path("parametersJsonSchema").has("properties"));
        assertFalse(decls.get(0).path("parametersJsonSchema").has("$schema"));
        assertTrue(decls.get(1).path("parametersJsonSchema").isMissingNode());
        assertEquals("NONE", wire.path("toolConfig").path("functionCallingConfig").path("mode").asText());

        // tool_choice required and named function mapping
        source.put("tool_choice", "required");
        assertEquals("ANY", GoogleGenerateContentRequest.body(source, neon)
                .path("toolConfig").path("functionCallingConfig").path("mode").asText());
        source.putObject("tool_choice").put("type", "function").putObject("function").put("name", "list_files");
        JsonNode namedChoice = GoogleGenerateContentRequest.body(source, neon)
                .path("toolConfig").path("functionCallingConfig");
        assertEquals("ANY", namedChoice.path("mode").asText());
        assertEquals("list_files", namedChoice.path("allowedFunctionNames").get(0).asText());

        // Generation config & thinkingConfig
        JsonNode gen = wire.path("generationConfig");
        assertEquals(65536, gen.path("maxOutputTokens").asInt());
        assertEquals(0.3, gen.path("temperature").asDouble(), 1e-6);
        assertEquals(0.9, gen.path("topP").asDouble(), 1e-6);
        assertEquals("END", gen.path("stopSequences").get(0).asText());
        assertEquals("XHIGH", gen.path("thinkingConfig").path("thinkingLevel").asText());
        assertTrue(gen.path("thinkingConfig").path("includeThoughts").asBoolean());

        // Token estimator ignores _google_content and thoughtSignature bloat
        ObjectNode bloated = json.createObjectNode().put("role", "assistant").put("content", "短回答");
        long baseline = CalibratedTokenEstimator.estimateRaw(bloated);
        bloated.putObject("_google_content").put("model", "gemini-4-neon")
                .putArray("parts").addObject().put("text", "短回答").put("thoughtSignature", "A".repeat(4000));
        assertEquals(baseline, CalibratedTokenEstimator.estimateRaw(bloated));
    }

    @Test
    void defaultThinkingIncludesThoughtsForNeonOnlyAndOmitsForLegacyGemini() {
        ModelTarget neon = new ModelTarget("https://generativelanguage.googleapis.com/v1beta",
                "k", "gemini-4-neon", ModelApiFormat.GOOGLE_AI);
        ModelTarget legacy = new ModelTarget("https://generativelanguage.googleapis.com/v1beta",
                "k", "gemini-2.0-flash", ModelApiFormat.GOOGLE_AI);
        ObjectNode source = json.createObjectNode();
        source.putArray("messages").addObject().put("role", "user").put("content", "你好");

        ObjectNode neonWire = GoogleGenerateContentRequest.body(source, neon);
        assertTrue(neonWire.path("generationConfig").path("thinkingConfig").path("includeThoughts").asBoolean());
        assertTrue(neonWire.path("generationConfig").path("thinkingConfig").path("thinkingLevel").isMissingNode());

        ObjectNode legacyWire = GoogleGenerateContentRequest.body(source, legacy);
        assertTrue(legacyWire.path("generationConfig").isMissingNode());
    }

    @Test
    void streamUsageCalculationAndOutputBudgetGuardWorkForGoogleAi() throws IOException {
        String sse = """
                data: {"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"先分析问题。"}]}}],"usageMetadata":{"promptTokenCount":120,"thoughtsTokenCount":15,"totalTokenCount":135}}

                data: {"candidates":[{"content":{"role":"model","parts":[{"text":"结论是 42。"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":120,"cachedContentTokenCount":80,"candidatesTokenCount":10,"thoughtsTokenCount":25,"totalTokenCount":155}}

                """;
        StringBuilder streamedReasoning = new StringBuilder();
        StringBuilder streamedText = new StringBuilder();
        var stream = new GoogleGenerateContentStream(json, (r, c) -> {
            if (r != null) streamedReasoning.append(r);
            if (c != null) streamedText.append(c);
        }, () -> {});
        stream.read(new BufferedReader(new StringReader(sse)));

        assertEquals("先分析问题。", streamedReasoning.toString());
        assertEquals("结论是 42。", streamedText.toString());
        assertEquals("stop", stream.finishReason());
        var usage = stream.usage();
        assertNotNull(usage);
        assertEquals("reported", usage.quality());
        assertEquals(120L, usage.promptTokens());
        assertEquals(35L, usage.completionTokens());
        assertEquals(155L, usage.totalTokens());
        assertEquals(80L, usage.cachedTokens());
        assertEquals(25L, usage.reasoningTokens());

        // MAX_TOKENS truncates cleanly to finishReason="length" without dispatching tool calls
        String truncatedToolSse = """
                data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"write_file","args":{"path":"a.txt"}}}]},"finishReason":"MAX_TOKENS"}]}

                """;
        var truncatedStream = new GoogleGenerateContentStream(json, null, () -> {});
        truncatedStream.read(new BufferedReader(new StringReader(truncatedToolSse)));
        assertEquals("length", truncatedStream.finishReason());
        assertTrue(truncatedStream.message("gemini-4-neon").path("tool_calls").isMissingNode());

        // MALFORMED_FUNCTION_CALL raises a retryable IOException
        String malformedSse = "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[]},\"finishReason\":\"MALFORMED_FUNCTION_CALL\"}]}\n\n";
        var malformedStream = new GoogleGenerateContentStream(json, null, () -> {});
        assertThrows(IOException.class, () -> malformedStream.read(new BufferedReader(new StringReader(malformedSse))));

        // ContextWindowManager & ContextProps respect explicit Google AI maxOutputTokens
        ContextProps ctxProps = new ContextProps();
        ModelTarget bounded = new ModelTarget("https://generativelanguage.googleapis.com/v1beta",
                "k", "gemini-4-neon", ModelApiFormat.GOOGLE_AI, 16384);
        assertEquals(16384, ctxProps.outputReserve(bounded));
        ObjectNode smallBody = json.createObjectNode();
        smallBody.putArray("messages").addObject().put("role", "user").put("content", "测试");
        assertTrue(new ContextWindowManager.WindowGuard().admit(json, smallBody, 16384, 512, null, bounded).overflow());
    }

    @Test
    void settingsServicePersistsGoogleAiModelAndExposesReasoningEfforts() {
        var ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
                CREATE TABLE llm_model(
                  id TEXT PRIMARY KEY, name TEXT, base_url TEXT, api_key TEXT, model TEXT,
                  context_window INTEGER, max_output_tokens INTEGER, api_format TEXT,
                  created_at INTEGER, updated_at INTEGER
                )""");
        jdbc.execute("CREATE TABLE app_setting(id INTEGER PRIMARY KEY, default_model_id TEXT, updated_at INTEGER)");
        jdbc.execute("CREATE TABLE embedding_config(id INTEGER PRIMARY KEY, mode TEXT, llm_model_id TEXT, base_url TEXT, api_key TEXT, model TEXT, updated_at INTEGER)");
        jdbc.execute("CREATE TABLE rerank_config(id INTEGER PRIMARY KEY, mode TEXT, llm_model_id TEXT, base_url TEXT, api_key TEXT, model TEXT, updated_at INTEGER)");
        try {
            var store = new SettingsStore(jdbc);
            var service = new SettingsService(new LlmProps(), store);
            var view = service.createModel(new SettingsDtos.ModelRequest(
                    "Gemini 4 Neon", "https://generativelanguage.googleapis.com/v1beta",
                    "AIza-secret", "gemini-4-neon", 1_048_576, 65_536, "google-ai"));
            assertEquals(1, view.models().size());
            var saved = view.models().getFirst();
            assertEquals("google-ai", saved.apiFormat());
            assertEquals(1_048_576, saved.contextWindow());
            assertEquals(65_536, saved.maxOutputTokens());
            assertEquals(List.of("low", "medium", "high", "xhigh"), saved.reasoningEfforts());

            var resolved = service.resolveChat(saved.id());
            assertEquals(ModelApiFormat.GOOGLE_AI, resolved.target().apiFormat());
            assertEquals("gemini-4-neon", resolved.target().model());
            assertEquals(1_048_576, resolved.contextWindow());
            assertEquals(65_536, resolved.maxOutputTokens());
        } finally {
            ds.destroy();
        }
    }

    @Nested
    @Timeout(5)
    @EnabledIfEnvironmentVariable(named = "RUKKSH_TEST_LOOPBACK", matches = "true",
            disabledReason = "HTTP 回环测试需要显式启用；受限环境跳过，不重复尝试绑定端口")
    class LoopbackTransportTests {

        @Test
        void multiRoundToolLoopPreservesThoughtSignatureAndNativeIdsOverSse() throws Exception {
            List<String> capturedKeys = new ArrayList<>();
            List<JsonNode> capturedBodies = new ArrayList<>();
            AtomicInteger round = new AtomicInteger();

            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/gemini-4-neon:streamGenerateContent", exchange -> {
                assertEquals("alt=sse", exchange.getRequestURI().getQuery());
                capturedKeys.add(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
                capturedBodies.add(json.readTree(exchange.getRequestBody().readAllBytes()));
                int current = round.getAndIncrement();
                String sse = current == 0
                        ? """
                          data: {"candidates":[{"content":{"role":"model","parts":[{"thought":true,"text":"先调用两个工具"}]}}]}

                          data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"goog-id-1","name":"lookup","args":{"q":"alpha"}},"thoughtSignature":"enc-sig-neon-99"},{"functionCall":{"name":"ping","args":{}}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":50,"candidatesTokenCount":20,"thoughtsTokenCount":10,"totalTokenCount":80}}

                          """
                        : """
                          data: {"candidates":[{"content":{"role":"model","parts":[{"text":"已完成查询：alpha=OK, ping=pong"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":90,"candidatesTokenCount":12,"thoughtsTokenCount":4,"totalTokenCount":106}}

                          """;
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            try {
                var usageService = mock(TokenUsageService.class);
                var client = new OpenAiChatClient(new LlmProps(), mock(SettingsService.class), json, usageService);
                ModelTarget target = new ModelTarget(
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta",
                        "AIza-test-key", "gemini-4-neon", ModelApiFormat.GOOGLE_AI, 65536);

                ObjectNode body = json.createObjectNode();
                body.put("reasoning_effort", "high");
                body.putArray("messages").addObject().put("role", "user").put("content", "请查 alpha 并 ping");
                ArrayNode tools = body.putArray("tools");
                tools.addObject().put("type", "function").putObject("function").put("name", "lookup")
                        .putObject("parameters").put("type", "object").putObject("properties")
                        .putObject("q").put("type", "string");
                tools.addObject().put("type", "function").putObject("function").put("name", "ping")
                        .putObject("parameters").put("type", "object").putObject("properties");

                ModelLoop.Result result = new ModelLoop(client).run(new ModelLoop.Spec(
                        target, "chat", body, false,
                        calls -> List.of("{\"value\":\"OK\"}", "pong"),
                        null, null));

                assertEquals(ModelLoop.End.ANSWERED, result.end());
                assertEquals("已完成查询：alpha=OK, ping=pong", result.content());
                assertEquals(List.of("AIza-test-key", "AIza-test-key"), capturedKeys);
                assertEquals(2, capturedBodies.size());

                // Round 1 sent HIGH thinkingLevel
                assertEquals("HIGH", capturedBodies.get(0).path("generationConfig").path("thinkingConfig").path("thinkingLevel").asText());

                // Round 2 echoed exact thoughtSignature on first functionCall, native id on first functionResponse, no synthetic id on second
                JsonNode round2Contents = capturedBodies.get(1).path("contents");
                JsonNode echoedModelParts = round2Contents.get(1).path("parts");
                assertEquals("enc-sig-neon-99", echoedModelParts.get(1).path("thoughtSignature").asText());
                assertEquals("goog-id-1", echoedModelParts.get(1).path("functionCall").path("id").asText());
                assertTrue(echoedModelParts.get(2).path("functionCall").path("id").isMissingNode());

                JsonNode fnResponses = round2Contents.get(2).path("parts");
                assertEquals("lookup", fnResponses.get(0).path("functionResponse").path("name").asText());
                assertEquals("goog-id-1", fnResponses.get(0).path("functionResponse").path("id").asText());
                assertEquals("OK", fnResponses.get(0).path("functionResponse").path("response").path("value").asText());
                assertEquals("ping", fnResponses.get(1).path("functionResponse").path("name").asText());
                assertTrue(fnResponses.get(1).path("functionResponse").path("id").isMissingNode());
                assertEquals("pong", fnResponses.get(1).path("functionResponse").path("response").path("result").asText());

                var usageCaptor = ArgumentCaptor.forClass(TokenUsageService.Usage.class);
                verify(usageService, times(2)).record(eq("chat"), eq(target), usageCaptor.capture(), eq("success"));
                assertEquals(30L, usageCaptor.getAllValues().get(0).completionTokens());
                assertEquals(10L, usageCaptor.getAllValues().get(0).reasoningTokens());
            } finally {
                server.stop(0);
            }
        }

        @Test
        void metadataProbeAndConnectivityTestSupportGoogleAiAndUseLowEffort() throws Exception {
            List<JsonNode> chatBodies = new ArrayList<>();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/gemini-4-neon", exchange -> {
                assertEquals("AIza-probe", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith(":streamGenerateContent")) {
                    chatBodies.add(json.readTree(exchange.getRequestBody().readAllBytes()));
                    String sse = "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"正常\"}]},\"finishReason\":\"STOP\"}]}\n\n";
                    byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var out = exchange.getResponseBody()) { out.write(bytes); }
                } else {
                    byte[] bytes = "{\"name\":\"models/gemini-4-neon\",\"inputTokenLimit\":1048576,\"outputTokenLimit\":65536}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var out = exchange.getResponseBody()) { out.write(bytes); }
                }
            });
            server.start();
            try {
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
                ModelTarget target = new ModelTarget(baseUrl, "AIza-probe", "gemini-4-neon", ModelApiFormat.GOOGLE_AI);
                var settings = mock(SettingsService.class);
                when(settings.requireModelTarget("g1")).thenReturn(target);

                var metaClient = new ModelMetaClient(json);
                var chatClient = new OpenAiChatClient(new LlmProps(), settings, json, mock(TokenUsageService.class));
                var connectivity = new ModelConnectivityService(settings, metaClient, chatClient,
                        mock(EmbeddingClient.class), mock(RerankClient.class));

                assertEquals(1_048_576, connectivity.probeContextWindow(target));
                assertEquals(1_048_576, connectivity.fetchContextWindow(
                        new SettingsDtos.ContextWindowRequest(baseUrl, "AIza-probe", "gemini-4-neon", "google-ai")).contextWindow());

                var testView = connectivity.testModel("g1");
                assertTrue(testView.ok(), () -> "Expected ok testView, error=" + testView.error());
                assertEquals("正常", testView.reply());
                assertEquals(1, chatBodies.size());
                assertEquals("LOW", chatBodies.getFirst().path("generationConfig").path("thinkingConfig").path("thinkingLevel").asText());
            } finally {
                server.stop(0);
            }
        }

        @Test
        void metadataProbeFallsBackToModelsListAndOpenAiStripsGoogleNativeContent() throws Exception {
            List<JsonNode> openAiRequests = new ArrayList<>();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/gemini-4-neon", exchange -> {
                exchange.sendResponseHeaders(404, 0);
                exchange.close();
            });
            server.createContext("/v1beta/models", exchange -> {
                byte[] bytes = "{\"models\":[{\"name\":\"models/gemini-4-neon\",\"inputTokenLimit\":1048576}]}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            server.createContext("/chat/completions", exchange -> {
                openAiRequests.add(json.readTree(exchange.getRequestBody().readAllBytes()));
                byte[] bytes = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            try {
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
                assertEquals(1_048_576, new ModelMetaClient(json)
                        .fetchContextWindow(baseUrl, "AIza-list", "gemini-4-neon", ModelApiFormat.GOOGLE_AI));

                var client = new OpenAiChatClient(new LlmProps(), mock(SettingsService.class), json, mock(TokenUsageService.class));
                ObjectNode body = json.createObjectNode();
                ObjectNode prev = body.putArray("messages").addObject().put("role", "assistant").put("content", "hi");
                prev.putObject(GoogleGenerateContentRequest.NATIVE_CONTENT).put("model", "gemini-4-neon")
                        .putArray("parts").addObject().put("text", "hi").put("thoughtSignature", "sig");
                client.chatRaw(new ModelTarget(baseUrl, "sk-k", "gpt-5"), body);
                assertEquals(1, openAiRequests.size());
                assertFalse(openAiRequests.getFirst().path("messages").get(0).has(GoogleGenerateContentRequest.NATIVE_CONTENT));
            } finally {
                server.stop(0);
            }
        }

        @Test
        void blockedPromptAndMidStreamErrorProduceTypedFailures() throws Exception {
            AtomicInteger mode = new AtomicInteger();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1beta/models/gemini-4-neon:streamGenerateContent", exchange -> {
                String sse = switch (mode.get()) {
                    case 0 -> "data: {\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}\n\n";
                    case 1 -> "data: {\"error\":{\"code\":429,\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"quota exceeded\"}}\n\n";
                    default -> "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"截断\"}]}}]}\n\n";
                };
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            try {
                var client = new OpenAiChatClient(new LlmProps(), mock(SettingsService.class), json, mock(TokenUsageService.class));
                ModelTarget target = new ModelTarget("http://127.0.0.1:" + server.getAddress().getPort(),
                        "AIza-k", "gemini-4-neon", ModelApiFormat.GOOGLE_AI);
                ObjectNode body = json.createObjectNode();
                body.putArray("messages").addObject().put("role", "user").put("content", "测试");

                mode.set(0);
                var blocked = assertThrows(OpenAiChatClient.ChatFailure.class, () -> client.chatRaw(target, body));
                assertEquals(400, blocked.status());
                assertFalse(blocked.retryable());

                mode.set(1);
                var rateLimited = assertThrows(OpenAiChatClient.ChatFailure.class, () -> client.chatRaw(target, body));
                assertEquals(429, rateLimited.status());
                assertTrue(rateLimited.retryable());

                mode.set(2);
                var truncated = assertThrows(OpenAiChatClient.ChatFailure.class, () -> client.chatRaw(target, body));
                assertTrue(truncated.retryable());
                assertTrue(truncated.getMessage().contains("完成前断开"));
            } finally {
                server.stop(0);
            }
        }
    }
}
