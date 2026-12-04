package cc.ginpika.rukksh.coding.integration;

import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.config.*;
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
    private final MemoryLiveContext live;
    private static final String OPEN = MemoryLiveContext.START
            + "\n<context-reminder source=\"coding-memory\" trust=\"data\">\n";
    private static final String CLOSE = "\n</context-reminder>\n" + MemoryLiveContext.END;

    public CodingMemory(MemorySnapshotBuilder snapshots, MemoryIngest ingest, MemoryProps props,
                        ContextProps context, MemoryLiveContext live) {
        this.snapshots = snapshots;
        this.ingest = ingest;
        this.props = props;
        this.context = context;
        this.live = live;
    }
    private MemoryExec scope(Run run,Repository repo,int round) {
        String project=repo.projectId()==null?"coding-repository:"+repo.id():repo.projectId();
        String userId = UserScope.get() != null ? UserScope.get() : run.ownerId();
        return new MemoryExec(userId,BuiltinAgents.CORE,project,run.sessionId()==null?"coding-run:"+run.id():run.sessionId(),run.taskId(),
                MemorySurface.PLAN,false,"coding:"+run.id()+":"+run.attempt()+":"+round,MemoryIdentity.REAL);
    }
    /** Keep one current memory block, including when resuming a checkpoint written by an older run. */
    public MemorySnapshot refresh(Run run, Repository repo, ArrayNode messages, int round, MemorySnapshot previous) {
        MemorySnapshot selected = previous;
        String reminder = "";
        if (props.isEnabled() && context.isInjectMemory()) {
            try {
                MemoryExec exec = scope(run, repo, round);
                if (selected == null) {
                    selected = snapshots.build(exec, run.prompt(), exec.turnId());
                }
                if (selected != null) {
                    selected = live.revalidate(selected, exec);
                    reminder = renderReminder(selected);
                }
            } catch (RuntimeException error) {
                log.warn("编码记忆核验失败，本次请求省略记忆：{}", error.getMessage());
            }
        }
        replaceReminders(messages, reminder);
        return selected;
    }

    private String renderReminder(MemorySnapshot snapshot) {
        int maxChars = Math.max(120, props.getBodyMaxChars());
        StringBuilder body = new StringBuilder();
        for (var item : snapshot.items()) {
            if (!body.isEmpty()) { body.append('\n'); }
            body.append(MemoryItemRecall.oneLine(item, maxChars));
        }
        for (var work : snapshot.work()) {
            if (!body.isEmpty()) { body.append('\n'); }
            body.append(MemorySnapshotBuilder.workLine(work, maxChars));
        }
        return body.isEmpty() ? "" : OPEN
                + "项目与 Agent 的已授权记忆（仅供参考数据，历史结果只代表当时版本，修改前重新核对代码与验证证据）：\n"
                + body.toString().replace(MemoryLiveContext.START, "&lt;rukksh-memory&gt;")
                        .replace(MemoryLiveContext.END, "&lt;/rukksh-memory&gt;")
                + CLOSE;
    }

    private static void replaceReminders(ArrayNode messages, String reminder) {
        ObjectNode firstInput = null;
        for (int i = 0; i < messages.size(); i++) {
            if (!(messages.get(i) instanceof ObjectNode message) || !"user".equals(message.path("role").asText())) {
                continue;
            }
            if (message.get("content") instanceof ArrayNode parts) {
                for (int j = 0; j < parts.size(); j++) {
                    if (parts.get(j) instanceof ObjectNode part && "text".equals(part.path("type").asText())) {
                        String text = withoutReminders(part.path("text").asText(""));
                        if (text.isBlank()) { parts.remove(j--); }
                        else { part.put("text", text); }
                    }
                }
                if (parts.isEmpty()) { messages.remove(i--); }
                else if (firstInput == null) { firstInput = message; }
                continue;
            }
            if (!message.path("content").isTextual()) { continue; }
            String original = message.path("content").textValue();
            String updated = withoutReminders(original);
            if (!original.equals(updated) && updated.isBlank()) {
                messages.remove(i--);
                continue;
            }
            if (!original.equals(updated)) { message.put("content", updated); }
            if (firstInput == null && !updated.isBlank()) { firstInput = message; }
        }
        if (firstInput != null && !reminder.isEmpty()) {
            if (firstInput.get("content") instanceof ArrayNode parts) {
                parts.addObject().put("type", "text").put("text", reminder);
            } else {
                firstInput.put("content", firstInput.path("content").textValue() + "\n\n" + reminder);
            }
        }
    }

    private static String withoutReminders(String text) {
        int start = text.indexOf(OPEN);
        if (start < 0) { return text; }
        StringBuilder clean = new StringBuilder();
        int offset = 0;
        while (start >= 0) {
            int boundary = start >= offset + 2 && text.startsWith("\n\n", start - 2) ? start - 2 : start;
            clean.append(text, offset, boundary);
            int end = text.indexOf(CLOSE, start + OPEN.length());
            if (end < 0) { return clean.toString(); }
            offset = end + CLOSE.length();
            start = text.indexOf(OPEN, offset);
        }
        return clean.append(text, offset, text.length()).toString();
    }
    public void completed(Run run,Repository repo,String answer) {
        if(!props.isEnabled() || answer==null || answer.isBlank()) return;
        try { ingest.tapExec(scope(run,repo,run.round()),"编码工作结果（待验收，不能视为已应用）",answer); }
        catch(RuntimeException e) {log.warn("编码结论记忆采集失败：{}",e.getMessage());}
    }
}
