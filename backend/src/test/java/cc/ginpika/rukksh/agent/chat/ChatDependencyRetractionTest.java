package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.runtime.ExecStore;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * R3 · 派生内容遵守来源的撤回：主答复、子报告与批次归纳记录持久依赖，
 * 任一必需来源被撤回或退出授权后，派生内容退出模型请求与回读，但保留在用户转录中。
 */
class ChatDependencyRetractionTest {

    private static final String AGENT = AgentDirectory.BUILTIN_ID;
    private static final String SESSION = "chat";

    private final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(ds);
    private final ObjectMapper om = new ObjectMapper();
    private final ChatMessageStore messages = new ChatMessageStore(jdbc);
    private final TurnStore turns = new TurnStore(jdbc);
    private final TaskStore taskStore = new TaskStore(jdbc);
    private final ChatTaskRunner chatTasks = new ChatTaskRunner(taskStore);
    private final ChatContextSources sources = new ChatContextSources(jdbc, om);
    private final ProjectProgressStore progress = new ProjectProgressStore(jdbc, new cc.ginpika.rukksh.config.MemoryProps());

    private long user1;
    private long childExec;
    private long report;
    private long user2;
    private long reply2;

    @BeforeEach
    void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        jdbc.update("INSERT INTO hub_session(id, mode, created_at) VALUES(?, 'ai', 1)", SESSION);
        // 轮 1：委派子代理
        user1 = messages.insert(SESSION, "user", "请排查日志", null, null, null, null, null);
        long parent = chatTasks.begin(SESSION, AGENT, "parent", "请排查日志");
        long parentTurn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, user1, parent);
        String payload = """
                {"_rukksh_context":{"parent_task_id":%d,"turn_id":%d,"project_id":null,"refs":["message:%d"]}}
                """.formatted(parent, parentTurn, user1);
        childExec = taskStore.beginExec(ExecStore.KIND_AGENT, null, null, parent, SESSION,
                AGENT, "排查", payload, null);
        report = messages.insert(SESSION, "assistant", "完整报告正文", null, null, null,
                ChatMessageStore.KIND_SUBAGENT, """
                {"contextScoped":true,"execId":%d,"summary":"短结论"}
                """.formatted(childExec));
        // 轮 2：主答复引用了子代理执行与报告
        user2 = messages.insert(SESSION, "user", "总结一下", null, null, null, null, null);
        long task2 = chatTasks.begin(SESSION, AGENT, "reply", "总结一下");
        long turn2 = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, user2, task2);
        reply2 = messages.insert(SESSION, "assistant", "根据子代理结论……", null, null, null, null, null);
        turns.complete(turn2, reply2);
        sources.recordDependencies(SESSION, AGENT, null, reply2,
                Set.of("subagent:" + childExec, "message:" + report));
    }

    @AfterEach
    void close() {
        ds.destroy();
    }

    @Test
    void directSubagentRetractionHidesReportWithoutCascadingToUnrelatedMainReply() {
        Set<Long> visible = sources.visibleMessageIds(SESSION, AGENT, null);
        assertTrue(visible.containsAll(List.of(user1, report, user2, reply2)));

        // Round 3：直接撤回子代理任务隐藏子代理报告本身，但不再做 R3 级联隐藏主对话回复
        jdbc.update("INSERT INTO memory_retracted_source(ref, retracted_at) VALUES(?, 1)",
                "task:" + childExec);
        visible = sources.visibleMessageIds(SESSION, AGENT, null);
        assertFalse(visible.contains(report));
        assertTrue(visible.contains(reply2));
        assertTrue(visible.contains(user2));
    }

    @Test
    void retractedSourceStaysOutOfProjectProgress() {
        // 项目续接是模型材料：被撤回的助手正文不得进入摘录
        jdbc.update("INSERT INTO memory_retracted_source(ref, retracted_at) VALUES(?, 1)",
                "chat_message:" + reply2);
        jdbc.update("INSERT INTO hub_session(id, mode, created_at) VALUES('target', 'ai', 1)");
        progress.grant("target", SESSION, AGENT);
        var read = progress.read(cc.ginpika.rukksh.ai.core.MemoryExec.chat(AGENT,null,"target",null,false),SESSION);
        assertTrue(read == null || read.messageIds().stream().noneMatch(id -> id == reply2));
    }

    @Test
    void branchCopiesKeepSubagentReportsAndMainRepliesVisibleToModel() {
        // Round 3：从含子代理结论的会话分支出去后，新分支里模型依然能完整看到已复制的子报告与主答复
        jdbc.update("INSERT INTO hub_session(id, mode, created_at) VALUES('branch', 'ai', 1)");
        assertEquals(4, messages.copyUpTo(SESSION, "branch", reply2));
        var rows = messages.listBySession("branch");
        long branchReport = rows.stream().filter(r -> r.content().equals("完整报告正文"))
                .mapToLong(r -> r.id()).findFirst().orElse(-1);
        long branchReply = rows.stream().filter(r -> r.content().equals("根据子代理结论……"))
                .mapToLong(r -> r.id()).findFirst().orElse(-1);
        assertTrue(branchReport > 0 && branchReply > 0);
        Set<Long> branchVisible = sources.visibleMessageIds("branch", AGENT, null);
        assertTrue(branchVisible.contains(branchReport));
        assertTrue(branchVisible.contains(branchReply));
        assertEquals(4, rows.size());
    }
}
