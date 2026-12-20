package cc.ginpika.rukksh.ai.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.context.MemoryProvider;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.knowledge.recall.RagRecallRecorder;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * R4 · 读取现行版本：轮内刷新使用通过校验的**当前记录正文**，同 ID 原位编辑后不再渲染旧快照；
 * 项目摘录按当前来源重新读取，而不是验证 ID 存在后继续渲染旧值。
 */
class MemoryLiveContextRefreshTest {

    private final MemoryItemStore items = mock(MemoryItemStore.class);
    private final MemoryWorkStore work = mock(MemoryWorkStore.class);
    private final ProjectProgressStore progress = mock(ProjectProgressStore.class);
    private final MemoryLiveContext context = new MemoryLiveContext(items, work);
    private final ObjectMapper om = new ObjectMapper();

    @Test
    void refreshRendersCurrentBodyAfterInPlaceEditAndDropsRevokedItems() {
        context.setProgress(progress);
        MemoryExec exec = MemoryExec.chat("builtin", null, "chat", null, "turn-1", cc.ginpika.rukksh.ai.core.MemoryIdentity.REAL);
        when(items.protectedVisible(any())).thenReturn(List.of());
        when(progress.allowed(any(), any())).thenReturn(false);

        // 旧快照：同一 ID 的旧正文；另一条已在刷新前退出可见
        when(items.visibleById(eq(exec), eq(1L))).thenReturn(Optional.of(item(1L, "当前纠正后的偏好：用列表")));
        when(items.visibleById(eq(exec), eq(2L))).thenReturn(Optional.empty());

        var messages = messagesWithMemoryTag(new MemorySnapshot("turn-1", exec, 7L,
                List.of(item(1L, "旧正文：用表格"), item(2L, "已撤回条目")), List.of(), 1L, 0L));
        MemoryLiveContext.begin(messages);
        MemoryScopeCtx.runVoid(exec, () -> context.refresh(messages));

        String rendered = messages.get(0).path("content").asText();
        assertTrue(rendered.contains("当前纠正后的偏好：用列表"));
        assertFalse(rendered.contains("旧正文：用表格"));
        assertFalse(rendered.contains("已撤回条目"));
    }

    @Test
    void temporaryBudgetPressureDoesNotPermanentlyRemoveAnAuthorizedMemory() {
        var props = new MemoryProps();
        context.setProps(props);
        var exec = MemoryExec.chat("builtin", null, "chat", "turn", false);
        var selected = item(1L, "仍获授权的偏好");
        when(items.visibleById(exec, 1L)).thenReturn(Optional.of(selected));
        var messages = messagesWithMemoryTag(new MemorySnapshot("turn", exec, 1, List.of(selected), List.of(), 1, 0));
        var previous = MemoryLiveContext.begin(messages);
        try {
            props.getBudget().setTotal(0);
            MemoryScopeCtx.runVoid(exec, () -> context.refresh(messages));
            assertFalse(messages.toString().contains("仍获授权的偏好"));
            props.getBudget().setTotal(1600);
            MemoryScopeCtx.runVoid(exec, () -> context.refresh(messages));
            assertTrue(messages.toString().contains("仍获授权的偏好"));
        } finally {
            MemoryLiveContext.restore(previous);
        }
    }

