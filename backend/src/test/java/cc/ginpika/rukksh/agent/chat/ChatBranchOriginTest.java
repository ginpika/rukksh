package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Round 3 · 单人本地助手的分支独立快照契约（移除旧版 R2 原会话改绑/回退导致分支副本隐身）：
 * 分支会话一旦创建即独立于原会话，原会话改绑、回退或撤回不会让分支会话对模型失忆；
 * 分支自身回退或直接撤回分支消息仍即时生效。
 */
class ChatBranchOriginTest {

    private static final String AGENT = AgentDirectory.BUILTIN_ID;
    private static final String SOURCE = "source-session";
    private static final String BRANCH = "branch-session";

    private final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(ds);
    private final ObjectMapper om = new ObjectMapper();
    private final ChatMessageStore messages = new ChatMessageStore(jdbc);
    private final TurnStore turns = new TurnStore(jdbc);
    private final TaskStore tasks = new TaskStore(jdbc);
    private final ChatTaskRunner chatTasks = new ChatTaskRunner(tasks);
    private final HubSessionStore sessions = new HubSessionStore(jdbc);
    private final ChatContextSources sources = new ChatContextSources(jdbc, om);

    private long sourceUser;
    private long sourceReply;

    @BeforeEach
    void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        jdbc.update("INSERT INTO hub_session(id, mode, created_at) VALUES(?, 'ai', 1)", SOURCE);
        jdbc.update("INSERT INTO hub_session(id, mode, created_at) VALUES(?, 'ai', 1)", BRANCH);
        sourceUser = messages.insert(SOURCE, "user", "跑团提问", null, null, null, null, null);
        long task = chatTasks.begin(SOURCE, AGENT, "test", "跑团提问");
        long turn = turns.begin(SOURCE, TurnTrigger.Source.USER_INPUT, sourceUser, task);
        sourceReply = messages.insert(SOURCE, "assistant", "跑团答复", null, null, null, null, null);
        turns.complete(turn, sourceReply);
        assertEquals(2, messages.copyUpTo(SOURCE, BRANCH, sourceReply));
    }

    @AfterEach
    void close() {
        ds.destroy();
    }

    @Test
    void branchCopiesStayReadableWhileOriginalBindingHolds() {
        assertTrue(sources.visibleMessageIds(BRANCH, AGENT, null).size() >= 2);
        long branchUser = copiedId("user");
        assertEquals("跑团提问", sources.readReference(BRANCH, AGENT, null, "message:" + branchUser, 100));
    }

    @Test
    void originalRebindDoesNotCauseBranchAmnesia() {
        jdbc.update("INSERT INTO agent(id, name, created_at, updated_at) VALUES('peer', 'Peer', 1, 1)");
        sessions.updateConfig(SOURCE, null, null, "peer", null, null, null, null);
        assertEquals(2, sources.visibleMessageIds(BRANCH, AGENT, null).size());
        long branchUser = copiedId("user");
        assertEquals("跑团提问", sources.readReference(BRANCH, AGENT, null, "message:" + branchUser, 100));
        assertTranscriptIntact();
    }

    @Test
    void originalRewindDoesNotEraseBranchSnapshot() {
        messages.deleteFrom(SOURCE, sourceUser);
        sessions.invalidateContextStage(SOURCE);
        assertEquals(2, sources.visibleMessageIds(BRANCH, AGENT, null).size());
        assertTranscriptIntact();
    }

    @Test
    void branchOwnRetractionAndRewindOnlyAffectBranch() {
        long branchUser = copiedId("user");
        jdbc.update("INSERT INTO memory_retracted_source(ref, retracted_at) VALUES(?, 1)",
                "chat_message:" + branchUser);
        assertFalse(sources.visibleMessageIds(BRANCH, AGENT, null).contains(branchUser));
        assertTrue(sources.visibleMessageIds(BRANCH, AGENT, null).contains(copiedId("assistant")));
        assertTrue(sources.visibleMessageIds(SOURCE, AGENT, null).contains(sourceUser));
    }

    private long copiedId(String role) {
        return jdbc.queryForObject("SELECT id FROM chat_message WHERE session_id = ? AND role = ? ORDER BY id LIMIT 1",
                Long.class, BRANCH, role);
    }

    private void assertTranscriptIntact() {
        var rows = messages.listBySession(BRANCH);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().anyMatch(r -> "跑团提问".equals(r.content())));
        assertTrue(rows.stream().anyMatch(r -> "跑团答复".equals(r.content())));
    }
}
