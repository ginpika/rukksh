package cc.ginpika.rukksh.project;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.shared.error.DomainException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Single-user hub. All paths (including lookup by ID and pinned evidence) share the same SQL scope. */
@Service
public class ConversationHistory {
    private final JdbcTemplate jdbc;
    private final MemoryProps props;
    private static final int PAGE = 10;
    public static final int MAX_PINS = 6;
    public record Session(String id, String title, String agentId, String projectId, boolean narrative) {}
    public record Hit(String sourceId, String title, boolean narrative, long messageId, String role, long createdAt,
                      String content, int offset, int totalChars, boolean pinned, long visitedAt) {
        @com.fasterxml.jackson.annotation.JsonProperty("nextOffset")
        public Integer nextOffset() {
            int next = offset + content.codePointCount(0, content.length());
            return next < totalChars ? next : null;
        }
    }
    public record Page(List<Hit> messages, Long nextBeforeId) {}
    public record State(boolean enabled, boolean included, boolean available, List<Session> grants, List<Hit> visits) {}
    public record Grant(String sourceId, String agentId, String projectId, String targetAgentId, String targetProjectId) {}

    public ConversationHistory(JdbcTemplate jdbc, MemoryProps props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    private static final String SESSIONS = """
            SELECT s.id,coalesce(s.title,'未命名对话') title,coalesce(nullif(s.agent_id,''),'builtin') agent,
                   s.project_id,coalesce(p.narrative,0) narrative,s.active_scene_id
            FROM hub_session s LEFT JOIN project p ON p.id=s.project_id
            WHERE s.mode='ai' AND coalesce(s.memory_off,0)=0
              AND (s.project_id IS NULL OR p.status='active')
              AND NOT EXISTS (SELECT 1 FROM conversation_history_block b WHERE b.session_id IN ('*',s.id))
            """;
    private static final String SOURCES = """
            WITH eligible AS (
            """ + SESSIONS + """
            ), sources AS (
              SELECT s.*,g.max_message_id
              FROM eligible s JOIN eligible t ON t.id=? AND t.agent=? AND t.project_id IS ?
              LEFT JOIN conversation_history_grant g ON g.source_id=s.id AND g.target_id=t.id
              WHERE s.id<>t.id AND t.active_scene_id IS NULL
                AND ((s.agent=t.agent AND s.project_id IS t.project_id) OR g.max_message_id IS NOT NULL)
            )
            """;
    private static final String MESSAGES = """
            FROM sources s JOIN chat_message m ON m.session_id=s.id
            LEFT JOIN conversation_history_visit v ON v.target_id=? AND v.message_id=m.id AND v.source_id=s.id
            WHERE (s.max_message_id IS NULL OR m.id<=s.max_message_id)
              AND EXISTS (
                SELECT 1 FROM chat_turn t
                JOIN chat_message u ON u.id=t.trigger_message_id AND u.session_id=t.session_id AND u.role='user'
                JOIN chat_message a ON a.id=t.reply_message_id AND a.session_id=t.session_id AND a.role='assistant'
                WHERE t.session_id=m.session_id AND (t.trigger_message_id=m.id OR t.reply_message_id=m.id)
                  AND (s.max_message_id IS NULL OR a.id<=s.max_message_id)
                  AND (
            """ + ProjectProgressStore.ORDINARY_TURN + """
                  )
                  AND u.kind IS NULL AND a.kind IS NULL
                  AND NOT EXISTS (SELECT 1 FROM chat_message_origin o WHERE o.message_id IN (u.id,a.id))
                  AND NOT EXISTS (SELECT 1 FROM memory_retracted_source r
                                  WHERE r.ref IN ('chat_message:'||u.id,'chat_message:'||a.id,'task:'||t.task_id))
              )
            """;
    private static final String FIELDS = """
            SELECT s.id source_id,substr(s.title,1,160) title,s.narrative,m.id,m.role,m.created_at,length(m.content) total,
                   coalesce(v.pinned,0) pinned,coalesce(v.visited_at,0) visited,
            """;

    public static void clearLinks(JdbcTemplate jdbc, String id) {
        jdbc.update("DELETE FROM conversation_history_grant WHERE target_id=? OR source_id=?", id,id);
        jdbc.update("DELETE FROM conversation_history_visit WHERE target_id=? OR source_id=?", id,id);
    }

    private static DomainException unavailable() {
        return DomainException.badRequest("没有可访问的记录，请核对范围、临时模式或跨会话查阅设置");
    }

    private Session session(String id) {
        return jdbc.query(SESSIONS+" AND s.id=?", (r,n) -> new Session(r.getString("id"),r.getString("title"),
                r.getString("agent"),r.getString("project_id"),r.getBoolean("narrative")), id)
                .stream().findFirst().orElseThrow(ConversationHistory::unavailable);
    }

    public boolean included(String id) {
        return !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM conversation_history_block WHERE session_id=?)", Boolean.class, id));
    }

    public boolean available(String id) {
        return props.isEnabled() && id!=null && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS("+SESSIONS+" AND s.id=? AND s.active_scene_id IS NULL)",Boolean.class,id));
    }