    @Test
    void refreshReloadsProjectProgressInsteadOfRenderingTheSnapshotCopy() {
        context.setProgress(progress);
        MemoryExec exec = MemoryExec.chat("builtin", null, "chat", null, "turn-2", cc.ginpika.rukksh.ai.core.MemoryIdentity.REAL);
        when(items.protectedVisible(any())).thenReturn(List.of());
        when(items.visibleById(any(MemoryExec.class), anyLong())).thenReturn(Optional.empty());
        when(progress.allowed(any(), any())).thenReturn(true);
        when(progress.read(exec,"source-session")).thenReturn(new ProjectProgressStore.Progress(
                "source-session", "来源会话", null, "builtin", List.of(9L), "最新进度正文", 2L));

        var messages = messagesWithMemoryTag(new MemorySnapshot("turn-2", exec, 7L, List.of(), List.of(), 1L, 0L,
                List.of(new ProjectProgressStore.Progress("source-session", "来源会话", null, "builtin",
                        List.of(9L), "旧进度正文", 1L))));
        MemoryLiveContext.begin(messages);
        MemoryScopeCtx.runVoid(exec, () -> context.refresh(messages));

        String rendered = messages.get(0).path("content").asText();
        assertTrue(rendered.contains("最新进度正文"));
        assertFalse(rendered.contains("旧进度正文"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"directive", "preference"})
    void modelRetriesReplaceThenRemoveTheOnlyMemorySlot(String scope) {
        var memoryProps = new MemoryProps();
        var contextProps = new ContextProps();
        var exec = MemoryExec.chat("builtin", null, "chat", null, "retry-turn", MemoryIdentity.REAL);
        var old = item(1L, scope, "旧排版约定");
        var revised = item(1L, scope, "新排版约定");
        var selected = new AtomicReference<>(Optional.of(old));
        when(items.visibleById(exec, 1L)).thenAnswer(call -> selected.get());
        var builder = mock(MemorySnapshotBuilder.class);
        when(builder.build(exec, "校对格式", "retry-turn")).thenReturn(
                new MemorySnapshot("retry-turn", exec, 1L, List.of(old), List.of(), 1L, 0L));
        var provider = new MemoryProvider(builder, contextProps, memoryProps, mock(RagRecallRecorder.class));
        var request = new ContextRequest("m", "稳定系统提示", "chat", "builtin", null, null, false, "校对格式",
                8192, null, ContextRequest.Surface.CHAT, MemoryIdentity.REAL, false, false);
        var plan = MemoryScopeCtx.run(exec, () -> new ContextBuilder(om, List.of(provider))
                .plan(request, 8192, 512, 0L, Set.of()));
        ((ArrayNode) plan.body().get("messages")).addObject().put("role", "user").put("content", "校对格式");

        var submissions = new ArrayList<String>();
        var client = mock(OpenAiChatClient.class);
        when(client.chatRaw(any(), any(), any(), any())).thenAnswer(call -> {
            ObjectNode outbound = call.getArgument(1);
            submissions.add(outbound.toString());
            if (submissions.size() == 1) {
                selected.set(Optional.of(revised));
                throw new OpenAiChatClient.ChatFailure(503, "retry fixture", null, 0L);
            }
            if (submissions.size() == 2) {
                selected.set(Optional.empty());
                throw new OpenAiChatClient.ChatFailure(503, "retry fixture", null, 0L);
            }
            return new OpenAiChatClient.RawResult(om.createObjectNode().put("content", "完成"), "{}", "stop");
        });
        var runtime = new AgentRuntime(client);
        runtime.setLiveMemory(context);
        var spec = new AgentRuntime.Spec(new ModelTarget("http://fixture", "test", "m"), "chat", plan.body(),
                call -> "unused", null, new AgentRuntime.RunState(), null,
                (round, body) -> new ModelLoop.PreparedRequest(plan.fit(body).body(), null));
        assertEquals("完成", MemoryScopeCtx.run(exec, () -> runtime.run(spec)).content());
        assertEquals(3, submissions.size());
        assertTrue(submissions.get(0).contains("旧排版约定"));
        assertFalse(submissions.get(1).contains("旧排版约定"));
        assertTrue(submissions.get(1).contains("新排版约定"));
        assertFalse(submissions.get(2).contains("新排版约定"));
        assertFalse(submissions.get(2).contains("旧排版约定"));
        for (String sent : submissions) {
            assertFalse(sent.contains("_rukksh_memory"));
            assertTrue(sent.contains("稳定系统提示"));
            assertTrue(sent.contains("校对格式"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ContextRequest.Surface.class, names = {"SUBAGENT", "HEARTBEAT"})
    void backgroundAttemptsRefreshAuthorizedSuccessors(ContextRequest.Surface surface) {
        var ds = cc.ginpika.rukksh.TestSqliteDb.dataSource();
        try {
            var store = new MemoryItemStore(new org.springframework.jdbc.core.JdbcTemplate(ds));
            var exec = MemoryExec.background(MemorySurface.valueOf(surface.name()), "worker", "project",
                    surface == ContextRequest.Surface.HEARTBEAT ? null : "chat", null, "task:1", MemoryIdentity.REAL);
            var own = new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2",
                    "project", null, null, "worker");
            var governance = new MemoryItemStore.Governance("worker", "inferred", "inferred", "normal", MemoryIdentity.REAL);
            long initial = store.insert(own, governance, "method", "方案", "旧方法", 0.9, "auto", null, null);
            long successor = store.insert(own, governance, "method", "方案", "新方法", 0.9, "auto", null, null);
            var otherOwner = new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2",
                    "private", null, null, "worker");
            long hidden = store.insert(otherOwner, governance, "method", "方案", "其他项目方法", 0.9, "auto", null, null);
            var builder = mock(MemorySnapshotBuilder.class);
            when(builder.build(exec, "做任务", "task:1")).thenReturn(new MemorySnapshot(
                    "task:1", exec, 0, List.of(store.findById(initial).orElseThrow()), List.of(), 1L, 0L));
            var provider = new MemoryProvider(builder, new ContextProps(), new MemoryProps(), mock(RagRecallRecorder.class));
            var request = new ContextRequest("m", "稳定提示", exec.sessionId(), "worker", "project", null,
                    false, "做任务", 8192, null, surface, MemoryIdentity.REAL, false, false);
            var body = MemoryScopeCtx.run(exec, () -> new ContextBuilder(om, List.of(provider)).build(request));
            ((ArrayNode) body.get("messages")).addObject().put("role", "user").put("content", "做任务");

            var seen = new ArrayList<String>();
            var client = mock(OpenAiChatClient.class);
            when(client.chatRaw(any(), any(), any(), any())).thenAnswer(call -> {
                ObjectNode sent = call.getArgument(1);
                seen.add(sent.toString());
                if (seen.size() == 1) { store.supersede(initial, successor); }
                if (seen.size() == 2) { store.supersede(successor, hidden); }
                if (seen.size() < 3) { throw new OpenAiChatClient.ChatFailure(503, "fixture", null, 0L); }
                return new OpenAiChatClient.RawResult(om.createObjectNode().put("content", "完成"), "{}", "stop");
            });
            var runtime = new AgentRuntime(client);
            runtime.setLiveMemory(new MemoryLiveContext(store, mock(MemoryWorkStore.class)));
            var spec = new AgentRuntime.Spec(new ModelTarget("http://fixture", "test", "m"), "background", body,
                    call -> "unused", null, new AgentRuntime.RunState());
            assertEquals("完成", MemoryScopeCtx.run(exec, () -> runtime.run(spec)).content());
            assertTrue(seen.get(0).contains("旧方法"));
            assertTrue(seen.get(1).contains("新方法"));
            assertFalse(seen.get(1).contains("旧方法"));
            assertFalse(seen.get(2).contains("新方法"));
            assertFalse(seen.get(2).contains("其他项目方法"));
        } finally {
            ds.destroy();
        }
    }

    private ArrayNode messagesWithMemoryTag(MemorySnapshot snapshot) {
        ArrayNode messages = om.createArrayNode();
        ObjectNode system = messages.addObject().put("role", "system")
                .put("content", "rules\n" + MemoryLiveContext.START + "\n旧快照\n" + MemoryLiveContext.END);
        system.set("_rukksh_memory", om.valueToTree(snapshot));
        return messages;
    }

    private static MemoryItemStore.ItemRow item(long id, String body) {
        return item(id, "profile", body);
    }

    private static MemoryItemStore.ItemRow item(long id, String scope, String body) {
        if (MemoryVocabulary.SCOPE_DIRECTIVE.equals(scope)) {
            return new MemoryItemStore.ItemRow(id, null, scope, "规则", body, 0.9, "manual",
                    false, 1L, null, null, null, 1L, 1L,
                    null, "USER", "USER_PROFILE", "L1", null, null, null, null, "real", "explicit",
                    "active", "long", 1L, null, null, null, null, null, "REAL", null, null);
        }
        return new MemoryItemStore.ItemRow(id, "builtin", scope, "偏好", body, 0.9, "explicit",
                false, 1L, null, null, null, 1L, 1L);
    }
}
