package cc.ginpika.rukksh.agent.group;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.agent.chat.ChatToolDispatcher;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.member.AgentStore.AgentRow;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.ai.computer.terminal.TerminalService;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemorySnapshotBuilder;
import cc.ginpika.rukksh.ai.memory.WorkingSetService;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import cc.ginpika.rukksh.ai.memory.store.MemorySnapshotStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 统一 Grok 风格多智能体群聊引擎集成测试（真实 SQLite Schema）：
 * 验证 @点名与接力、maxHops 防死循环、finish_turn 静默跳过、Prefix-Cache 只追加视角映射、
 * Epoch 上下文压缩、跨成员共享项目记忆以及人类即时打断。
 */
class GroupChatServiceTest {

    static class Fixture implements AutoCloseable {
        final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        final JdbcTemplate jdbc = new JdbcTemplate(ds);
        final ObjectMapper om = new ObjectMapper();
        final GroupSessionStore store = new GroupSessionStore(jdbc, om);
        final ProjectStore projects = new ProjectStore(jdbc);
        final AgentDirectory agents = mock(AgentDirectory.class);
        final AgentPromptService prompts = mock(AgentPromptService.class);
        final ToolRegistry tools = new ToolRegistry(List.of(new ClientEnvironmentTool(), new SpeakTool(), new ExpressTool()), om);
        final TerminalService terminal = mock(TerminalService.class);
        final ChatToolDispatcher dispatcher = mock(ChatToolDispatcher.class);
        final SettingsService settings = mock(SettingsService.class);
        final OpenAiChatClient llm = mock(OpenAiChatClient.class);
        final MemoryProps memoryProps = new MemoryProps();
        final ContextProps contextProps = new ContextProps();
        final MemoryRevisionStore revisions = new MemoryRevisionStore(jdbc);
        final MemoryItemStore items = new MemoryItemStore(jdbc, revisions);
        final MemorySnapshotStore snapshots = new MemorySnapshotStore(jdbc);
        final WorkingSetService working = mock(WorkingSetService.class);
        final MemoryItemRecall recall = mock(MemoryItemRecall.class);
        final MemorySnapshotBuilder snapshotBuilder = new MemorySnapshotBuilder(recall, snapshots, working, memoryProps);
        final ContextCompactor compactor = new ContextCompactor(null);
        final GroupFloorScheduler scheduler = new GroupFloorScheduler(om);
        final GroupContextAssembler assembler = new GroupContextAssembler(
                om, prompts, tools, projects, snapshotBuilder, compactor, contextProps, memoryProps);
        final AgentRuntime runtime = new AgentRuntime(llm);
        final MemoryIngest memoryIngest = mock(MemoryIngest.class);
        final GroupChatService service;

        final AgentRow architect = new AgentRow("arch", "架构师", false, null, null, 1, "系统架构与数据库", null, null, 0L, 0L, "架构", "#2563eb");
        final AgentRow qa = new AgentRow("qa", "测试工程师", false, null, null, 2, "质量验证与边界检查", null, null, 0L, 0L, "测试", "#16a34a");
        final AgentRow writer = new AgentRow("writer", "技术文档", false, null, null, 3, "沉淀文档", null, null, 0L, 0L, "文档", "#9333ea");

        final List<ObjectNode> capturedBodies = new ArrayList<>();

        Fixture() throws Exception {
            ScriptUtils.executeSqlScript(ds.getConnection(), new ClassPathResource("schema.sql"));
            when(agents.peers()).thenReturn(List.of(architect, qa, writer));
            when(agents.declaredTerminals(any())).thenReturn(List.of());
            when(prompts.system("arch")).thenReturn("你是系统架构师。");
            when(prompts.system("qa")).thenReturn("你是测试工程师。");
            when(prompts.system("writer")).thenReturn("你是技术文档专家。");
            when(working.open(any(), anyInt())).thenReturn(List.of());
            when(recall.recall(any(), anyString(), any(), anyInt())).thenAnswer(inv -> {
                MemoryExec exec = inv.getArgument(0);
                return items.visible(exec, null, 20).stream()
                        .map(row -> new MemoryItemRecall.Hit(row, 1.0))
                        .toList();
            });
            ModelTarget target = new ModelTarget("http://mock.local", "key", "mock-model");
            when(settings.resolveChat(any())).thenReturn(
                    new SettingsService.ResolvedModel("mock", target, 32_000, 4096));

            service = new GroupChatService(store, agents, scheduler, assembler, runtime,
                    dispatcher, tools, terminal, settings, llm, om, new cc.ginpika.rukksh.agent.runtime.TaskStore(jdbc));
            service.setMemoryIngest(memoryIngest);
        }

