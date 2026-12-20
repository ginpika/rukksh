package cc.ginpika.rukksh.ai.llm;

import cc.ginpika.rukksh.config.LlmProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * OpenAI 兼容 Embedding 客户端（POST {base}/embeddings）。
 * base-url 需指向带版本前缀的端点，如 https://api.openai.com/v1。
 *
 * <p>未配置 base/key/model 时 embed() 返回 empty（keyword/图检索仍可用，向量层空跑）；
 * 已配置但调用失败直接抛错（灌入方应感知，不静默降级）。
 */
@Component
public class EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final long QUERY_CACHE_TTL_MS = 60_000L;
    private static final int QUERY_CACHE_MAX = 64;
    private static final ThreadLocal<Long> CALL_TIMEOUT_MS = new ThreadLocal<>();

    private record CachedVector(float[] vec, long expiresAt) {}
    private final java.util.Map<String, CachedVector> queryCache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(QUERY_CACHE_MAX, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, CachedVector> eldest) {
                    return size() > QUERY_CACHE_MAX;
                }
            });

    /** 在交互式召回读路径上设置单次截止时间（零重试 + 60s 查询向量缓存），防止上游抖动阻塞 TTFT。 */
    public static <T> T withCallTimeout(long timeoutMs, java.util.function.Supplier<T> action) {
        Long prev = CALL_TIMEOUT_MS.get();
        if (timeoutMs > 0) {
            CALL_TIMEOUT_MS.set(timeoutMs);
        }
        try {
            return action.get();
        } finally {
            if (prev == null) CALL_TIMEOUT_MS.remove();
            else CALL_TIMEOUT_MS.set(prev);
        }
    }

    private final LlmProps props;
    private final SettingsService settings;
    private final ObjectMapper objectMapper;
    private final TokenUsageService tokenUsage;
    private final OkHttpClient client;

    public EmbeddingClient(LlmProps props, SettingsService settings, ObjectMapper objectMapper,
                           TokenUsageService tokenUsage) {
        this.props = props;
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.tokenUsage = tokenUsage;
        this.client = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(props.getTimeoutMs(), TimeUnit.MILLISECONDS)
                .build();
    }

    /** 当前 Embedding 端点是否就绪（设置页配置或 .env 任一） */
    public boolean configured() {
        return settings.embeddingConfigured();
    }

    /** 当前 Embedding 模型名（未配置为空串） */
    public String model() {
        return settings.resolveEmbedding().model();
    }

    /** 按当前运行时 Embedding 配置向量化 */
    public Optional<float[]> embed(String text) {
        return embed(settings.resolveEmbedding(), text);
    }

    public Optional<float[]> embed(ModelTarget target, String text) {
        return embed(target, text, TokenUsageService.SOURCE_EMBEDDING);
    }

    private static final int MAX_RETRIES = 2;

    /** 批量向量化：一次 HTTP 请求批量嵌入（网关不兼容数组输入时自动降级逐条），大幅降低入库与回填延迟 */
    public java.util.List<float[]> embedBatch(java.util.List<String> texts) {
        return embedBatch(settings.resolveEmbedding(), texts, TokenUsageService.SOURCE_EMBEDDING);
    }

    public java.util.List<float[]> embedBatch(ModelTarget target, java.util.List<String> texts, String source) {
        if (!target.configured() || texts == null || texts.isEmpty()) {
            return java.util.List.of();
        }
        if (texts.size() == 1) {
            return embed(target, texts.get(0), source).map(java.util.List::of).orElse(java.util.List.of());
        }
        boolean attempted = false, succeeded = false;
        TokenUsageService.Usage usage = null;
        try {
            Request request = new Request.Builder()
                    .url(join(target.baseUrl(), "embeddings"))
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(Map.of("model", target.model(), "input", texts)),
                            JSON))
                    .header("Authorization", "Bearer " + target.apiKey())
                    .build();
            attempted = true;
            try (Response response = executeWithRetry(request)) {
                if (!response.isSuccessful() || response.body() == null) {
                    throw new IOException("embedding batch HTTP " + response.code());
                }
                JsonNode root = objectMapper.readTree(response.body().string());
                usage = UsageParser.parse(root.path("usage"), true);
                JsonNode data = root.path("data");
                if (!data.isArray() || data.size() != texts.size()) {
                    throw new IOException("embedding batch size mismatch");
                }
                float[][] out = new float[texts.size()][];
                for (int i = 0; i < data.size(); i++) {
                    JsonNode item = data.get(i);
                    int idx = item.path("index").isInt() ? item.path("index").asInt() : i;
                    JsonNode arr = item.path("embedding");
                    if (!arr.isArray() || arr.isEmpty() || idx < 0 || idx >= texts.size()) {
                        throw new IOException("embedding batch item invalid");
                    }
                    float[] vec = new float[arr.size()];
                    for (int j = 0; j < arr.size(); j++) vec[j] = (float) arr.get(j).asDouble();
                    out[idx] = vec;
                }
                succeeded = true;
                return java.util.Arrays.asList(out);
            }
        } catch (IOException e) {
            // Interactive ranking must not turn one failed request into dozens of serial retries.
            if (CALL_TIMEOUT_MS.get() != null) return java.util.List.of();
            log.debug("批量 embedding 失败，降级为逐条嵌入: {}", e.getMessage());
            java.util.List<float[]> fallback = new java.util.ArrayList<>(texts.size());
            for (String t : texts) {
                fallback.add(embed(target, t, source).orElse(null));
            }
            return fallback;
        } finally {
            if (attempted && succeeded) {
                if (usage == null) {
                    long est = texts.stream().mapToLong(TokenUsageService::estimateTokens).sum();
                    usage = TokenUsageService.Usage.estimated(est, 0);
                }
                tokenUsage.record(source, target, usage, "success");
            }
        }
    }

    public Optional<float[]> embed(ModelTarget target, String text, String source) {
        if (!target.configured()) {
            log.debug("embedding 未配置，跳过向量化");
            return Optional.empty();
        }
        Long callTimeout = CALL_TIMEOUT_MS.get();
        boolean fastRecall = callTimeout != null && callTimeout > 0;
        String cacheKey = fastRecall && text != null && text.length() <= 2000
                ? target.baseUrl() + "|" + target.model() + "|" + text : null;
        if (cacheKey != null) {
            CachedVector hit = queryCache.get(cacheKey);
            if (hit != null && hit.expiresAt() > System.currentTimeMillis()) {
                return Optional.of(hit.vec().clone());
            }
        }
        boolean attempted = false, succeeded = false;
        TokenUsageService.Usage usage = null;
        try {
            Request request = new Request.Builder()
                    .url(join(target.baseUrl(), "embeddings"))
                    .post(RequestBody.create(
                            objectMapper.writeValueAsString(Map.of("model", target.model(), "input", text)),
                            JSON))
                    .header("Authorization", "Bearer " + target.apiKey())
                    .build();
            attempted = true;
            try (Response response = fastRecall ? executeFast(request, callTimeout) : executeWithRetry(request)) {
                if (!response.isSuccessful() || response.body() == null) {
                    throw new IOException("embedding HTTP " + response.code());
                }
                JsonNode root = objectMapper.readTree(response.body().string());
                usage = UsageParser.parse(root.path("usage"), true);
                JsonNode data = root.path("data");
                if (!data.isArray() || data.isEmpty()) {
                    throw new IOException("embedding 响应无 data 数组: " + root.toString());
                }
                JsonNode arr = data.get(0).path("embedding");
                if (!arr.isArray() || arr.isEmpty()) throw new IOException("embedding 响应缺少向量");
                float[] vec = new float[arr.size()];
                for (int i = 0; i < arr.size(); i++) {
                    vec[i] = (float) arr.get(i).asDouble();
                }
                succeeded = true;
                if (cacheKey != null) {
                    queryCache.put(cacheKey, new CachedVector(vec.clone(), System.currentTimeMillis() + QUERY_CACHE_TTL_MS));
                }
                return Optional.of(vec);
            }
        } catch (IOException e) {
            throw new IllegalStateException("embedding 调用失败: " + e.getMessage(), e);
        } finally {
            if (attempted) {
                if (usage == null) usage = TokenUsageService.Usage.estimated(
                        succeeded ? TokenUsageService.estimateTokens(text) : 0, 0);
                tokenUsage.record(source, target, succeeded ? usage : usage.partial(), succeeded ? "success" : "failed");
            }
        }
    }

    private Response executeFast(Request request, long timeoutMs) throws IOException {
        OkHttpClient bounded = client.newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
        return bounded.newCall(request).execute();
    }

    /** 仅对瞬时 429/502/503/504 与连接异常做指数退避 + 抖动重试，遵循 Retry-After */
    private Response executeWithRetry(Request request) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                Response response = client.newCall(request).execute();
                int code = response.code();
                if (attempt < MAX_RETRIES && (code == 429 || code == 502 || code == 503 || code == 504)) {
                    long delay = retryDelayMs(response.header("Retry-After"), attempt);
                    response.close();
                    sleepQuietly(delay);
                    continue;
                }
                return response;
            } catch (IOException e) {
                last = e;
                if (attempt < MAX_RETRIES) {
                    sleepQuietly(retryDelayMs(null, attempt));
                }
            }
        }
        throw last != null ? last : new IOException("embedding 请求失败");
    }

    private static long retryDelayMs(String retryAfter, int attempt) {
        if (retryAfter != null && !retryAfter.isBlank()) {
            try {
                long sec = Long.parseLong(retryAfter.strip());
                if (sec > 0) return Math.min(10_000L, sec * 1000L);
            } catch (NumberFormatException ignored) {}
        }
        long base = 400L << attempt;
        long jitter = java.util.concurrent.ThreadLocalRandom.current().nextLong(base / 2 + 1);
        return Math.min(8_000L, base + jitter);
    }

    private static void sleepQuietly(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("embedding 重试被中断", e);
        }
    }

    private static String join(String base, String path) {
        return (base.endsWith("/") ? base : base + "/") + path;
    }
}
