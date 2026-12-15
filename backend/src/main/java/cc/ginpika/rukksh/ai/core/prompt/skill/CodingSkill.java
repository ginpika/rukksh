package cc.ginpika.rukksh.ai.core.prompt.skill;

import cc.ginpika.rukksh.ai.core.prompt.PromptBlock;
import cc.ginpika.rukksh.ai.core.prompt.PromptLibrary;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Stateful instructions, composed only by the coding runtime, never by chat intent. */
@Component
public class CodingSkill implements PromptBlock {
    public static final String KEY = "coding_skill";
    public static final String DEFAULT = load();
    @Override public String key() { return KEY; }
    @Override public String name() { return "编程 Skill"; }
    @Override public String description() { return "在编程任务中启用，指导调查、实施、验证与交付。成员未配置时沿用全局版本。"; }
    @Override public Set<String> contexts() { return Set.of(PromptLibrary.CTX_IDE); }
    @Override public String builtin() { return DEFAULT; }
    @Override public String tag() { return "coding_skill"; }
    // The v6 importer prefixed saved versions with a fixed default-agent identity.
    // Adapt only that header when composing a new task. Never edit saved versions or checkpoints.
    private static final String LEGACY_HEADER = "原编程状态的配置（仅作为 IDE 工作规程保留，身份与模型以默认 Agent 为准）：\n";
    public static String forTask(String text) {
        return text != null && text.startsWith(LEGACY_HEADER)
                ? "历史编程规程，仅供当前成员参考，保留本次任务的身份、模型和权限。\n" + text.substring(LEGACY_HEADER.length())
                : text;
    }
    private static String load() {
        try { return new ClassPathResource("ai/skills/coding.md").getContentAsString(StandardCharsets.UTF_8).strip(); }
        catch (IOException error) { throw new UncheckedIOException("编程 Skill 不可读", error); }
    }
}
