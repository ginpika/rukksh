package cc.ginpika.rukksh.ai.llm;

import cc.ginpika.rukksh.config.ModelApiFormat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 模型元信息客户端：尽力解析模型的上下文窗口。
 *
 * <ul>
 *   <li>OpenAI Chat Completions：GET {base}/models，尝试 context_window / context_length /
 *       max_context_length / max_model_len / top_provider.context_length；</li>
 *   <li>Google AI API：GET {root}/models/{model}（回退 GET {root}/models），读取 inputTokenLimit。</li>
 * </ul>
 * 取不到返回 null，由调用方兜底默认值。
 */
@Component
public class ModelMetaClient {

    private static final Logger log = LoggerFactory.getLogger(ModelMetaClient.class);

    /** 上下文窗口候选字段（按优先级） */
    private static final List<String> CONTEXT_FIELDS =
            List.of("context_window", "context_length", "max_context_length", "max_model_len");

    private final ObjectMapper objectMapper;
    private final OkHttpClient client;
    private final OkHttpClient noRedirectClient;

    public ModelMetaClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.client = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();
        this.noRedirectClient = this.client.newBuilder().followRedirects(false).build();
    }

    /** 尽力获取模型的上下文窗口（OpenAI 兼容接口）；接口不返回或调用失败时返回 null */
    public Integer fetchContextWindow(String baseUrl, String apiKey, String model) {
        return fetchContextWindow(baseUrl, apiKey, model, ModelApiFormat.OPENAI_CHAT_COMPLETIONS);
    }

    /** 按协议尽力获取模型的上下文窗口（token 数）；接口不返回或调用失败时返回 null */
    public Integer fetchContextWindow(String baseUrl, String apiKey, String model, ModelApiFormat apiFormat) {
        if (isBlank(baseUrl) || isBlank(apiKey) || isBlank(model)) {
            return null;
        }
        ModelApiFormat format = apiFormat == null ? ModelApiFormat.OPENAI_CHAT_COMPLETIONS : apiFormat;
        return switch (format) {
            case OPENAI_CHAT_COMPLETIONS -> fetchOpenAiContextWindow(baseUrl, apiKey, model);
            case GOOGLE_AI -> fetchGoogleContextWindow(baseUrl, apiKey, model);
            case ANTHROPIC_MESSAGES -> null;
        };
    }

    private Integer fetchOpenAiContextWindow(String baseUrl, String apiKey, String model) {
        try {
            Request request = new Request.Builder()
                    .url(join(baseUrl, "models"))
                    .header("Authorization", "Bearer " + apiKey)
                    .get()
                    .build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    log.debug("模型元信息获取失败 HTTP {}: {}", response.code(), model);
                    return null;
                }
                JsonNode root = objectMapper.readTree(response.body().string());
                return extract(root.path("data"), model);
            }
        } catch (IOException | IllegalArgumentException e) {
            log.debug("模型元信息获取失败 {}: {}", model, e.getMessage());
            return null;
        }
    }

    private Integer fetchGoogleContextWindow(String baseUrl, String apiKey, String model) {
        try {
            String normalized = GoogleGenerateContentRequest.normalizeModelId(model);
            Integer direct = queryGoogleModelLimit(
                    GoogleGenerateContentRequest.modelInfoUrl(baseUrl, normalized), apiKey, normalized, false);
            if (direct != null) {
                return direct;
            }
            return queryGoogleModelLimit(
                    GoogleGenerateContentRequest.modelsListUrl(baseUrl), apiKey, normalized, true);
        } catch (IllegalArgumentException e) {
            log.debug("Google AI 模型元信息地址无效 {}: {}", model, e.getMessage());
            return null;
        }
    }

    private Integer queryGoogleModelLimit(HttpUrl url, String apiKey, String normalizedModel, boolean listEndpoint) {
        Request request = new Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey.strip())
                .get()
                .build();
        try (Response response = noRedirectClient.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                log.debug("Google AI 模型元信息获取失败 HTTP {}: {}", response.code(), normalizedModel);
                return null;
            }
            JsonNode root = objectMapper.readTree(response.body().string());
            if (!listEndpoint) {
                return readGoogleInputLimit(root);
            }
            JsonNode models = root.path("models");
            if (!models.isArray()) {
                return null;
            }
            String fullName = "models/" + normalizedModel;
            for (JsonNode item : models) {
                String name = item.path("name").asText("");
                String baseId = item.path("baseModelId").asText("");
                if (fullName.equalsIgnoreCase(name)
                        || normalizedModel.equalsIgnoreCase(name)
                        || normalizedModel.equalsIgnoreCase(baseId)) {
                    return readGoogleInputLimit(item);
                }
            }
            return null;
        } catch (IOException e) {
            log.debug("Google AI 模型元信息获取失败 {}: {}", normalizedModel, e.getMessage());
            return null;
        }
    }

    private static Integer readGoogleInputLimit(JsonNode node) {
        int limit = node.path("inputTokenLimit").asInt(0);
        return limit > 0 ? limit : null;
    }

    /** 在 data[] 中定位 model 条目并取上下文窗口；无匹配且仅一条时用该条 */
    private static Integer extract(JsonNode data, String model) {
        if (!data.isArray() || data.isEmpty()) {
            return null;
        }
        JsonNode hit = null;
        for (JsonNode node : data) {
            if (model.equalsIgnoreCase(node.path("id").asText(""))) {
                hit = node;
                break;
            }
        }
        if (hit == null && data.size() == 1) {
            hit = data.get(0);
        }
        return hit == null ? null : readContext(hit);
    }

    /** 按候选字段读取正整数；额外兼容 OpenRouter 的 top_provider.context_length */
    private static Integer readContext(JsonNode node) {
        for (String field : CONTEXT_FIELDS) {
            int v = node.path(field).asInt(0);
            if (v > 0) {
                return v;
            }
        }
        int nested = node.path("top_provider").path("context_length").asInt(0);
        return nested > 0 ? nested : null;
    }

    private static String join(String base, String path) {
        return (base.endsWith("/") ? base : base + "/") + path;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
