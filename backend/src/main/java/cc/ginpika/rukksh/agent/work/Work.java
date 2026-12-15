package cc.ginpika.rukksh.agent.work;

import java.util.List;

/** Business state lives longer than a model invocation or a chat session. */
public final class Work {
    private Work() {}
    public record Create(String projectId, String agentId, String mode, String objective,
                         String sessionId, String todoId, Coding coding, String reportSession, Long todoVersion) {
        public Create(String projectId,String agentId,String mode,String objective,String sessionId,String todoId,Coding coding,String reportSession) {
            this(projectId,agentId,mode,objective,sessionId,todoId,coding,reportSession,null);
        }
        public Create(String projectId,String agentId,String mode,String objective,String sessionId,String todoId,Coding coding) {
            this(projectId,agentId,mode,objective,sessionId,todoId,coding,sessionId);
        }
        public Create(String projectId,String agentId,String mode,String objective,String sessionId,String todoId) {
            this(projectId,agentId,mode,objective,sessionId,todoId,null);
        }
    }
    public record Coding(String repositoryId, String command, boolean autoApply) {}
    public record CodeRun(Long itemId, String runId, String artifactHash, String validation, String verdict) {}
    public record Action(long version, String action, Long decisionId, String note,
                         String sessionId, Long messageId, boolean advance) {
        public Action(long version,String action,Long decisionId,String note) {
            this(version,action,decisionId,note,null,null,false);
        }
    }
    public record Channel(String sessionId, String title, boolean valid) {}
    public record Report(String title, String summary, String plan, String criteria, String evidence, String review,
                         boolean delivered, String repositoryId, String runId) {}
    public record Notice(long messageId, String goalId, long version, String projectId, String project,
                         String objective, Report report, Decision decision, boolean active, boolean coding) {}
    public record Goal(String id, String projectId, String agentId, String mode, String objective,
                       String sourceSession, String phase, boolean paused, long version, long nextAt,
                       String direction, String error, long updatedAt, boolean busy) {}
    public record Item(long id, String title, String reason, String plan, String criteria, String status,
                       String report, String evidence, String review, int revisions, String sourceDigest, String todoId) {}
    public record Decision(long id, String kind, String question, String recommendation, String answer, String note) {}
    public record Attempt(String phase, Long taskId, String status, long startedAt) {}
    public record Summary(String id, String projectId, String project, String agent, String phase,
                          boolean paused, long nextAt, long updatedAt, String title, String itemStatus, boolean coding) {}
    public record Board(Goal goal, String project, String agent, String automatic, List<Item> items,
                        List<Decision> decisions, List<Attempt> attempts, Coding coding, List<CodeRun> runs, Channel channel) {}
    record Job(String owner, Goal goal, String lease) {}
    record Step(String phase, String direction, long nextAt) {
        Step(String phase) { this(phase, null, 0); }
    }
}
