package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.memory.store.MemoryIngestStore;
import cc.ginpika.rukksh.config.MemoryProps;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Persistent, source-linked extraction queue. Conversation latency is isolated from model work. */
@Component
public class MemoryIngest {
    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.core.MemoryAccess access;
    private static final Logger log=LoggerFactory.getLogger(MemoryIngest.class);
    /** 助手长回复（代码粘贴/日志分析）送提炼前限长，避免一轮对话扇出多个冗余 12K 提炼窗口。 */
    private static final int ASSISTANT_INGEST_CLIP = 4_000;
    /** 纯寒暄/确认应答词：短消息命中这些词才作为噪声跳过；像「用PG」「选B」「叫我老王」等简短有效决策放行提炼。 */
    private static final Set<String> PURE_FILLER = Set.of(
            "好", "好的", "好呀", "好哒", "嗯", "嗯嗯", "哦", "哦哦", "行", "可以", "收到", "明白", "知道了",
            "了解", "谢谢", "感谢", "哈哈", "哈哈哈", "ok", "okay", "yes", "no", "yep", "nope", "thanks", "thx", "ty", "继续");
    private final MemoryProps props;
    private final MemoryExtractor extractor;
    private final MemoryIngestStore jobs;
    private final ExecutorService work=Executors.newVirtualThreadPerTaskExecutor();
    private ScheduledExecutorService scanner;
    public MemoryIngest(MemoryProps props,MemoryExtractor extractor,MemoryIngestStore jobs) {
        this.props=props;this.extractor=extractor;this.jobs=jobs;
    }
    @PostConstruct void start() {
        scanner=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"memory-ingest");t.setDaemon(true);return t;});
        scanner.scheduleWithFixedDelay(this::scan,1000,30_000,TimeUnit.MILLISECONDS);
    }
    @PreDestroy void stop() {
        if(scanner!=null) scanner.shutdownNow();
        work.shutdown();
    }
    public void tap(String session,MemoryExec exec,String user,String assistant) { tap(session,exec,user,assistant,null); }
    public void tap(String session,MemoryExec exec,String user,String assistant,String refs) {
        if(!props.isEnabled() || session==null || user==null || user.isBlank()) return;
        MemoryExec scope=ScopeGuard.resolve(exec);
        if(!ScopeGuard.allowWrite(props,scope,"MemoryIngest.tap")) return;
        if(access!=null && !access.allowed(scope)) return;
        boolean explicit=MemoryExtractor.isExplicit(user);
        String strippedUser = user.strip();
        String normalizedFiller = strippedUser.toLowerCase(java.util.Locale.ROOT).replaceAll("[。！？!?.，,~～\\s]+", "");
        boolean hasAssistantContext = assistant != null && !assistant.isBlank();
        if (!explicit && (PURE_FILLER.contains(normalizedFiller)
                || (!hasAssistantContext && strippedUser.length() < props.getNoiseMinChars())
                || strippedUser.length() < 2)) {
            return;
        }
        refs=MemoryTime.anchor(refs,props.getTimeZone());
        String clippedAssistant = assistant == null ? "" : assistant.strip();
        if (clippedAssistant.length() > ASSISTANT_INGEST_CLIP) {
            clippedAssistant = clippedAssistant.substring(0, ASSISTANT_INGEST_CLIP) + "…";
        }
        String text="【用户】"+user.strip()+(clippedAssistant.isEmpty()?"":"\n【助手】"+clippedAssistant);
        String group=jobs.enqueue(scope,text,refs,explicit,props.getIdleMs());
        if(explicit) work.execute(()->flush(group));
    }
    public void tapExec(String title,String output) { tapExec(null,title,output); }
    public void tapExec(MemoryExec explicit,String title,String output) {
        MemoryExec exec=ScopeGuard.resolve(explicit);
        if(!props.isEnabled() || exec==null || output==null || output.isBlank()) return;
        if(access!=null && !access.allowed(exec)) return;
        String text="【"+(title==null?"执行结论":title)+"】\n"+output;
        String refs=exec.taskId()==null?null:MemoryEvidence.ref("task",exec.taskId(),text);
        refs=MemoryTime.anchor(refs,props.getTimeZone());
        String group=jobs.enqueue(exec,text,refs,false,0);
        work.execute(()->flush(group));
    }
    public CompletableFuture<Boolean> distill(MemoryExec exec,String text,String refs) { return extractor.distillAsync(exec,text,refs); }
    public void rewind(String session,Set<Long> ids) {
        jobs.rewind(session,ids.stream().map(id->"chat_message:"+id).collect(java.util.stream.Collectors.toSet()));
    }
    private void scan() {
        if(!props.isEnabled()) return;
        try { for(String group:jobs.dueGroups(props.getBatchTurns())) work.execute(()->flush(group)); }
        catch(RuntimeException e) { log.warn("记忆提炼队列扫描失败，稍后重试：{}",e.getMessage()); }
    }
    private void flush(String group) {
        List<MemoryIngestStore.Job> batch=jobs.claim(group,props.getBatchTurns());
        if(batch.isEmpty()) return;
        try {
            // 仅由 MemoryExtractor 统一附加一次逐消息时间依据，消除 tap/flush/extractor 三重重复。
            String text=batch.stream().map(MemoryIngestStore.Job::text).collect(java.util.stream.Collectors.joining("\n\n"));
            String refs=batch.stream().map(MemoryIngestStore.Job::refs).reduce(null,MemoryEvidence::merge);
            for(var job:batch) refs=MemoryEvidence.merge(refs,"[{\"ref\":\"graph_job:"+job.id()+":"+job.token()+"\"}]");
            var future=extractor.extractConversationAsync(batch.getLast().exec(),text,batch.stream().anyMatch(MemoryIngestStore.Job::explicit),refs);
            future.whenComplete((ok,error)->jobs.complete(batch,error==null && Boolean.TRUE.equals(ok),error==null?null:error.getMessage()));
        } catch(RuntimeException e) { jobs.complete(batch,false,e.getMessage()); }
    }
}
