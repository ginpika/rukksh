package cc.ginpika.rukksh.agent.runtime;

import cc.ginpika.rukksh.ai.runtime.ToolBatchExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 一批工具调用的执行门面：委托给跨场景共享的 {@link ToolBatchExecutor}。
 *
 * <p>模型在一条消息里一次要求调多个工具时，若全部声明可并行，按 {@link #MAX_PARALLEL} 分批虚拟线程并发执行，
 * 自动透传用户/记忆/Agent 作用域；混入任意非并行工具则退回严格串行。结果按原顺序返回，单条普通异常隔离，
 * 取消信号即时穿透。
 */
public final class ToolBatch {

    /** 一批里同时跑几条的上限：再多就排队，别把上游 API 打爆 */
    public static final int MAX_PARALLEL = ToolBatchExecutor.MAX_PARALLEL;

    private ToolBatch() {
    }

    /**
     * 执行一批调用，按原顺序返回每条的结果文本。
     *
     * @param parallelizable 该工具名是否可并行
     * @param one            落地一条调用并返回要回给模型的文本（副作用如写库留痕在它内部完成）
     */
    public static List<String> run(List<JsonNode> calls, Predicate<String> parallelizable,
                                   Function<JsonNode, String> one) {
        return ToolBatchExecutor.run(calls, parallelizable, one, true);
    }
}