        OpenAiChatClient.RawResult control(String member, String text) {
            ObjectNode msg = om.createObjectNode().put("role", "assistant");
            var args = om.createObjectNode().put("action",member==null?"pass":"handoff");
            if (member!=null) args.put("member_id", member).put("message",text);
            msg.putArray("tool_calls").addObject().put("type","function").put("id","control")
                .putObject("function").put("name","finish_turn").put("arguments",args.toString());
            return new OpenAiChatClient.RawResult(msg, "{}");
        }

        OpenAiChatClient.RawResult textReply(String content) {
            ObjectNode msg = om.createObjectNode().put("role", "assistant").put("content", content);
            return new OpenAiChatClient.RawResult(msg, "{\"choices\":[]}");
        }

        @Override
        public void close() {
            ds.destroy();
        }
    }

    @Test
    void progressKeepsTheFloorAndRewindsWithTheTrigger() throws Exception {
        try (var f = new Fixture()) {
            f.contextProps.setDeferredTools(true);
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "进展", List.of("arch", "qa"), null, null, "auto", true));
            var events = new ArrayList<String>();
            var progress = f.om.createObjectNode().put("role", "assistant");
            progress.putArray("tool_calls").addObject().put("type", "function").put("id", "p")
                    .putObject("function").put("name", "speak").put("arguments", "{\"text\":\"已读日志，继续核对\",\"expression\":\"curious\"}");
            progress.withArray("tool_calls").addObject().put("type", "function").put("id", "face")
                    .putObject("function").put("name", "express").put("arguments", "{\"expression\":\"wary\"}");
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                assertTrue(ToolRegistry.exposed(inv.getArgument(1), "speak"));
                assertTrue(ToolRegistry.exposed(inv.getArgument(1), "express"));
                return new OpenAiChatClient.RawResult(progress, "{}", "tool_calls");
            }).thenAnswer(inv -> {
                assertEquals(List.of("arch:已读日志，继续核对", "arch:curious", "arch:wary"), events);
                assertEquals("progress", f.service.listMessages(group.id()).getLast().kind());
                return f.control("qa", "请核对配置");
            }).thenAnswer(inv -> {
                ObjectNode body = inv.getArgument(1);
                assertTrue(body.path("messages").toString().contains("【阶段进展】已读日志"));
                return f.textReply("已核对");
            });
            var result = f.service.sendMessage(group.id(), new GroupDtos.SendRequest("@架构师 检查", null, "auto", 2),
                    new GroupChatService.StreamListener() {
                        @Override public void onExpression(String peerId, String face) {
                            events.add(peerId + ":" + face);
                        }
                        @Override public void onProgress(GroupDtos.GroupMessageView message) {
                            events.add(message.peerId() + ":" + message.content());
                        }
                        @Override public void onSpeakerEnd(GroupDtos.GroupMessageView message) {
                            events.add("end:" + message.peerId());
                        }
                    });
            assertEquals(List.of("arch:已读日志，继续核对", "arch:curious", "arch:wary", "end:arch", "end:qa"), events);
            assertEquals(List.of("arch", "qa"), result.speakers());
            assertEquals(2, result.speeches());
            assertEquals(4, f.service.rewind(group.id(), result.userMessageId()));
            assertTrue(f.service.listMessages(group.id()).isEmpty());
        }
    }

    @Test
    void groupClientDetailsAreAvailableOnDemandButOmittedFromStoredRoundsAndRequestTraces() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "设备", List.of("arch", "qa"), null, null, "auto"));
            var count = new AtomicInteger();
            String ip = "203.0.113.81";
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                ObjectNode body = inv.getArgument(1);
                if (count.getAndIncrement() == 0) {
                    assertTrue(body.path("tools").toString().contains(ClientEnvironmentTool.NAME));
                    assertFalse(body.toString().contains(ip));
                    var reply = f.om.createObjectNode().put("role", "assistant");
                    reply.putArray("tool_calls").addObject().put("id", "device1").put("type", "function")
                            .putObject("function").put("name", ClientEnvironmentTool.NAME).put("arguments", "{}");
                    return new OpenAiChatClient.RawResult(reply, "{}", "tool_calls");
                }
                assertTrue(body.path("messages").toString().contains(ip));
                return f.textReply("已读取");
            });
            var snapshot = new ClientEnvironmentTool.Snapshot(f.om.createObjectNode().put("ip", ip).toString());
            f.service.sendMessage(group.id(), new GroupDtos.SendRequest("@架构师 设备", null, "auto", 1), null, snapshot);
            assertEquals(2, count.get());
            var stored = f.jdbc.queryForMap("select tool_rounds, context from chat_message where role='peer'");
            assertFalse(stored.toString().contains(ip));
            assertTrue(stored.get("tool_rounds").toString().contains(ClientEnvironmentTool.REDACTED));
            assertTrue(stored.get("context").toString().contains(ClientEnvironmentTool.REDACTED));
        }
    }

    @Test
    void mentionRoutingAndAgentHandoffRespectsMaxHopsGuardrail() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "架构讨论", List.of("arch", "qa", "writer"), null, null, "auto"));

            AtomicInteger turn = new AtomicInteger();
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                ObjectNode body = inv.getArgument(1);
                f.capturedBodies.add(body.deepCopy());
                return switch (turn.getAndIncrement()) {
                    case 0 -> f.control("qa","建议用 PostgreSQL 存储图谱索引，请 @测试工程师 复核压测风险。");
                    case 1 -> f.control("arch","同意 PG，但需要注意连接池上限，@架构师 请确认并发配额。");
                    default -> f.textReply("已确认连接池配额为 16。");
                };
            });

            var result = f.service.sendMessage(group.id(),
                    new GroupDtos.SendRequest("@架构师 帮忙评估一下数据库选型", null, "auto", 2), null);

            // maxHops=2 截断在 2 次发言（arch → qa），不会无限乒乓循环
            assertEquals(List.of("arch", "qa"), result.speakers());
            assertEquals(2, result.speeches());
            assertFalse(result.stopped());

            var msgs = f.service.listMessages(group.id());
            assertEquals(3, msgs.size());
            assertEquals("user", msgs.get(0).role());
            assertEquals("arch", msgs.get(1).peerId());
            assertEquals("qa", msgs.get(2).peerId());
            verify(f.memoryIngest, times(2)).tap(eq(group.id()), any(), anyString(), anyString(), anyString());
        }
    }

    @Test void fallbackUsesRolesSemanticallyThenRotatesWithoutNameSubstringTriggers() throws Exception {
        try (var f = new Fixture()) {
            var members = List.of(f.architect,f.qa);
            assertEquals(List.of(f.architect),f.scheduler.selectInitialSpeakers("auto","测试工程师无关", members,List.of(),null,null));
            f.scheduler.setRanker((q,candidates) -> java.util.Map.of(1,0.93));
            assertEquals(List.of(f.qa),f.scheduler.selectInitialSpeakers("auto","排查边缘场景",members,List.of(),null,null));
            assertEquals(List.of(f.architect),f.scheduler.selectInitialSpeakers("auto","@架构师",members,List.of(),null,null));
        }
    }

    @Test
    void ordinaryReplyDoesNotControlTheFloor() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "讨论", List.of("arch","qa"), null,null,"auto"));
            when(f.llm.chatRaw(any(),any(),any(),anyString(),any())).thenReturn(f.textReply("[PASS] 只是文本 @测试工程师"));
            var result=f.service.sendMessage(group.id(),new GroupDtos.SendRequest("@架构师 说明",null,"auto",3),null);
            assertEquals(List.of("arch"),result.speakers());
            assertEquals("[PASS] 只是文本 @测试工程师",f.service.listMessages(group.id()).getLast().content());
        }
    }

    @Test
    void passReplySkipsPersistenceWithoutPollutingTimeline() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "全员评审", List.of("arch", "qa"), null, null, "all"));

            AtomicInteger turn = new AtomicInteger();
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv ->
                    turn.getAndIncrement() == 0
                            ? f.textReply("这个接口幂等键已经覆盖了全部并发路径。")
                            : f.control(null,null));

            List<String> passed = new ArrayList<>();
            var result = f.service.sendMessage(group.id(),
                    new GroupDtos.SendRequest("接口还有漏洞吗？", null, "all", 4),
                    new GroupChatService.StreamListener() {
                        @Override
                        public void onPass(String peerId, String peerName) {
                            passed.add(peerId);
                        }
                    });

            assertEquals(List.of("arch"), result.speakers());
            assertEquals(1, result.speeches());
            assertEquals(List.of("qa"), passed);
            var msgs = f.service.listMessages(group.id());
            assertEquals(2, msgs.size(), "主动让过的成员不应写入 chat_message 污染共享时间线");
        }
    }

    @Test
    void prefixCacheAppendOnlyMergesConsecutiveUserTurnsAndSharesProjectMemory() throws Exception {
        try (var f = new Fixture()) {
            f.projects.insert("p-alpha", null, "Alpha", "software", false, "active", "核心后端项目");
            // 写入一条项目级 L1 记忆，验证群内不同 Agent 共享同一项目记忆
            f.items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L1", "p-alpha", "seed-session", null, "arch"),
                    new MemoryItemStore.Governance("arch", "extracted", "confirmed", "normal", MemoryIdentity.REAL),
                    "decision", "统一数据库", "Alpha 项目统一采用 SQLite WAL + 向量索引", 0.95, "auto", null, null);

            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "Alpha 核心群", List.of("arch", "qa"), "p-alpha", null, "all"));

            // 先造一段已有历史：用户 -> 架构师 -> 测试工程师
            f.store.insertMessage(group.id(), "user", null, null, "背景：我们要做缓存优化", null, null, null, null, null);
            f.store.insertMessage(group.id(), "peer", "arch", "架构师", "我先给出缓存分层方案", null, null, null, null, null);
            f.store.insertMessage(group.id(), "peer", "qa", "测试工程师", "我补充缓存击穿测试", null, null, null, null, null);

            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                ObjectNode body = inv.getArgument(1);
                f.capturedBodies.add(body.deepCopy());
                return f.textReply("收到，继续推进。");
            });

            f.service.sendMessage(group.id(),
                    new GroupDtos.SendRequest("@测试工程师 下一步怎么验证？", null, "auto", 2), null);

            assertEquals(1, f.capturedBodies.size());
            ArrayNode msgs = (ArrayNode) f.capturedBodies.getFirst().get("messages");
            // 校验严格角色交替（不允许出现相邻两条 user 消息）
            for (int i = 1; i < msgs.size(); i++) {
                String prevRole = msgs.get(i - 1).path("role").asText();
                String currRole = msgs.get(i).path("role").asText();
                if (!"system".equals(prevRole)) {
                    assertNotEquals(prevRole, currRole, "相邻两条非 system 消息不应有相同 role: " + msgs);
                }
            }
            // qa 看自己历史为 assistant，看用户与 arch 的连续发言应合并为 user，且尾部包含共享项目记忆
            boolean sawSelfAssistant = false;
            boolean sawSharedProjectFact = false;
            for (JsonNode m : msgs) {
                if ("assistant".equals(m.path("role").asText()) && m.path("content").asText().contains("缓存击穿测试")) {
                    sawSelfAssistant = true;
                }
                if ("user".equals(m.path("role").asText()) && m.path("content").asText().contains("SQLite WAL")) {
                    sawSharedProjectFact = true;
                }
            }
            assertTrue(sawSelfAssistant, "成员自身历史应映射为 assistant 视角");
            assertTrue(sawSharedProjectFact, "群内成员应共享绑定项目的 L1 记忆");
        }
    }

    @Test
    void retryRemovesRevokedGroupMemoryWithoutChangingTheSpeakersWords() throws Exception {
        try (var f = new Fixture()) {
            f.runtime.setLiveMemory(new MemoryLiveContext(f.items,
                    new MemoryWorkStore(f.jdbc)));
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "讨论", List.of("arch", "qa"), null, null, "auto"));
            long id = f.items.insert(new MemoryItemStore.Ownership(null, "AGENT", "AGENT", "L2",
                            null, null, null, "arch"),
                    new MemoryItemStore.Governance("arch", "real", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "版本", "已撤回的旧方案", 0.95, "manual", null, null);
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                f.capturedBodies.add(((ObjectNode) inv.getArgument(1)).deepCopy());
                if (f.capturedBodies.size() == 1) {
                    f.items.setStatus(id, "revoked");
                    throw new OpenAiChatClient.ChatFailure(503, "retry", null, 0L);
                }
                return f.textReply("完成");
            });
            String userText = "请解释 <rukksh-memory>示例</rukksh-memory>";
            f.service.sendMessage(group.id(), new GroupDtos.SendRequest("@架构师 " + userText, null, "auto", 1), null);
            assertEquals(2, f.capturedBodies.size());
            assertTrue(f.capturedBodies.getFirst().toString().contains("已撤回的旧方案"));
            assertFalse(f.capturedBodies.getLast().toString().contains("已撤回的旧方案"));
            for (var sent : f.capturedBodies) {
                assertTrue(sent.toString().contains(userText));
                assertFalse(sent.toString().contains("_rukksh_"));
            }
        }
    }

    @Test
    void toolRoundChecksExpandedSchemasBeforeSubmission() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "讨论", List.of("arch", "qa"), null, null, "auto"));
            f.store.insertMessage(group.id(), "user", null, null, "本轮任务", null, null, null, null, null);
            var turn = f.assembler.assemble(f.store.findById(group.id()).orElseThrow(), f.architect,
                    List.of(f.architect, f.qa), f.store.listMessages(group.id()), null,
                    new ModelTarget("http://mock.local", "key", "model"), "本轮任务", "test", 16_384);
            assertTrue(turn.prepare(0, turn.body()).body().toString().contains("本轮任务"));
            turn.body().withArray("tools").addObject().put("description", "扩展工具".repeat(5000));
            assertThrows(DomainException.class, () -> turn.prepare(1, turn.body()));
        }
    }

    @Test
    void compactionAndRewindWorkCleanlyOnUnifiedStore() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "长讨论群", List.of("arch", "qa"), null, null, "auto"));

            long midUserId = -1;
            for (int i = 1; i <= 5; i++) {
                long uid = f.store.insertMessage(group.id(), "user", null, null, "第 " + i + " 轮问题", null, null, null, null, null);
                if (i == 2) midUserId = uid;
                f.store.insertMessage(group.id(), "peer", "arch", "架构师", "第 " + i + " 轮架构结论", null, null, null, null, null);
            }

            var compacted = f.service.compact(group.id(), null);
            assertTrue(compacted.compacted());
            assertTrue(compacted.compactedMessages() > 0);
            assertTrue(f.service.getGroup(group.id()).compacted());

            // 压缩后组装上下文应包含 <context-compaction> 交接摘要
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                f.capturedBodies.add(((ObjectNode) inv.getArgument(1)).deepCopy());
                return f.textReply("基于前面摘要继续。");
            });
            f.service.sendMessage(group.id(), new GroupDtos.SendRequest("@架构师 总结进度", null, "auto", 1), null);
            assertTrue(f.capturedBodies.getFirst().path("messages").toString().contains("<context-compaction"));

            // 回退到 cutoff 之前的消息应自动清空过期压缩检查点
            int removed = f.service.rewind(group.id(), midUserId);
            assertTrue(removed > 0);
            assertFalse(f.service.getGroup(group.id()).compacted(), "回退越过压缩水位线后应清空过期压缩阶段");
        }
    }

    @Test
    void stopCancelsInFlightGroupTurnImmediately() throws Exception {
        try (var f = new Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "打断测试群", List.of("arch", "qa"), null, null, "all"));

            CountDownLatch entered = new CountDownLatch(1);
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(inv -> {
                OpenAiChatClient.CallControl control = inv.getArgument(4);
                entered.countDown();
                for (int i = 0; i < 60 && !control.cancelled(); i++) {
                    Thread.sleep(20);
                }
                if (control.cancelled()) {
                    throw new java.util.concurrent.CancellationException("cancelled");
                }
                return f.textReply("未被取消");
            });

            AtomicReference<GroupDtos.TurnResult> resultRef = new AtomicReference<>();
            Thread worker = Thread.ofVirtual().start(() -> resultRef.set(
                    f.service.sendMessage(group.id(), new GroupDtos.SendRequest("开始长讨论", null, "all", 4), null)));

            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertTrue(f.service.stop(group.id()));
            worker.join(3000);

            assertNotNull(resultRef.get());
            assertTrue(resultRef.get().stopped());
            assertEquals(0, resultRef.get().speeches(), "被打断后不应再派发下一位成员");
        }
    }
}
