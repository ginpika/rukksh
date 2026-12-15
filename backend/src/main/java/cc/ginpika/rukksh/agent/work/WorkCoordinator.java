package cc.ginpika.rukksh.agent.work;

import cc.ginpika.rukksh.agent.runtime.ExecStore;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.stats.TokenUsageService;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** A scheduled beat performs one durable step. Manual runs stop at the first handoff or after one stage. */
@Service
public class WorkCoordinator {
    private final WorkService work;
    private final WorkContext context;
    private final WorkAnalyst analyst;
    private final CognitiveEvolutionStore evolution;
    private final ExecStore execs;
    private final WorkCoding coding;

    public WorkCoordinator(WorkService work, WorkContext context, WorkAnalyst analyst,
                           CognitiveEvolutionStore evolution, ExecStore execs, WorkCoding coding) {
        this.coding=coding;
        this.work = work;
        this.context = context;
        this.analyst = analyst;
        this.evolution = evolution;
        this.execs = execs;
    }

    public List<WorkService.Continuation> continuations() { return work.continuations(); }

    public void flushNotices() { work.flushNotices(); }

    public WorkService.Target due(String agent) { return work.due(agent); }

    public Runnable prepare(WorkService.Target target, boolean auto, OpenAiChatClient.CallControl control) {
        var first = work.claim(target,auto);
        return () -> {
            var job = first;
            for (int i=0;i<3;i++) {
                var next = advance(job,auto,control);
                if (auto || next == null || !List.of("execute","verify").contains(next.phase()) || i==2) return;
                try {
                    job = work.claim(new WorkService.Target(first.owner(),next.id(),next.version()),false);
                } catch (DomainException changed) { return; }
            }
        };
    }

    private Work.Goal advance(Work.Job job, boolean auto, OpenAiChatClient.CallControl control) {
        String runId = UUID.randomUUID().toString();
        String agent = job.goal().agentId();
        boolean success = false;
        boolean began = false;
        try {
            if (auto) {
                evolution.beginBeat(runId,agent,"项目工作 · " + job.goal().phase(),List.of(),List.of());
                began = true;
                TokenUsageService.startBeat(runId);
            }
            execs.insertRun(runId,agent,0,auto ? "work" : "work_manual");
            var snapshot = context.read(job.owner(),job.goal());
            var config=coding.config(job.goal().id());
            if (config!=null) {
                var code=coding.advance(job,snapshot,config,work,auto,control);
                var next=work.finish(job,snapshot,null,code,auto);
                success=true;
                return next;
            }
            var response = analyst.run(job,snapshot,work.items(job.goal().id()),runId,control,
                    task -> {
                        try { work.registered(job,task); }
                        catch (RuntimeException stale) {
                            execs.failExec(task,"项目执行已失效");
                            throw stale;
                        }
                    });
            var next = work.commit(job,snapshot,response,auto);
            success = true;
            return next;
        } catch (RuntimeException error) {
            if (!(error instanceof DomainException)) LoggerFactory.getLogger(getClass()).warn("项目分析未完成 goal={} phase={}",job.goal().id(),job.goal().phase(),error);
            work.failed(job,error instanceof DomainException ? error.getMessage() : "推进未完成，请检查模型或 IDE 任务后重试");
            return null;
        } finally {
            if (began) {
                TokenUsageService.endBeat();
                evolution.endBeat(runId,List.of(),success);
            }
            execs.finishRun(runId,success ? "done" : "failed",1,null);
            work.flushNotices();
        }
    }
}