    public MemoryExec uiScope(String id) {
        var s=session(id);
        return MemoryExec.chat(s.agentId(),s.projectId(),id,null,s.narrative());
    }

    private List<Object> scope(MemoryExec exec) {
        if (exec==null || exec.surface()!=MemorySurface.CHAT || exec.sessionId()==null || !props.isEnabled()) throw unavailable();
        List<Object> args=new ArrayList<>();
        Collections.addAll(args,exec.sessionId(),exec.agentOrBuiltin(),exec.projectId());
        return args;
    }

    private static Hit hit(ResultSet r,int index) throws SQLException {
        return new Hit(r.getString("source_id"),r.getString("title"),r.getBoolean("narrative"),
                r.getLong("id"),r.getString("role"),r.getLong("created_at"),r.getString("excerpt"),
                r.getInt("pos"),r.getInt("total"),r.getBoolean("pinned"),r.getLong("visited"));
    }

    private List<Hit> select(MemoryExec exec, String offset, int length, String filter, Object... params) {
        List<Object> args=scope(exec);
        // Offsets use SQLite Unicode code points, including on messages containing emoji.
        String sql=SOURCES+FIELDS+offset+" pos, substr(m.content,("+offset+")+1,"+length+") excerpt\n"
                +MESSAGES+filter;
        args.add(exec.sessionId());
        Collections.addAll(args,params);
        return jdbc.query(sql,ConversationHistory::hit,args.toArray());
    }

    /** A grant may be revoked after a tool call, before the next submission or retry. */
    public boolean stillVisible(MemoryExec exec,List<Long> ids) {
        if (!props.isEnabled()) return false;
        var args=scope(exec);
        args.add(exec.sessionId());
        args.add(ids.toString());
        Long count=jdbc.queryForObject(SOURCES+"SELECT count(*) "+MESSAGES
                +" AND m.id IN (SELECT value FROM json_each(?))",Long.class,args.toArray());
        return count!=null && count==ids.size();
    }

    public Page search(MemoryExec exec, String query, String sourceId, String role, long from, long until, long beforeId) {
        String text=query==null ? "" : query.strip();
        if (text.length()>160 || from<0 || until<=from || beforeId<1
                || role!=null && !List.of("user","assistant").contains(role)) throw DomainException.badRequest("查找条件无效");
        List<Object> args=scope(exec);
        args.add(text);
        args.add(exec.sessionId());
        Collections.addAll(args,from,until);
        String filter=" AND m.created_at>=? AND m.created_at<?";
        if (sourceId!=null) { filter+=" AND s.id=?"; args.add(sourceId); }
        if (role!=null) { filter+=" AND m.role=?"; args.add(role); }
        args.add(beforeId);
        // Match titles once per source. Body matches keep their exact location, even deep in a long message.
        String sql=SOURCES+"""
                , needle(q) AS (VALUES(lower(?))), hits AS (
                """+FIELDS+"""
                instr(lower(m.content),(SELECT q FROM needle)) at_pos,
                instr(lower(s.title),(SELECT q FROM needle)) title_pos
                """+MESSAGES+filter+"""
                 ), matches AS (
                  SELECT *,max(0,at_pos-81) pos FROM hits
                  WHERE id<? AND (((SELECT q FROM needle)<>'' AND at_pos>0)
                     OR (title_pos>0 AND id IN (SELECT max(id) FROM hits GROUP BY source_id)))
                  ORDER BY id DESC LIMIT 11
                )
                SELECT matches.*,substr(m.content,pos+1,320) excerpt FROM matches
                JOIN chat_message m ON m.id=matches.id ORDER BY matches.id DESC
                """;
        var hits=jdbc.query(sql,ConversationHistory::hit,args.toArray());
        return page(hits,PAGE);
    }

    private static Page page(List<Hit> hits,int count) {
        return hits.size()>count ? new Page(hits.subList(0,count),hits.get(count-1).messageId()) : new Page(hits,null);
    }

    @Transactional(readOnly=true)
    public Page read(MemoryExec exec,String source,long messageId,int offset,long beforeId,int around) {
        if (source==null || source.isBlank() || messageId<0 || offset<0 || beforeId<=0 || around<0 || around>3)
            throw DomainException.badRequest("来源或读取范围无效");
        if (messageId==0) {
            if (offset!=0 || around!=0) throw DomainException.badRequest("偏移或上下文读取需指定消息");
            return page(select(exec,"0",1600," AND s.id=? AND m.id<? ORDER BY m.id DESC LIMIT 5",source,beforeId),4);
        }
        var center=select(exec,Integer.toString(offset),6000," AND s.id=? AND m.id=?",source,messageId);
        if (center.isEmpty() || offset>0 && offset>=center.getFirst().totalChars()) throw unavailable();
        if (around==0) return new Page(center,null);
        var result=new ArrayList<>(select(exec,"0",700," AND s.id=? AND m.id<? ORDER BY m.id DESC LIMIT ?",source,messageId,around));
        Collections.reverse(result);
        result.addAll(center);
        result.addAll(select(exec,"0",700," AND s.id=? AND m.id>? ORDER BY m.id LIMIT ?",source,messageId,around));
        return new Page(result,null);
    }

