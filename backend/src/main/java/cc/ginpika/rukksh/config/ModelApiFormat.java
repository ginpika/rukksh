package cc.ginpika.rukksh.config;

public enum ModelApiFormat {
    OPENAI_CHAT_COMPLETIONS("openai-chat-completions", "openai"),
    ANTHROPIC_MESSAGES("anthropic-messages", "anthropic"),
    GOOGLE_AI("google-ai", "google");

    private final String wireValue;
    private final String calibrationPrefix;

    ModelApiFormat(String wireValue, String calibrationPrefix) {
        this.wireValue = wireValue;
        this.calibrationPrefix = calibrationPrefix;
    }

    public String wireValue() {
        return wireValue;
    }

    public String calibrationPrefix() {
        return calibrationPrefix;
    }

    public static ModelApiFormat fromWireValue(String value) {
        if (value == null) {
            return OPENAI_CHAT_COMPLETIONS;
        }
        return switch (value.strip()) {
            case "openai-chat-completions" -> OPENAI_CHAT_COMPLETIONS;
            case "anthropic-messages" -> ANTHROPIC_MESSAGES;
            case "google-ai" -> GOOGLE_AI;
            default -> throw new IllegalArgumentException(
                    "API 格式须为 openai-chat-completions、anthropic-messages 或 google-ai");
        };
    }
}
