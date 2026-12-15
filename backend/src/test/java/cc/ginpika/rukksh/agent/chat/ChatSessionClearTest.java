package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.runtime.TaskCheckpointService;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class ChatSessionClearTest {

    static final class Fixture implements AutoCloseable {
        final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        final JdbcTemplate jdbc = new JdbcTemplate(ds);
        final HubSessionStore sessions = new HubSessionStore(jdbc);
        final ChatMessageStore messages = new ChatMessageStore(jdbc);
        final TurnStore turns = new TurnStore(jdbc);
        final TaskStore tasks = new TaskStore(jdbc);
        final ChatLiveStore live = new ChatLiveStore();
        final SessionTodoService todo = mock(SessionTodoService.class);
        final ProjectProgressStore projectProgress = mock(ProjectProgressStore.class);
        final ProjectWorkflowService projectWorkflows = mock(ProjectWorkflowService.class);
        final SubagentToolPort subagents = mock(SubagentToolPort.class);
        final ChatSessionService service;

        Fixture() throws Exception {
            ScriptUtils.executeSqlScript(ds.getConnection(), new ClassPathResource("schema.sql"));
            jdbc.execute("PRAGMA foreign_keys=ON");
            var raw = new ChatSessionService(sessions, messages, live, todo, new ObjectMapper(),
                    turns, mock(MemoryIngest.class), mock(MemoryRetractionStore.class),
                    new TaskCheckpointService(tasks), tasks);
            raw.setProjectProgress(projectProgress);
            raw.setProjectWorkflows(projectWorkflows);
            raw.setSubagents(subagents);
            var proxy = new ProxyFactory(raw);
            proxy.setProxyTargetClass(true);
            var interceptor = new TransactionInterceptor();
            interceptor.setTransactionManager(new DataSourceTransactionManager(ds));
            interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
            proxy.addAdvice(interceptor);
            service = (ChatSessionService) proxy.getProxy();
        }

        void addAiSession(String id, String agentId, int msgCount) {
            sessions.insert(id, "标题-" + id);
            if (agentId != null) {
                jdbc.update("UPDATE hub_session SET agent_id = ? WHERE id = ?", agentId, id);
            }
            for (int i = 0; i < msgCount; i++) {
                long msgId = messages.insert(id, i % 2 == 0 ? "user" : "assistant", "消息-" + i,
                        null, null, null, null, null);
                if (i % 2 == 0) {
                    turns.begin(id, TurnTrigger.Source.USER_INPUT, msgId, null);
                }
            }
        }

        void addGroupSession(String id) {
            long now = System.currentTimeMillis();
            jdbc.update("INSERT INTO hub_session(id, title, mode, created_at, updated_at) VALUES(?, '群聊', 'group', ?, ?)",
                    id, now, now);
            messages.insert(id, "user", "群聊消息", null, null, null, null, null);
        }

        @Override
        public void close() {
            ds.destroy();
        }
    }

    @Test
    void clearMainAgentDeletesNullBlankAndBuiltinSessionsOnly() throws Exception {
        try (var f = new Fixture()) {
            f.addAiSession("main-null", null, 2);
            f.addAiSession("main-blank", "", 1);
            f.addAiSession("main-builtin", BuiltinAgents.CORE, 3);
            f.addAiSession("peer-1-chat", "peer-1", 2);
            f.addGroupSession("group-1");

            ChatDtos.SessionsCleared result = f.service.clearByAgent(BuiltinAgents.CORE);

            assertEquals(3, result.deletedSessions());
            assertEquals(6, result.removedMessages());
            assertEquals(0, result.skippedRunning());
            assertEquals(Set.of("main-null", "main-blank", "main-builtin"), Set.copyOf(result.deletedIds()));

            assertTrue(f.sessions.findById("main-null").isEmpty());
            assertTrue(f.sessions.findById("main-blank").isEmpty());
            assertTrue(f.sessions.findById("main-builtin").isEmpty());
            assertTrue(f.sessions.findById("peer-1-chat").isPresent());
            assertTrue(f.sessions.findById("group-1").isPresent());
            assertEquals(2, f.messages.listBySession("peer-1-chat").size());
            assertEquals(1, f.messages.listBySession("group-1").size());

            verify(f.todo).clear("main-null");
            verify(f.todo).clear("main-blank");
            verify(f.todo).clear("main-builtin");
            verify(f.subagents).cancelSession("main-null");
            verify(f.projectProgress).clear("main-builtin");
            verify(f.projectWorkflows).clearProposal("main-builtin");
            assertFalse(f.live.isRunning("main-null"));
        }
    }

    @Test
    void clearSpecificPeerSkipsRunningSessionsAndKeepsOtherAgents() throws Exception {
        try (var f = new Fixture()) {
            f.addAiSession("main-1", null, 2);
            f.addAiSession("peer-idle-1", "peer-alpha", 2);
            f.addAiSession("peer-idle-2", "peer-alpha", 1);
            f.addAiSession("peer-running", "peer-alpha", 2);
            var running = f.live.start("peer-running", 1L, "生成中");

            ChatDtos.SessionsCleared result = f.service.clearByAgent("peer-alpha");

            assertEquals(2, result.deletedSessions());
            assertEquals(3, result.removedMessages());
            assertEquals(1, result.skippedRunning());
            assertEquals(Set.of("peer-idle-1", "peer-idle-2"), Set.copyOf(result.deletedIds()));

            assertTrue(f.sessions.findById("main-1").isPresent());
            assertTrue(f.sessions.findById("peer-running").isPresent());
            assertTrue(f.sessions.findById("peer-idle-1").isEmpty());
            assertTrue(f.sessions.findById("peer-idle-2").isEmpty());
            assertTrue(f.live.isRunning("peer-running"));
            assertFalse(f.live.isRunning("peer-idle-1"));

            f.live.finish(running, "完成");
            ChatDtos.SessionsCleared second = f.service.clearByAgent("peer-alpha");
            assertEquals(1, second.deletedSessions());
            assertEquals(0, second.skippedRunning());
            assertTrue(f.sessions.findById("peer-running").isEmpty());
        }
    }

    @Test
    void clearEmptyAgentReturnsZeroCounts() throws Exception {
        try (var f = new Fixture()) {
            f.addAiSession("peer-1", "peer-1", 1);
            ChatDtos.SessionsCleared result = f.service.clearByAgent(null);
            assertEquals(0, result.deletedSessions());
            assertEquals(0, result.removedMessages());
            assertEquals(0, result.skippedRunning());
            assertTrue(result.deletedIds().isEmpty());
            assertTrue(f.sessions.findById("peer-1").isPresent());
        }
    }
}
