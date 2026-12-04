package cc.ginpika.rukksh.agent.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.RukkshApplication;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

class TaskRecoveryStartupTest {

    @Test
    void restartsTwiceWithCheckpointsFromSessionlessHeartbeatAndPlan(@TempDir Path dir) {
        Path database = dir.resolve("recovery.db");
        String runId = "crashed-run";
        long heartbeatId;
        long planId;
        try (var app = start(database)) {
            var tasks = app.getBean(TaskStore.class);
            var checkpoints = app.getBean(TaskCheckpointService.class);
            app.getBean(ExecStore.class).insertRun(runId, "builtin", 1, "manual");
            heartbeatId = tasks.beginExec(ExecStore.KIND_HEARTBEAT, runId, null, null,
                    null, "builtin", "心跳", null, "[]");
            planId = tasks.beginExec(ExecStore.KIND_PLAN, runId, "plan", heartbeatId,
                    null, "builtin", "计划", null, "[]");
            checkpoints.save(heartbeatId, checkpoint("heartbeat", "心跳已完成第一轮"));
            checkpoints.save(planId, checkpoint("plan", "计划已完成第二轮"));
        }

        for (int restart = 0; restart < 2; restart++) {
            try (var app = start(database)) {
                assertRestored(app, heartbeatId, "心跳已完成第一轮");
                assertRestored(app, planId, "计划已完成第二轮");
                var run = app.getBean(ExecStore.class).run(runId).orElseThrow();
                assertEquals(TaskStore.ST_INTERRUPTED, run.status());
                assertNotNull(run.finishedAt());
                assertTrue(app.getBean(MemoryWorkStore.class).bySession("", 10).isEmpty());
            }
        }
    }

    private static String checkpoint(String kind, String progress) {
        return """
                {"kind":"%s","round":1,"work":[{"kind":"progress","body":"%s"}]}
                """.formatted(kind, progress);
    }

    private static void assertRestored(ConfigurableApplicationContext app, long taskId, String progress) {
        var task = app.getBean(TaskStore.class).task(taskId).orElseThrow();
        assertEquals(TaskStore.ST_INTERRUPTED, task.status());
        assertNull(task.sessionId());
        var restored = app.getBean(MemoryWorkStore.class).openByTask(taskId, System.currentTimeMillis(), 10);
        assertEquals(1, restored.size());
        var work = restored.getFirst();
        assertEquals(taskId, work.taskId());
        assertNull(work.sessionId());
        assertEquals(WorkingSetRestorer.RESTORE_TITLE, work.title());
        assertTrue(work.body().contains(progress));
    }

    private static ConfigurableApplicationContext start(Path database) {
        return new SpringApplicationBuilder(RukkshApplication.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .run("--spring.config.location=classpath:/application.yaml", "--RUKKSH_DB_PATH=" + database,
                        "--logging.file.name=", "--logging.file.path=", "--rukksh.heartbeat.enabled=false",
                        "--rukksh.heartbeat.initial-delay-ms=3600000");
    }
}
