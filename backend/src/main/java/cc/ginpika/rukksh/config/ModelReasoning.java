package cc.ginpika.rukksh.config;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Confirmed effort values for this application's OpenAI Chat Completions and Google AI API protocols.
 * Unknown models stay unconfigured rather than receiving an unsupported request field.
 * GPT-6 and Codex/Pro variants require a separate Responses integration for tool use.
 */
public final class ModelReasoning {
    private static final List<String> STANDARD = List.of("low", "medium", "high");
    private static final List<String> EXTENDED = List.of("low", "medium", "high", "xhigh");
    private static final List<String> DEEPSEEK = List.of("low", "high", "max");
    private static final Set<String> STANDARD_MODELS = Set.of(
            "o1", "o3", "o3-mini", "o4-mini", "gpt-5", "gpt-5-mini", "gpt-5-nano", "gpt-5.1");
    private static final Set<String> EXTENDED_MODELS = Set.of("gpt-5.2", "gpt-5.4", "gpt-5.5");
    private static final Set<String> DEEPSEEK_MODELS = Set.of(
            "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-pro");
    private static final Set<String> GOOGLE_EXTENDED_MODELS = Set.of(
            "gemini-4-neon", "gemini-4-neon-preview", "gemini-4-neon-cyber-permissive",
            "gemini-4-hydrogen", "gemini-4-hydrogen-preview");
    private static final Set<String> GOOGLE_STANDARD_MODELS = Set.of(
            "gemini-4-argon", "gemini-4-argon-preview",
            "gemini-4-carbon", "gemini-4-carbon-preview",
            "gemini-3.8-flash", "gemini-3.8-flash-preview",
            "gemini-3.6-flash", "gemini-3.6-flash-preview",
            "gemini-3.5-flash-lite", "gemini-3.5-flash-lite-preview",
            "gemini-3.1-pro", "gemini-3.1-pro-preview",
            "gemini-3.1-flash-lite", "gemini-3.1-flash-lite-preview",
            "gemini-3-pro", "gemini-3-pro-preview",
            "gemini-3-flash", "gemini-3-flash-preview");

    public static List<String> efforts(String model, ModelApiFormat apiFormat) {
        if (apiFormat == ModelApiFormat.OPENAI_CHAT_COMPLETIONS) {
            return efforts(model);
        }
        if (apiFormat == ModelApiFormat.GOOGLE_AI) {
            return googleEfforts(model);
        }
        return List.of();
    }

    public static List<String> efforts(String model) {
        if (model == null) return List.of();
        String name = model.strip().toLowerCase(Locale.ROOT);
        // Dated OpenAI snapshots inherit the exact parent model's supported subset.
        String parent = name.replaceFirst("-\\d{4}-\\d{2}-\\d{2}$", "");
        if (STANDARD_MODELS.contains(parent)) return STANDARD;
        if (EXTENDED_MODELS.contains(parent)) return EXTENDED;
        if (DEEPSEEK_MODELS.contains(name)) return DEEPSEEK;
        return List.of();
    }

    /** Google AI API thinkingLevel support for Gemini 3 / Gemini 4 models. */
    public static List<String> googleEfforts(String model) {
        String parent = normalizeGoogleModel(model);
        if (parent.isEmpty()) return List.of();
        if (GOOGLE_EXTENDED_MODELS.contains(parent)) return EXTENDED;
        if (GOOGLE_STANDARD_MODELS.contains(parent)) return STANDARD;
        return List.of();
    }

    /** Whether a Gemini model supports thinkingConfig.includeThoughts on the Google AI API. */
    public static boolean supportsGoogleThoughts(String model) {
        String parent = normalizeGoogleModel(model);
        if (parent.isEmpty()) return false;
        if (parent.contains("image") || parent.contains("tts") || parent.contains("audio")
                || parent.contains("embedding") || parent.contains("robotics")) {
            return false;
        }
        return !googleEfforts(parent).isEmpty()
                || parent.startsWith("gemini-4")
                || parent.startsWith("gemini-3")
                || parent.startsWith("gemini-2.5");
    }

    /** Gemini 3 / 4 models validate thoughtSignature on functionCall parts across turns. */
    public static boolean requiresGoogleThoughtSignature(String model) {
        String parent = normalizeGoogleModel(model);
        return parent.startsWith("gemini-4") || parent.startsWith("gemini-3");
    }

    private static String normalizeGoogleModel(String model) {
        if (model == null) return "";
        String name = model.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("models/")) {
            name = name.substring("models/".length());
        }
        return name.replaceFirst("-\\d{4}-\\d{2}-\\d{2}$", "");
    }

    private ModelReasoning() { }
}
