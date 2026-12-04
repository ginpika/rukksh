package cc.ginpika.rukksh.ai.runtime;

import cc.ginpika.rukksh.ai.core.AgentScope;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.UserScope;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 跨场景共享的工具批并行执行器（单聊 / 群聊 / 子代理 / 心跳 / Coding 共用）。
 *
 * <p>整批全部声明可并行时，按 {@link #MAX_PARALLEL} 分批用虚拟线程并发执行，并自动透传
 * {@link UserScope} / {@link MemoryScopeCtx} / {@link AgentScope}；混入任意非并行工具则退回严格串行。
 *
 * <p>取消异常（{@link CancellationException}）绝不被吞成工具文本，保证停止与超时即时解栈；
 * 普通业务异常则隔离为单条可读错误，不拖垮同批其余工具。
 */
public final class ToolBatchExecutor {

    public static final int MAX_PARALLEL = 4;

    private static final Logger log = LoggerFactory.getLogger(ToolBatchExecutor.class);
    private static final ExecutorService POOL = Executors.newVirtualThreadPerTaskExecutor();

    private ToolBatchExecutor() {
    }

    public static List<String> run(List<JsonNode> calls, Predicate<String> parallelizable,
                                   Function<JsonNode, String> one) {
        return run(calls, parallelizable, one, true);
    }

    /**
     * @param isolateNonCancelErrors {@code true} 时非取消 RuntimeException 兜底为可读文本；
     *                               {@code false} 时直接向上抛出（供调用方自行处理，如 Coding）。
     */
    public static List<String> run(List<JsonNode> calls, Predicate<String> parallelizable,
                                   Function<JsonNode, String> one, boolean isolateNonCancelErrors) {
        List<String> results = new ArrayList<>(calls.size());
        boolean parallel = calls.size() > 1
                && calls.stream().allMatch(call -> parallelizable.test(nameOf(call)));
        if (!parallel) {
            for (JsonNode call : calls) {
                results.add(execOne(one, call, isolateNonCancelErrors));
            }
            return results;
        }
        for (int from = 0; from < calls.size(); from += MAX_PARALLEL) {
            int to = Math.min(from + MAX_PARALLEL, calls.size());
            List<CompletableFuture<String>> futures = new ArrayList<>(to - from);
            MemoryExec scope = MemoryScopeCtx.get();
            String agent = AgentScope.get();
            String user = UserScope.get();
            for (JsonNode call : calls.subList(from, to)) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try (var ignored = UserScope.bind(user)) {
                        return MemoryScopeCtx.run(scope,
                                () -> AgentScope.run(agent, () -> execOne(one, call, isolateNonCancelErrors)));
                    }
                }, POOL));
            }
            for (CompletableFuture<String> future : futures) {
                try {
                    results.add(future.join());
                } catch (CompletionException ce) {
                    if (ce.getCause() instanceof RuntimeException cause) {
                        throw cause;
                    }
                    throw ce;
                }
            }
        }
        return results;
    }

    private static String execOne(Function<JsonNode, String> one, JsonNode call, boolean isolateErrors) {
        try {
            return one.apply(call);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException e) {
            if (!isolateErrors || "ChatCancelledException".equals(e.getClass().getSimpleName())) {
                throw e;
            }
            log.warn("工具调用失败：{} {}", nameOf(call), e.getMessage());
            return "工具执行失败：" + e.getMessage();
        }
    }

    private static String nameOf(JsonNode call) {
        return call.path("function").path("name").asText("");
    }
}