    public void remember(MemoryExec exec,List<Hit> messages,boolean pin) {
        for (var hit:messages) {
            jdbc.update("""
                    INSERT INTO conversation_history_visit(target_id,source_id,message_id,char_offset,pinned,visited_at)
                    VALUES(?,?,?,?,?,?) ON CONFLICT(target_id,message_id) DO UPDATE SET
                    char_offset=CASE WHEN pinned=1 AND excluded.pinned=0 THEN char_offset ELSE excluded.char_offset END,
                    pinned=max(pinned,excluded.pinned),visited_at=excluded.visited_at
                    """,exec.sessionId(),hit.sourceId(),hit.messageId(),hit.offset(),pin,System.currentTimeMillis());
        }
        jdbc.update("""
                DELETE FROM conversation_history_visit WHERE target_id=? AND pinned=0 AND message_id NOT IN
                (SELECT message_id FROM conversation_history_visit WHERE target_id=? AND pinned=0
                 ORDER BY visited_at DESC,message_id DESC LIMIT 40)
                """,exec.sessionId(),exec.sessionId());
    }

    @Transactional
    public Hit pin(MemoryExec exec,String source,long messageId,int offset) {
        if (messageId<=0 || props.getContinuationTokens()<=0) throw unavailable();
        var hit=read(exec,source,messageId,offset,Long.MAX_VALUE,0).messages().getFirst();
        if (!hit.pinned() && pins(exec).size()>=MAX_PINS) throw DomainException.badRequest("最多保留 6 条原文，请先移除旧引用");
        remember(exec,List.of(hit),true);
        return hit;
    }

    public List<Hit> pins(MemoryExec exec) {
        if (!props.isEnabled() || exec==null || exec.surface()!=MemorySurface.CHAT || exec.sessionId()==null) return List.of();
        return select(exec,"v.char_offset",320," AND v.pinned=1 ORDER BY v.visited_at DESC,m.id DESC LIMIT 6");
    }

    public State state(String id) {
        boolean enabled=included("*"), local=id==null || included(id);
        if (!available(id)) return new State(enabled,local,false,List.of(),List.of());
        var exec=uiScope(id);
        var grants=jdbc.query(SOURCES+"SELECT * FROM sources WHERE max_message_id IS NOT NULL",
                (r,n)->new Session(r.getString("id"),r.getString("title"),r.getString("agent"),
                        r.getString("project_id"),r.getBoolean("narrative")),scope(exec).toArray());
        var visits=select(exec,"v.char_offset",320,
                " AND v.message_id IS NOT NULL ORDER BY v.pinned DESC,v.visited_at DESC,m.id DESC LIMIT 46");
        return new State(enabled,local,true,grants,visits);
    }

    @Transactional
    public void enable(String id,boolean enable) {
        if (id==null || id.isBlank() || !"*".equals(id) && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM hub_session WHERE id=? AND mode='ai')",Boolean.class,id))) throw unavailable();
        if (enable) jdbc.update("DELETE FROM conversation_history_block WHERE session_id=?",id);
        else {
            jdbc.update("INSERT OR IGNORE INTO conversation_history_block VALUES(?)",id);
            if (!"*".equals(id)) clearLinks(jdbc,id);
        }
    }

    @Transactional
    public void grant(String id,Grant request) {
        if (!available(id)) throw unavailable();
        var target=session(id);
        var source=session(request.sourceId());
        if (!source.agentId().equals(request.agentId()) || !Objects.equals(source.projectId(),request.projectId())
                || !target.agentId().equals(request.targetAgentId()) || !Objects.equals(target.projectId(),request.targetProjectId())
                || (target.agentId().equals(source.agentId()) && Objects.equals(target.projectId(),source.projectId())))
            throw DomainException.badRequest("请重新核对授权来源和当前会话");
        int changed=jdbc.update("""
                INSERT INTO conversation_history_grant(target_id,source_id,max_message_id)
                SELECT ?,?,max(m.id) FROM chat_message m WHERE m.session_id=? AND
                """+ProjectProgressStore.SOURCE_MESSAGE+"""
                HAVING max(m.id) IS NOT NULL
                ON CONFLICT(target_id,source_id) DO UPDATE SET max_message_id=excluded.max_message_id
                """,id,source.id(),source.id());
        if (changed==0) throw unavailable();
    }

    @Transactional
    public void revoke(String id,String source) {
        jdbc.update("DELETE FROM conversation_history_grant WHERE target_id=? AND source_id=?",id,source);
        jdbc.update("DELETE FROM conversation_history_visit WHERE target_id=? AND source_id=?",id,source);
    }

    public void remove(String id,long messageId) {
        jdbc.update("DELETE FROM conversation_history_visit WHERE target_id=? AND message_id=?",id,messageId);
    }
}
