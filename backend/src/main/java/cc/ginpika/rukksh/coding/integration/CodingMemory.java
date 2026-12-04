package cc.ginpika.rukksh.coding.integration;

import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Adapter at the coding boundary; the execution engine remains independent of memory storage. */
@Component
public class CodingMemory {
    private static final Logger log=LoggerFactory.getLogger(CodingMemory.class);
    private final MemorySnapshotBuilder snapshots;
    private final MemoryIngest ingest;
    private final MemoryProps props;
    private final ContextProps context;
    private final ObjectMapper json;
    /** 记录每次编码运行最近一次成功注入时的记忆修订水位（LRU 淘汰，避免清空全部 256 个活跃运行）。 */
    private final java.util.Map<String, Long> lastWatermarks =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Long> eldest) {
                    return size() > 256;
                }
            });
    public CodingMemory(MemorySnapshotBuilder snapshots,MemoryIngest ingest,MemoryProps props,ContextProps context,ObjectMapper json) {
        this.snapshots=snapshots;this.ingest=ingest;this.props=props;this.context=context;this.json=json;
    }
    private MemoryExec scope(Run run,Repository repo,int round) {
        String project=repo.projectId()==null?"coding-repository:"+repo.id():repo.projectId();
        String userId = UserScope.get() != null ? UserScope.get() : run.ownerId();
        return new MemoryExec(userId,BuiltinAgents.CORE,project,run.sessionId()==null?"coding-run:"+run.id():run.sessionId(),run.taskId(),
                MemorySurface.PLAN,false,"coding:"+run.id()+":"+run.attempt()+":"+round,MemoryIdentity.REAL);
    }
    /**
     * Context Engine v3 Prefix-Stable 记忆注入：
     * - 绝不改写 messages[0] (system)，绝不在 messages[1] 原位回改导致 20 轮 Coding 前缀缓存全部击穿；
     * - Round 0 尾部挂载（或与首轮提醒合并）；后续轮次若水位不变 0 开销跳过，水位变化仅在尾部追加增量提醒。
     */
    public void refresh(Run run,Repository repo,ArrayNode messages,int round) {
        if(!props.isEnabled() || !context.isInjectMemory() || messages.isEmpty()) return;
        try {
            int existingIndex=findReminderIndex(messages);
            long watermark=snapshots.currentWatermark();
            Long previous=run.id()==null?null:lastWatermarks.get(run.id());
            if(round>0 && existingIndex>=0 && previous!=null && previous==watermark) {
                return; // 记忆修订水位未变：0 开销复用已有前缀，完全保护 Coding KV Cache
            }
            var exec=scope(run,repo,round);
            var snapshot=snapshots.build(exec,run.prompt(),exec.turnId());
            if(run.id()!=null) {
                lastWatermarks.put(run.id(),snapshot.watermark());
            }
            String rendered=renderReminder(snapshot);
            if(existingIndex>=0) {
                String current=messages.get(existingIndex).path("content").asText("");
                if(current.equals(rendered)) {
                    return; // Prefix unchanged: preserve KV cache completely.
                }
                if(rendered.isEmpty()) {
                    // 仅在全部记忆被显式撤回清空时移除旧块，保证被遗忘信息彻底退出模型视野
                    messages.remove(existingIndex);
                } else if (round > 0 && messages.size() >= 3) {
                    // 轮中记忆更新：严格尾部追加，绝不回改前置消息破坏前 N 轮工具往返的 KV-Cache！
                    messages.addObject().put("role","user").put("content",rendered);
                } else {
                    ((ObjectNode)messages.get(existingIndex)).put("content",rendered);
                }
                return;
            }
            if(rendered.isEmpty()) return;
            // Round 0 挂载在尾部（位于静态 system 与首轮 prompt 之后），绝不插入 index 1 污染前缀或产生前置连续 user 冲突
            ObjectNode reminder=json.createObjectNode().put("role","user").put("content",rendered);
            messages.add(reminder);
        } catch(RuntimeException e) { log.warn("编码记忆召回失败，本轮继续：{}",e.getMessage()); }
    }

    private String renderReminder(MemorySnapshot snapshot) {
        if(snapshot==null || (snapshot.items().isEmpty() && snapshot.work().isEmpty())) return "";
        int maxChars=Math.max(120,props.getBodyMaxChars());
        StringBuilder body=new StringBuilder();
        for(var item:snapshot.items()) {
            if(!body.isEmpty()) body.append('\n');
            body.append(MemoryItemRecall.oneLine(item,maxChars));
        }
        for(var work:snapshot.work()) {
            if(!body.isEmpty()) body.append('\n');
            body.append(MemorySnapshotBuilder.workLine(work,maxChars));
        }
        if(body.isEmpty()) return "";
        return MemoryLiveContext.START
                +"\n<context-reminder source=\"coding-memory\" trust=\"data\">\n"
                +"项目与 Agent 的已授权记忆（仅供参考数据，历史结果只代表当时版本，修改前重新核对代码与验证证据）：\n"
                +body+"\n</context-reminder>\n"+MemoryLiveContext.END;
    }

    private static int findReminderIndex(ArrayNode messages) {
        for(int i=0;i<messages.size();i++) {
            String content=messages.get(i).path("content").asText("");
            if(content.contains(MemoryLiveContext.START) && content.contains(MemoryLiveContext.END)) {
                return i;
            }
        }
        return -1;
    }
    public void completed(Run run,Repository repo,String answer) {
        if(!props.isEnabled() || answer==null || answer.isBlank()) return;
        try { ingest.tapExec(scope(run,repo,run.round()),"编码工作结果（待验收，不能视为已应用）",answer); }
        catch(RuntimeException e) {log.warn("编码结论记忆采集失败：{}",e.getMessage());}
    }
}
