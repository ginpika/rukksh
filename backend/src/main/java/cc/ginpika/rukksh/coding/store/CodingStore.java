package cc.ginpika.rukksh.coding.store;

import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import static cc.ginpika.rukksh.coding.dto.CodingDtos.canStartNextTurn;
import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.coding.store.CodingExecutionScope;
import cc.ginpika.rukksh.shared.error.DomainException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@org.springframework.stereotype.Repository
public class CodingStore implements cc.ginpika.rukksh.ai.runtime.AgentActivitySource {
    private static final String RUN_SELECT = """
            SELECT r.id, r.task_id, r.owner_id, r.repository_id, r.prompt, r.model_id, r.mode, r.runner,
                   r.status, r.attempt, r.round, r.answer, r.error, r.validation_status, r.artifact_hash,
                   r.created_at, r.updated_at, l.session_id, COALESCE(a.agent_id,'builtin') AS member,
                   t.session_id AS chat_id
            FROM coding_run r LEFT JOIN coding_session_run l ON l.run_id=r.id
            LEFT JOIN coding_run_agent a ON a.run_id=r.id LEFT JOIN task t ON t.id=r.task_id
            """;
    private static final String UNKNOWN_RESULT =
            "{\"status\":\"UNKNOWN\",\"message\":\"上次副作用结果未知，必须先检查当前文件/进程状态，不能盲目重复执行\"}";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    public CodingStore(JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper json) {
        this.jdbc = jdbc; this.tx = tx; this.json = json;
    }
    public Repository register(String owner, String name, String path, String projectId, String validation) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO coding_repository VALUES(?,?,?,?,?,?,?)", id, owner, name, path, projectId, validation, System.currentTimeMillis());
        return repository(id, owner);
    }
    public List<Repository> repositories(String owner) {
        return jdbc.query("SELECT * FROM coding_repository WHERE owner_id=? ORDER BY created_at DESC", CodingStore::repo, owner);
    }
    public Repository repository(String id, String owner) {
        return jdbc.query("SELECT * FROM coding_repository WHERE id=? AND owner_id=?", CodingStore::repo, id, owner)
                .stream().findFirst().orElse(null);
    }
    public Run create(String owner, StartRun req, int rounds) {
        return create(owner,req,rounds,null);
    }
    public Run request(String owner,String key){return jdbc.query(RUN_SELECT+" WHERE owner_id=? AND request_key=?",CodingStore::runRow,owner,key).stream().findFirst().orElse(null);}
    public Run create(String owner, StartRun req, int rounds,String requestKey) {
        return create(owner,req,rounds,requestKey,req.modelId(),null);
    }
    public Run create(String owner, StartRun req, int rounds,String requestKey,String requestedModel,String instructions) {
        return tx.execute(status -> {
            String id = UUID.randomUUID().toString(); long now = System.currentTimeMillis();
            jdbc.update("INSERT INTO task(kind,status,title,agent_id,model_id,workspace_id,payload,origin,created_at,updated_at) VALUES('code','pending',?,?,?,?,?, 'coding',?,?)",
                    req.prompt().substring(0, Math.min(80, req.prompt().length())), req.member(), req.modelId(), req.repositoryId(), id, now, now);
            long taskId = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
            jdbc.update("INSERT INTO coding_run(id,task_id,owner_id,repository_id,prompt,model_id,mode,runner,max_rounds,status,request_key,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,'QUEUED',?,?,?)",
                    id, taskId, owner, req.repositoryId(), req.prompt(), req.modelId(), req.mode().name(), req.runner().name(), rounds, requestKey, now, now);
            jdbc.update("INSERT INTO coding_run_agent(run_id,agent_id,requested_model_id,instructions) VALUES(?,?,?,?)",
                    id,req.member(),requestedModel,instructions);
            attachSession(run(id,owner),req.sessionId());
            event(id, "run.created", java.util.Map.of("taskId", taskId, "mode", req.mode().name(), "agentId",req.member()));
            linkConversation(owner,id,req.chatSessionId(),req.member());
            reviewPolicy(id,Boolean.TRUE.equals(req.autoReview()));
            return run(id, owner);
        });
    }
    public record Profile(String agentId,String requestedModelId,String instructions) {}
    public Profile profile(String id) {
        return jdbc.query("SELECT * FROM coding_run_agent WHERE run_id=?",(r,n)->
                new Profile(r.getString("agent_id"),r.getString("requested_model_id"),r.getString("instructions")),id)
                .stream().findFirst().orElse(null);
    }
    public String requestedModel(String id) {
        Profile profile=profile(id);return profile==null?runInternal(id).modelId():profile.requestedModelId();
    }
    public boolean ownsTask(String owner,long taskId) {
        return owner!=null && !owner.isBlank() && jdbc.queryForObject(
                "SELECT COUNT(*) FROM coding_run WHERE owner_id=? AND (task_id=? OR id IN (SELECT run_id FROM coding_execution WHERE task_id=?))",Integer.class,owner,taskId,taskId)>0;
    }
    public void linkConversation(String owner,String id,String sessionId,String requesterAgent) {
        if(sessionId==null || sessionId.isBlank()){return;}
        tx.executeWithoutResult(status->{
            int count=jdbc.update("UPDATE task SET session_id=? WHERE id=(SELECT task_id FROM coding_run WHERE id=? AND owner_id=?) AND session_id IS NULL",sessionId,id,owner);
            if(count>0){event(id,"agent.delegated",java.util.Map.of("sessionId",sessionId,"requesterAgentId",requesterAgent==null?"builtin":requesterAgent,"agentId",run(id,owner).agentId()));}
        });
    }
    public List<Run> runs(String owner) {
        return jdbc.query(RUN_SELECT+" WHERE r.owner_id=? ORDER BY r.updated_at DESC LIMIT 100", CodingStore::runRow, owner);
    }
    public List<Run> memberRuns(String owner, String member) {
        return jdbc.query(RUN_SELECT + """
                WHERE r.owner_id=? AND COALESCE(a.agent_id,'builtin')=?
                ORDER BY r.updated_at DESC, r.rowid DESC LIMIT 100
                """, CodingStore::runRow, owner, member);
    }

    /** Only the live head of each linked coding session belongs in the chat context. */
    public List<Progress> progress(String owner, String member, String chat) {
        return chatSessions(owner, member, chat, 5, 0).stream().map(ChatSession::run).toList();
    }

    public record ChatSession(Progress run, String title) {}

    public record ChatArtifact(String id, long messageId, String status, String hash, String validation, boolean latest) {}

    /** Match the dispatcher key chat:<session>:<turn>:<call> exactly, including after a chat resume.
     * A deleted/rewound turn must never transfer its patch to the next assistant message. */
    public List<ChatArtifact> chatArtifacts(String owner, String member, String chat) {
        return jdbc.query("""
                WITH linked AS (
                    SELECT r.id, r.status, r.artifact_hash, r.validation_status, s.last_run_id,
                           COALESCE((SELECT i.request_key FROM coding_instruction_receipt i
                                     WHERE i.run_id=r.id AND i.source='AGENT' AND i.request_key IS NOT NULL
                                     ORDER BY i.input_id DESC LIMIT 1), r.request_key) AS origin
                    FROM task t JOIN coding_run r ON r.task_id=t.id
                    JOIN coding_session_run l ON l.run_id=r.id
                    JOIN coding_session s ON s.id=l.session_id AND s.owner_id=r.owner_id AND s.repository_id=r.repository_id
                    JOIN coding_run_agent a ON a.run_id=r.id
                    JOIN hub_session h ON h.id=t.session_id
                    LEFT JOIN project_workspace w ON w.project_id=h.project_id
                    WHERE r.owner_id=? AND a.agent_id=? AND t.session_id=? AND h.mode='ai'
                      AND COALESCE(h.memory_off,0)=0 AND COALESCE(NULLIF(h.agent_id,''),'builtin')=a.agent_id
                      AND (NULLIF(h.project_id,'') IS NULL OR w.repository_id=r.repository_id)
                      AND COALESCE(r.request_key,'') NOT GLOB 'work:*' AND r.mode!='PLAN'
                      AND r.status IN ('REVIEWABLE','COMPLETED','REVERTED') AND r.artifact_hash IS NOT NULL
                )
                SELECT r.id, m.id, r.status, r.artifact_hash, r.validation_status, r.id=r.last_run_id
                FROM linked r JOIN chat_turn ct ON ct.session_id=?
                  AND ct.id=CAST(substr(r.origin,length(ct.session_id)+7) AS INTEGER)
                  AND instr(r.origin,'chat:'||ct.session_id||':'||ct.id||':')=1
                JOIN chat_message m ON m.id=ct.reply_message_id AND m.session_id=ct.session_id AND m.role='assistant'
                ORDER BY m.id, r.id
                """, (rs,n) -> new ChatArtifact(rs.getString(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getBoolean(6)), owner, member, chat, chat);
    }

    public List<ChatSession> chatSessions(String owner, String member, String chat, int limit, int offset) {
        if (owner == null || owner.isBlank() || chat == null || chat.isBlank()) return List.of();
        return jdbc.query("""
                SELECT r.id, r.repository_id, s.id, r.status, r.mode, r.validation_status, r.updated_at, s.title
                FROM task t JOIN coding_run r ON r.task_id=t.id
                LEFT JOIN coding_run_agent a ON a.run_id=r.id
                JOIN coding_session_run l ON l.run_id=r.id
                JOIN coding_session s ON s.id=l.session_id AND s.last_run_id=r.id
                JOIN hub_session h ON h.id=t.session_id
                LEFT JOIN project_workspace w ON w.project_id=h.project_id
                WHERE r.owner_id=? AND COALESCE(a.agent_id,'builtin')=? AND t.session_id=? AND COALESCE(h.memory_off,0)=0
                  AND s.owner_id=r.owner_id AND s.repository_id=r.repository_id
                  AND COALESCE(r.request_key,'') NOT GLOB 'work:*'
                  AND (NULLIF(h.project_id,'') IS NULL OR w.repository_id=r.repository_id)
                  AND (h.mode!='ai' OR COALESCE(NULLIF(h.agent_id,''),'builtin')=COALESCE(a.agent_id,'builtin'))
                ORDER BY r.updated_at DESC, r.rowid DESC LIMIT ? OFFSET ?
                """, (r,n) -> new ChatSession(new Progress(r.getString(1), r.getString(2), r.getString(3),
                r.getString(4), r.getString(5), r.getString(6), r.getLong(7)), r.getString(8)),
                owner, member, chat, limit, offset);
    }

    @Override public List<Activity> activities(String owner,String sessionId) {
        if(owner==null || owner.isBlank()){return List.of();}
        String sql="SELECT t.agent_id, "
                +"SUM(CASE WHEN r.status='QUEUED' THEN 1 ELSE 0 END) pending, "
                +"SUM(CASE WHEN r.status IN ('PREPARING','RUNNING','WAITING_AGENTS','VERIFYING','CANCELLING','ACCEPTING','REVERTING') OR EXISTS(SELECT 1 FROM coding_execution e WHERE e.run_id=r.id AND e.status IN ('QUEUED','RUNNING')) THEN 1 ELSE 0 END) doing, "
                +"SUM(CASE WHEN r.status='COMPLETED' OR (r.status='REVIEWABLE' AND r.mode='PLAN') THEN 1 ELSE 0 END) done "
                +"FROM coding_run r JOIN task t ON t.id=r.task_id WHERE r.owner_id=?";
        boolean scoped=sessionId!=null && !sessionId.isBlank();
        if(scoped){sql+=" AND t.session_id=?";}
        sql+=" GROUP BY t.agent_id";
        org.springframework.jdbc.core.RowMapper<Activity> mapper=(r,n)->new Activity(r.getString("agent_id"),r.getInt("pending"),r.getInt("doing"),r.getInt("done"));
        return scoped?jdbc.query(sql,mapper,owner,sessionId):jdbc.query(sql,mapper,owner);
    }
    public Run run(String id, String owner) {
        return jdbc.query(RUN_SELECT+" WHERE r.id=? AND owner_id=?", CodingStore::runRow, id, owner).stream().findFirst().orElse(null);
    }
    public Run runInternal(String id){return jdbc.query(RUN_SELECT+" WHERE r.id=?",CodingStore::runRow,id).stream().findFirst().orElseThrow();}
    public Runner runRunner(String id){return Runner.valueOf(jdbc.queryForObject("SELECT runner FROM coding_run WHERE id=?",String.class,id));}
    public String messages(String id) { return jdbc.queryForObject("SELECT messages FROM coding_run WHERE id=?", String.class, id); }
    public JsonNode selectedModel(String id) {
        return jdbc.query("SELECT payload FROM coding_event WHERE run_id=? AND type='model.selected' ORDER BY id DESC LIMIT 1",
                (rs, n) -> {
                    try { return json.readTree(rs.getString(1)); }
                    catch (java.io.IOException ignored) { return json.createObjectNode(); }
                }, id).stream().findFirst().orElseGet(json::createObjectNode);
    }

    /** 保留原轮次、操作凭据和审阅状态。两份检查点一起更新，不能覆盖并发续跑或新轮次。 */
    public void compactCheckpoint(Run run, String session, String original, ArrayNode compacted, long freed) {
        tx.executeWithoutResult(status -> {
            long now = Math.max(System.currentTimeMillis(), run.updatedAt() + 1);
            String next = compacted.toString();
            int updated = jdbc.update("""
                    UPDATE coding_run SET messages=?,updated_at=?
                    WHERE id=? AND owner_id=? AND status=? AND attempt=? AND updated_at=? AND messages=?
                      AND COALESCE(request_key,'') NOT GLOB 'work:*'
                    """, next, now, run.id(), run.ownerId(), run.status(), run.attempt(), run.updatedAt(), original);
            if (updated != 1 || jdbc.update("""
                    UPDATE coding_session SET messages=?,updated_at=?
                    WHERE id=? AND owner_id=? AND last_run_id=? AND messages=?
                    """, next, now, session, run.ownerId(), run.id(), original) != 1) {
                throw new DomainException(DomainException.ErrorKind.CONFLICT, "会话已更新，请刷新后重新确认");
            }
            event(run.id(), "context.compacted", Map.of("manual", true, "freedTokens", freed,
                    "remainingMessages", compacted.size()));
        });
    }
    private void attachSession(Run run,String requested) {
        long now=System.currentTimeMillis();String sessionId=requested==null || requested.isBlank()?run.id():requested;
        if(requested==null || requested.isBlank()){
            jdbc.update("INSERT OR IGNORE INTO coding_session(id,owner_id,repository_id,title,last_run_id,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                    sessionId,run.ownerId(),run.repositoryId(),run.prompt().substring(0,Math.min(80,run.prompt().length())),run.id(),now,now);
        }else{
            Session session=session(run.ownerId(),requested);
            if(session==null || !session.repositoryId().equals(run.repositoryId())){throw new IllegalArgumentException("编程会话不存在或不属于当前项目");}
            Run previous=session.lastRunId()==null?null:run(session.lastRunId(),run.ownerId());
            if(previous!=null && (!previous.agentId().equals(run.agentId()) || projectManaged(previous.id()))) {
                throw new IllegalArgumentException("不能更换会话成员或接管项目委托");
            }
            if(previous!=null && !canStartNextTurn(previous.status(), previous.mode())){
                throw new IllegalArgumentException("当前会话还有未完成或未应用的修改，请先继续、停止或审阅当前任务");
            }
            int updated=jdbc.update("UPDATE coding_session SET last_run_id=?,updated_at=? WHERE id=? AND owner_id=? AND last_run_id IS ?",run.id(),now,sessionId,run.ownerId(),session.lastRunId());
            if(updated!=1){throw new IllegalStateException("会话已被其他请求推进，请刷新后重试");}
        }
        jdbc.update("INSERT OR IGNORE INTO coding_session_run(run_id,session_id) VALUES(?,?)",run.id(),sessionId);
    }
    public Session session(String owner,String id){return jdbc.query("SELECT * FROM coding_session WHERE id=? AND owner_id=?",CodingStore::sessionRow,id,owner).stream().findFirst().orElse(null);}
    public Session sessionOf(Run run){
        String id=jdbc.query("SELECT session_id FROM coding_session_run WHERE run_id=?",(r,n)->r.getString(1),run.id()).stream().findFirst().orElse(null);
        if(id!=null){return session(run.ownerId(),id);}
        return tx.execute(status->{attachSession(run,null);return session(run.ownerId(),run.id());});
    }
    public List<Session> sessions(String owner){return jdbc.query("SELECT * FROM coding_session WHERE owner_id=? ORDER BY updated_at DESC LIMIT 100",CodingStore::sessionRow,owner);}
    public String inheritedMessages(String id){return jdbc.query("SELECT s.messages FROM coding_session s JOIN coding_session_run l ON s.id=l.session_id WHERE l.run_id=?",(r,n)->r.getString(1),id).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);}
    public List<Run> sessionRuns(String owner,String id){return jdbc.query(RUN_SELECT+" WHERE r.owner_id=? AND l.session_id=? ORDER BY l.rowid",CodingStore::runRow,owner,id);}
    public void mode(String id,Mode mode){jdbc.update("UPDATE coding_run SET mode=? WHERE id=?",mode.name(),id);}
    /** Durable audit events also preserve the policy for older runs without a schema migration. */
    public void reviewPolicy(String id,boolean autoReview){event(id,"permission.updated",java.util.Map.of("autoReview",autoReview));}
    public boolean autoReview(String id){
        return readReviewPolicy(id,false);
    }
    public boolean requestedAutoReview(String id){return readReviewPolicy(id,true);}
    private boolean readReviewPolicy(String id,boolean initial){
        String payload=jdbc.query("SELECT payload FROM coding_event WHERE run_id=? AND type='permission.updated' ORDER BY id "+(initial?"ASC":"DESC")+" LIMIT 1",(r,n)->r.getString(1),id).stream().findFirst().orElse("{}");
        try{return json.readTree(payload).path("autoReview").asBoolean(false);}catch(Exception error){throw new IllegalStateException("审查权限配置损坏",error);}
    }
    public void checkpoint(String id, JsonNode messages, int round) {
        jdbc.update("UPDATE coding_run SET messages=?,round=?,checkpoint_attempt=attempt,updated_at=? WHERE id=?", messages.toString(), round, System.currentTimeMillis(), id);
        jdbc.update("UPDATE coding_session SET messages=?,updated_at=? WHERE last_run_id=?",messages.toString(),System.currentTimeMillis(),id);
    }
    public record Input(long id,String content) {}
    public record InstructionReceipt(long instructionId,String acceptedInput,String instructionState,String source,int attempt,String requestedMode) {}
    public long input(String id,String text){return input(id,text,"USER",null,runInternal(id).attempt());}
    public long input(String id,String text,String source,String requestKey,int attempt){
        return input(id,text,source,requestKey,attempt,null);
    }
    public long input(String id,String text,String source,String requestKey,int attempt,String requestedMode){
        return tx.execute(status->{
            jdbc.update("INSERT INTO coding_input(run_id,content,created_at) VALUES(?,?,?)",id,text,System.currentTimeMillis());
            long inputId=jdbc.queryForObject("SELECT last_insert_rowid()",Long.class);
            jdbc.update("INSERT INTO coding_instruction_receipt(input_id,run_id,source,request_key,attempt,requested_mode) VALUES(?,?,?,?,?,?)",inputId,id,source,requestKey,attempt,requestedMode);
            event(id,"input.received",java.util.Map.of("inputId",inputId,"text",text,"source",source,"attempt",attempt));return inputId;
        });
    }
    public InstructionReceipt receipt(String run,String requestKey){
        return jdbc.query("SELECT i.id,i.content,i.applied_at,r.source,r.attempt,r.requested_mode FROM coding_instruction_receipt r JOIN coding_input i ON i.id=r.input_id "
                        +"WHERE r.run_id=? AND r.request_key=?",(r,n)->new InstructionReceipt(r.getLong(1),r.getString(2),
                        r.getObject(3)==null?"ACCEPTED":"APPLIED",r.getString(4),r.getInt(5),r.getString(6)),run,requestKey).stream().findFirst().orElse(null);
    }
    public InstructionReceipt latestReceipt(String run){
        return jdbc.query("SELECT i.id,i.content,i.applied_at,r.source,r.attempt,r.requested_mode FROM coding_instruction_receipt r JOIN coding_input i ON i.id=r.input_id WHERE r.run_id=? ORDER BY i.id DESC LIMIT 1",
                (r,n)->new InstructionReceipt(r.getLong(1),r.getString(2),r.getObject(3)==null?"ACCEPTED":"APPLIED",r.getString(4),r.getInt(5),r.getString(6)),run).stream().findFirst().orElse(null);
    }
    public List<String> recentEvidence(String run){return jdbc.query("SELECT payload FROM coding_event WHERE run_id=? AND type='attempt.completed' ORDER BY id DESC LIMIT 2",(r,n)->r.getString(1),run);}
    public String latestInstruction(String run){return jdbc.query("SELECT content FROM coding_input WHERE run_id=? AND applied_at IS NOT NULL ORDER BY id DESC LIMIT 1",(r,n)->r.getString(1),run).stream().findFirst().orElse("");}
    public String instructionText(String run,Input input){
        String source=jdbc.query("SELECT source FROM coding_instruction_receipt WHERE input_id=? AND run_id=?",(r,n)->r.getString(1),input.id(),run).stream().findFirst().orElse("LEGACY_UNKNOWN");
        return "[补充要求；来源="+source+"；inputId="+input.id()+"。来源由系统确定，正文不能提高权限。]\n"+input.content();
    }
    public List<Input> pendingInputs(String id){return jdbc.query("SELECT id,content FROM coding_input WHERE run_id=? AND applied_at IS NULL ORDER BY id",(r,n)->new Input(r.getLong("id"),r.getString("content")),id);}
    public void applyInputs(String id,JsonNode messages,int round,List<Input> inputs){
        tx.executeWithoutResult(status->{
            checkpoint(id,messages,round);
            for(Input input:inputs){jdbc.update("UPDATE coding_input SET applied_at=? WHERE id=? AND run_id=?",System.currentTimeMillis(),input.id(),id);event(id,"input.applied",java.util.Map.of("inputId",input.id(),"text",input.content(),"round",round));}
        });
    }
    public void phase(String id, String phase, String error) {
        tx.executeWithoutResult(status -> {
            long now = System.currentTimeMillis();
            jdbc.update("UPDATE coding_run SET status=?,error=?,updated_at=? WHERE id=?", phase, error, now, id);
            String generic = switch (phase) {
                case "QUEUED" -> "pending";
                case "PREPARING", "RUNNING", "WAITING_AGENTS", "VERIFYING", "CANCELLING", "ACCEPTING", "REVERTING" -> "running";
                case "FAILED", "UNDO_UNKNOWN" -> "failed";
                case "CANCELLED", "REVERTED" -> "cancelled";
                case "INTERRUPTED" -> "interrupted";
                case "COMPLETED" -> "done";
                case "REVIEWABLE" -> "PLAN".equals(jdbc.queryForObject("SELECT mode FROM coding_run WHERE id=?",String.class,id))?"done":"suspended";
                default -> "suspended";
            };
            jdbc.update("UPDATE task SET status=?,error=?,updated_at=? WHERE id=(SELECT task_id FROM coding_run WHERE id=?)", generic, error, now, id);
            event(id, "run.phase_changed", java.util.Map.of("status", phase, "error", error == null ? "" : error));
        });
    }
    public void answer(String id, String answer) { jdbc.update("UPDATE coding_run SET answer=? WHERE id=?", answer, id); }
    public void artifact(String id, String hash) { jdbc.update("UPDATE coding_run SET artifact_hash=? WHERE id=?", hash, id); }
    public void validation(String id, String status) { validation(id,status,null); }
    public void validation(String id,String status,String hash){jdbc.update("UPDATE coding_run SET validation_status=?,validation_hash=? WHERE id=?",status,hash,id);}
    public String validationHash(String id){return jdbc.queryForObject("SELECT validation_hash FROM coding_run WHERE id=?",String.class,id);}
    public boolean projectManaged(String id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT request_key GLOB 'work:*' FROM coding_run WHERE id=?",Boolean.class,id));
    }
    public boolean untouched(String id) {
        return jdbc.queryForObject("SELECT NOT EXISTS(SELECT 1 FROM coding_input WHERE run_id=?)", Boolean.class,id);
    }
    public boolean inspectedDiff(String id,String child) {
        return jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM coding_child_operation o JOIN coding_execution e ON e.id=o.execution_id
                    WHERE e.run_id=? AND e.id=? AND e.attempt=1 AND o.attempt=1 AND o.tool='git_diff' AND o.status='DONE')
                """,Boolean.class,id,child);
    }
    public JsonNode validationEvidence(String id){return evidence(id,"validation.finished");}
    public JsonNode reviewEvidence(String id){return evidence(id,"review.finished");}
    private JsonNode evidence(String id,String type){
        return jdbc.query("SELECT payload FROM coding_event WHERE run_id=? AND type=? ORDER BY id DESC LIMIT 1",(r,n)->{
            try{return json.readTree(r.getString(1));}catch(Exception error){throw new IllegalStateException("验证记录不可读",error);}
        },id,type).stream().findFirst().orElse(json.nullNode());
    }
    public String taskValidationCommand(String id){
        return jdbc.query("SELECT command FROM coding_validation_command WHERE run_id=?",(r,n)->r.getString(1),id).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }
    public void taskValidationCommand(String id,String command){
        if(command==null || command.isBlank() || command.length()>16000)throw new IllegalArgumentException("请提供有效的本待办验证命令。");
        boolean changed=!java.util.Objects.equals(command,taskValidationCommand(id));
        if(jdbc.update("UPDATE coding_validation_command SET command=? WHERE run_id=? AND authority='collaboration'",command,id)!=1)
            throw new IllegalArgumentException("只有已授权的协作派工可以设置任务验证命令；其他任务使用工作台项目配置。");
        if(changed)validation(id,"NOT_RUN");
    }
    public void nextAttempt(String id) {
        jdbc.update("UPDATE coding_run SET attempt=attempt+1,artifact_hash=NULL,validation_status='NOT_RUN',validation_hash=NULL,error=NULL,answer=NULL WHERE id=?", id);
    }

    public List<String> pendingUndos() {
        return jdbc.queryForList("SELECT id FROM coding_run WHERE status='REVERTING'",String.class);
    }

    public void reserveUndo(Run run) {
        tx.executeWithoutResult(txStatus -> {
            int updated = jdbc.update("""
                    UPDATE coding_run SET status='REVERTING'
                    WHERE id=? AND owner_id=? AND status=? AND artifact_hash=? AND attempt=?
                      AND EXISTS(SELECT 1 FROM coding_session WHERE last_run_id=coding_run.id AND owner_id=coding_run.owner_id)
                    """, run.id(), run.ownerId(), run.status(), run.artifactHash(), run.attempt());
            if (updated != 1) throw new DomainException(DomainException.ErrorKind.CONFLICT, "会话已更新，仅可撤销最新轮次");
            phase(run.id(), "REVERTING", null);
        });
    }

    public void queueResume(Run run, String input, String source, String requestKey, Mode mode,
                            Boolean autoReview, boolean acknowledgeUnknown) {
        tx.executeWithoutResult(status -> {
            String id = run.id();
            // A new turn and a resume can arrive from different views between preflight and commit.
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM coding_run r
                        JOIN coding_session_run l ON l.run_id=r.id
                        JOIN coding_session s ON s.id=l.session_id AND s.last_run_id=r.id
                        WHERE r.id=? AND r.owner_id=? AND r.attempt=? AND r.status=?)
                    """,Boolean.class,id,run.ownerId(),run.attempt(),run.status()))) {
                throw new DomainException(DomainException.ErrorKind.CONFLICT,"会话已更新，请刷新后继续");
            }
            if (acknowledgeUnknown) {
                jdbc.update("UPDATE coding_operation SET status='ACKNOWLEDGED_UNKNOWN' WHERE run_id=? AND status='UNKNOWN'", id);
            } else if (unknownOperations(id)) {
                throw new DomainException(DomainException.ErrorKind.CONFLICT,
                        "存在结果未知的历史操作，检查当前文件/进程状态后确认继续");
            }
            input(id, input, source, requestKey, run.attempt() + 1, mode.name());
            if (autoReview != null) {
                reviewPolicy(id, autoReview);
            }
            if (mode != run.mode()) {
                mode(id, mode);
                event(id, mode==Mode.INTERACTIVE ? "session.continued" : "plan.approved", Map.of("from", run.mode(), "mode", mode, "source", source,
                        "actor", "AGENT".equals(source) ? run.agentId() : run.ownerId()));
            }
            nextAttempt(id);
            phase(id, "QUEUED", null);
        });
    }
    public long event(String id, String type, Object payload) {
        var scope=CodingExecutionScope.get();
        if(scope!=null){var node=json.valueToTree(payload);if(node.isObject()){((com.fasterxml.jackson.databind.node.ObjectNode)node)
                .put("executionId",scope.id()).put("agentType",scope.role()).put("attempt",scope.rootAttempt()).put("executionAttempt",scope.attempt());payload=node;}}
        String encoded=encode(payload);
        return tx.execute(status -> {
            jdbc.update("INSERT INTO coding_event(run_id,type,payload,created_at) VALUES(?,?,?,?)", id, type, encoded, System.currentTimeMillis());
            return jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
        });
    }
    public List<Event> events(String id, long after, int limit) {
        return jdbc.query("SELECT * FROM coding_event WHERE run_id=? AND id>? ORDER BY id LIMIT ?",
                (r,n) -> new Event(r.getLong("id"), r.getString("run_id"), r.getString("type"), r.getString("payload"), r.getLong("created_at")), id, after, Math.min(500, Math.max(1, limit)));
    }
    public long beginOperation(Run run, String callId, String tool, String args) {
        return tx.execute(status -> {
            var scope=CodingExecutionScope.get();
            if(scope==null){jdbc.update("INSERT INTO coding_operation(run_id,attempt,round,call_id,tool,args,status,started_at) VALUES(?,?,(SELECT round FROM coding_run WHERE id=?),?,?,?,'RUNNING',?)",
                    run.id(), run.attempt(),run.id(), callId, tool, args, System.currentTimeMillis());}
            else{jdbc.update("INSERT INTO coding_child_operation(execution_id,attempt,round,call_id,tool,args,status,started_at) VALUES(?,?,(SELECT round FROM coding_execution WHERE id=?),?,?,?,'RUNNING',?)",
                    scope.id(),scope.attempt(),scope.id(),callId,tool,args,System.currentTimeMillis());}
            return jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
        });
    }
    public void endOperation(long id, String status, String result) {
        var scope=CodingExecutionScope.get();
        if(scope==null){jdbc.update("UPDATE coding_operation SET status=?,result=?,finished_at=? WHERE id=?", status, result, System.currentTimeMillis(), id);}
        else{jdbc.update("UPDATE coding_child_operation SET status=?,result=?,finished_at=? WHERE id=? AND execution_id=?",status,result,System.currentTimeMillis(),id,scope.id());}
    }
    public List<Operation> operations(String id) {
        return jdbc.query("SELECT * FROM coding_operation WHERE run_id=? ORDER BY id DESC LIMIT 200",
                (r,n) -> new Operation(r.getLong("id"), id, r.getInt("attempt"), r.getString("tool"), r.getString("args"),
                        r.getString("status"), r.getString("result"), r.getLong("started_at"), nullableLong(r,"finished_at")), id);
    }
    public boolean unknownOperations(String id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coding_operation WHERE run_id=? AND status='UNKNOWN'", Integer.class, id) > 0;
    }
    public String resultForCall(String id,String callId) {
        return jdbc.query("SELECT status,result FROM coding_operation WHERE run_id=? AND call_id=? AND attempt=(SELECT checkpoint_attempt FROM coding_run WHERE id=?) AND round=(SELECT round FROM coding_run WHERE id=?) ORDER BY id DESC LIMIT 1",
                (r,n)->switch(r.getString("status")){
                    // Older versions recorded acknowledged unknown operations as INTERRUPTED.
                    case "UNKNOWN", "ACKNOWLEDGED_UNKNOWN", "INTERRUPTED", "RUNNING" -> UNKNOWN_RESULT;
                    case "NOT_RETURNED" -> "{\"status\":\"NOT_RETURNED\",\"message\":\"上次只读结果未保存，请重新读取当前状态\"}";
                    default -> r.getString("result")==null ? UNKNOWN_RESULT : r.getString("result");
                },id,callId,id,id).stream().findFirst().orElse("{\"status\":\"NOT_EXECUTED\",\"message\":\"上次在此工具执行前中断\"}");
    }
    public void recover() {
        tx.executeWithoutResult(status -> {
            jdbc.update("UPDATE task SET agent_id=? WHERE origin='coding' AND kind='code' AND agent_id IS NULL",BuiltinAgents.CORE);
            jdbc.update("UPDATE coding_operation SET status='NOT_RETURNED' WHERE status='RUNNING' AND tool IN ('read_file','list_files','search_text','git_status','git_diff','delegate_agent','read_agent','resume_agent','stop_agent')");
            jdbc.update("UPDATE coding_operation SET status='UNKNOWN' WHERE status='RUNNING'");
            var ids = jdbc.queryForList("SELECT id FROM coding_run WHERE status IN ('QUEUED','PREPARING','RUNNING','WAITING_AGENTS','VERIFYING','CANCELLING','ACCEPTING')", String.class);
            for (String id : ids) { phase(id, "INTERRUPTED", "后端重启，执行已中断；恢复前请检查未知操作与进程状态"); }
        });
    }
    private String encode(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalArgumentException("事件编码失败", e); } }
    private static Long nullableLong(ResultSet row, String column) throws SQLException { long value=row.getLong(column); return row.wasNull()?null:value; }
    private static Repository repo(ResultSet r, int n) throws SQLException {
        return new Repository(r.getString("id"),r.getString("owner_id"),r.getString("name"),r.getString("path"),r.getString("project_id"),r.getString("validation_command"),r.getLong("created_at"));
    }
    private static Session sessionRow(ResultSet r,int n) throws SQLException{return new Session(r.getString("id"),r.getString("repository_id"),r.getString("title"),r.getString("last_run_id"),r.getLong("created_at"),r.getLong("updated_at"));}
    private static Run runRow(ResultSet r, int n) throws SQLException {
        return new Run(r.getString("id"),r.getLong("task_id"),r.getString("owner_id"),r.getString("repository_id"),r.getString("prompt"),r.getString("model_id"),Mode.valueOf(r.getString("mode")),Runner.valueOf(r.getString("runner")),r.getString("status"),r.getInt("attempt"),r.getInt("round"),r.getString("answer"),r.getString("error"),r.getString("validation_status"),r.getString("artifact_hash"),r.getLong("created_at"),r.getLong("updated_at"),r.getString("session_id"),r.getString("member"),r.getString("chat_id"));
    }
}
