package cc.ginpika.rukksh.ai.runtime;

import cc.ginpika.rukksh.ai.core.tool.ToolOutput;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Context Engine v3 在线校准 Token 估算器：
 * <ul>
 *   <li>底层复用支持多模态（跳过 Base64 图片载荷）的启发式估算；</li>
 *   <li>根据每个 {@code (provider, model)} 真实返回的 {@code prompt_tokens} 以 EWMA 持续校准比例因子（[0.65, 1.80]），
 *       解决静态 5 行字符估算在代码/JSON/中日韩混合文本下长期偏高或偏低的盲飞问题。</li>
 * </ul>
 */
public final class CalibratedTokenEstimator {

    private static final double ALPHA = 0.25d;
    private static final double MIN_RATIO = 0.65d;
    private static final double MAX_RATIO = 1.80d;
    private static final int MAX_MODELS = 128;

    private static final ConcurrentHashMap<String, Double> RATIOS = new ConcurrentHashMap<>();

    private CalibratedTokenEstimator() {
    }

    /** 记录一次真实调用的估算与实测输入 token，平滑更新该模型校准因子。 */
    public static void observe(String provider, String model, long rawEstimated, long actualPromptTokens) {
        observe(provider, model, "", rawEstimated, actualPromptTokens);
    }

    /** 按 (provider, model, bucket) 隔离校准因子，避免无工具摘要/视觉请求污染常规工具对话估算。 */
    public static void observe(String provider, String model, String bucket,
                               long rawEstimated, long actualPromptTokens) {
        if (model == null || model.isBlank() || rawEstimated < 64 || actualPromptTokens < 64) {
            return;
        }
        double sample = Math.max(MIN_RATIO, Math.min(MAX_RATIO, (double) actualPromptTokens / (double) rawEstimated));
        updateRatio(keyOf(provider, model, bucket), sample);
        if (bucket != null && !bucket.isBlank()) {
            updateRatio(keyOf(provider, model, ""), sample);
        }
    }

    private static void updateRatio(String key, double sample) {
        if (RATIOS.size() >= MAX_MODELS && !RATIOS.containsKey(key)) {
            RATIOS.clear();
        }
        RATIOS.compute(key, (k, prev) -> prev == null ? sample : (prev * (1.0d - ALPHA) + sample * ALPHA));
    }

    /** 当前模型校准系数（无样本时返回 1.0）。 */
    public static double ratio(String provider, String model) {
        return ratio(provider, model, "");
    }

    /** 优先取分桶校准系数；该桶尚无样本时回退至模型默认校准系数。 */
    public static double ratio(String provider, String model, String bucket) {
        if (model == null || model.isBlank()) {
            return 1.0d;
        }
        if (bucket != null && !bucket.isBlank()) {
            Double scoped = RATIOS.get(keyOf(provider, model, bucket));
            if (scoped != null) {
                return scoped;
            }
        }
        return RATIOS.getOrDefault(keyOf(provider, model, ""), 1.0d);
    }

    /** 是否包含图片块（OpenAI image_url 或 Anthropic image）：含图请求跳过文本 EWMA 校准避免拉低文本系数。 */
    public static boolean containsImage(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }
        if (ToolOutput.isImageBlock(node)) {
            return true;
        }
        if (node.isContainerNode()) {
            for (JsonNode child : node) {
                if (containsImage(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 多模态安全的原始请求估算（跳过 Base64 图片载荷及内部元数据/历史签名字段）。 */
    public static long estimateRaw(JsonNode body) {
        return estimateClean(body);
    }

    private static long estimateClean(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return 0L;
        }
        if (ToolOutput.isImageBlock(node)) {
            return ToolOutput.estimateTokens(node);
        }
        if (node.isTextual()) {
            return cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(node.asText());
        }
        if (node.isObject()) {
            long total = 0L;
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String name = field.getKey();
                // 跳过仅供内部状态或签名透传的字段，避免历史 _anthropic_content / _google_content 与签名导致 2-3x 虚高估算
                if ("_anthropic_content".equals(name) || "_google_content".equals(name)
                        || "signature".equals(name) || "thoughtSignature".equals(name)
                        || "thought_signature".equals(name) || name.startsWith("_rukksh_")) {
                    continue;
                }
                total += estimateClean(field.getValue());
            }
            return total;
        }
        if (node.isArray()) {
            long total = 0L;
            for (JsonNode child : node) {
                total += estimateClean(child);
            }
            return total;
        }
        return 0L;
    }

    /** 按实测比例校准后的请求输入 token 估算。 */
    public static long estimateRequest(String provider, String model, JsonNode body) {
        long raw = estimateRaw(body);
        double r = ratio(provider, model);
        return Math.max(0L, Math.round(raw * r));
    }

    /** 按实测分桶比例校准后的请求输入 token 估算。 */
    public static long estimateRequest(String provider, String model, String bucket, JsonNode body) {
        long raw = estimateRaw(body);
        double r = ratio(provider, model, bucket);
        return Math.max(0L, Math.round(raw * r));
    }

    /** 改进版文本 token 估算：覆盖 CJK 汉字 + 全角标点 + 假名/谚文，避免 JSON/中文标点严重低估。 */
    public static long estimateText(String text) {
        if (text == null || text.isEmpty()) {
            return 0L;
        }
        int wide = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x3000 && c <= 0x9FFF) || (c >= 0xAC00 && c <= 0xD7AF)
                    || (c >= 0xF900 && c <= 0xFAFF) || (c >= 0xFF00 && c <= 0xFFEF)) {
                wide++;
            }
        }
        return wide + (long) Math.ceil((text.length() - wide) / 3.8d);
    }

    public static void resetForTest() {
        RATIOS.clear();
    }

    private static String keyOf(String provider, String model, String bucket) {
        String base = (provider == null ? "" : provider.strip()) + "|" + model.strip();
        return bucket == null || bucket.isBlank() ? base : base + "|" + bucket.strip();
    }
}
