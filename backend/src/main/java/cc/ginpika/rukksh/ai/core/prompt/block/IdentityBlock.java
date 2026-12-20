package cc.ginpika.rukksh.ai.core.prompt.block;

import cc.ginpika.rukksh.ai.core.prompt.PromptBlock;
import cc.ginpika.rukksh.ai.core.prompt.PromptLibrary;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 主控体的默认身份来自 LLM_SYSTEM_PROMPT。普通成员的默认身份只取其展示名。
 */
@Component
public class IdentityBlock implements PromptBlock {

    public static final String KEY = "identity";

    public static String memberDefault(String name) {
        String displayName = name.replaceAll("\\p{Cntrl}", " ")
                .replace('<', '＜').replace('>', '＞').replace('「', '『').replace('」', '』');
        return "你是智能体「" + displayName + "」。";
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String name() {
        return "对话身份";
    }

    @Override
    public String description() {
        return "对话者是谁——你与用户的关系、语气与偏好。内置来自 .env 的 LLM_SYSTEM_PROMPT；"
                + "每个会话还可在首页「…」菜单单独切换。";
    }

    @Override
    public Set<String> contexts() {
        return Set.of(PromptLibrary.CTX_CHAT);
    }

    @Override
    public String tag() {
        return "persona";
    }

    @Override
    public String builtin() {
        return null;
    }
}
