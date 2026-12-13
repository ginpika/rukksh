package cc.ginpika.rukksh;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import cc.ginpika.rukksh.agent.member.AgentAnchorService;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionStore;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.tool.memory.ReflectLearnTool;
import cc.ginpika.rukksh.ai.knowledge.store.ChunkStore;
import cc.ginpika.rukksh.ai.knowledge.store.GraphStore;
import cc.ginpika.rukksh.ai.memory.MemoryToolExecutor;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.persistence.migration.SchemaColumnPatches;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** 第九轮现状复现。通过表示观察到了问题。修复时应反转相应断言，再纳入常规 CI。 */
class RoundNineProbeTest {
    final ObjectMapper json = new ObjectMapper();
    final MemoryExec a = MemoryExec.chat("builtin", "A", "sa", 1L, "t1", MemoryIdentity.REAL);
    final MemoryExec b = MemoryExec.chat("builtin", "B", "sb", 2L, "t2", MemoryIdentity.REAL);
    final MemoryExec f = MemoryExec.chat("builtin", "A", "sf", 3L, "t3", MemoryIdentity.FICTION);
    final org.springframework.jdbc.datasource.SingleConnectionDataSource db = TestSqliteDb.dataSource();
    final JdbcTemplate jdbc = new JdbcTemplate(db);
    final CognitiveEvolutionStore store = new CognitiveEvolutionStore(jdbc);
    final MemoryToolExecutor tools = new MemoryToolExecutor(null, null, null, null, null, null,
            null, null, new MemoryProps(), json);
    final ToolExecutionStore log = new ToolExecutionStore(jdbc);
    final ToolExecutionRecorder recorder = new ToolExecutionRecorder(log, mock(RuntimeEventBus.class));

    @BeforeEach void init() {
        new SchemaColumnPatches(jdbc).apply();
        tools.setEvolution(store);
        recorder.setEvolution(store);
    }
    @AfterEach void close() { db.destroy(); }

    String run(MemoryExec exec, ObjectNode args) {
        return MemoryScopeCtx.run(exec, () -> tools.run(ReflectLearnTool.NAME, args));
    }
    long create() {
        run(a, json.createObjectNode().put("action", "record_lesson")
                .put("trigger_hint", "sqlite").put("principle", "A_ONLY"));
        return store.listActive("builtin", "A", 1).getFirst().id();
    }
    void vote(MemoryExec exec, long id) {
        run(exec, json.createObjectNode().put("action", "feedback")
                .put("lesson_id", id).put("outcome", "helped"));
    }
    void signal(String type) {
        store.recordSignal("builtin", "sa", "A", 1L, type, "example", "A_DETAIL");
    }

    @Test void otherProjectCanSeeSignalAndAnchorAndVote() {
        long id = create();
        assertTrue(store.listActive("builtin", "B", 10).isEmpty());
        signal("tool_failure");
        assertTrue(run(b, json.createObjectNode().put("action", "list_signals")).contains("A_DETAIL"));
        jdbc.update("INSERT INTO agent(id,name,builtin,sort,role,created_at,updated_at)"
                + " VALUES('builtin','demo',1,0,'assistant',1,1)");
        var anchor = new AgentAnchorService(new AgentStore(jdbc), mock(GraphStore.class), mock(ChunkStore.class));
        ReflectionTestUtils.setField(anchor, "evolution", store);
        assertTrue(MemoryScopeCtx.run(b, () -> anchor.text("builtin")).contains("A_ONLY"));
        vote(b, id);
        assertEquals(1, store.findById(id).orElseThrow().helpedCount());
    }

    @Test void fictionCanReadAndVoteForRealLesson() {
        long id = create();
        assertTrue(run(f, json.createObjectNode().put("action", "list_lessons")).contains("A_ONLY"));
        vote(f, id);
        assertEquals(1, store.findById(id).orElseThrow().helpedCount());
    }

    @Test void sameTurnSelfReportsAreSufficient() {
        long id = create();
        vote(a, id);
        vote(a, id);
        assertEquals("validated", store.findById(id).orElseThrow().status());
    }

    @Test void recoveredFailuresBecomeLessonEvenAfterRetraction() {
        for (int i = 0; i < 3; i++) {
            signal("tool_failure");
            signal("tool_recovery");
        }
        store.retractBySources(List.of("task:1"));
        assertEquals(1, store.sleepEvolve(System.currentTimeMillis()).immuneLessons());
        var lesson = store.listActive("builtin", "A", 1).getFirst();
        assertEquals("[]", lesson.sourceRefs());
        assertTrue(lesson.principle().contains("A_DETAIL"));
        assertEquals(0, store.retractBySources(List.of("task:1")));
    }

    @Test void oldSignalsStillQualifyForWakeup() {
        for (String type : List.of("user_rewind", "tool_recovery", "tool_failure")) signal(type);
        store.sleepEvolve(System.currentTimeMillis() + 90L * 86_400_000L);
        assertEquals(3, store.countUnprocessedSignals("builtin"));
    }

    @Test void recorderTreatsCancellationAsFailureAndBusinessFailureAsDone() {
        var call = json.createObjectNode();
        call.putObject("function").put("name", "example").put("arguments", "{}");
        assertThrows(CancellationException.class, () -> recorder.record("sa", "1", "b", call,
                () -> { throw new CancellationException("stop"); }));
        assertEquals("failed", log.recent("sa", 1).getFirst().status());
        recorder.record("sa", "1", "b", call, () -> "编程任务操作失败：任务不存在");
        assertEquals("done", log.recent("sa", 1).getFirst().status());
    }
}
