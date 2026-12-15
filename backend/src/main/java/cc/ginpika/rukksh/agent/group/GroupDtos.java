package cc.ginpika.rukksh.agent.group;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import java.util.List;

/**
 * 统一多智能体群聊（Grok 风格）的传输对象。
 */
public final class GroupDtos {

    private GroupDtos() {
    }

    /** 群成员简要视图 */
    public record MemberBrief(String id, String name, String avatar, String role,
                              String roleColor, String modelId) {
    }

    /** 群聊会话视图 */
    public record GroupView(String id, String title, String projectId, String modelId,
                            String routingMode, List<String> memberIds, List<MemberBrief> members,
                            int messageCount, boolean compacted, boolean running,
                            long createdAt, Long updatedAt, boolean memoryOff, long lastInteractionAt) {
    }

    /** 创建群聊请求 */
    public record CreateGroupRequest(String title, List<String> memberIds, String projectId,
                                     String modelId, String routingMode, boolean memoryOff) {
        public CreateGroupRequest(String title, List<String> memberIds, String projectId,
                                  String modelId, String routingMode) {
            this(title,memberIds,projectId,modelId,routingMode,false);
        }
    }

    /** 更新群聊配置请求（仅更新非 null 字段） */
    public record UpdateGroupRequest(String title, List<String> memberIds, String projectId,
                                     String modelId, String routingMode) {
    }

    /** 群聊消息视图：role=user 为用户发言，role=peer 为某成员发言，role=event 为系统/工作消息事件 */
    public record GroupMessageView(long id, String sessionId, String role, String peerId,
                                   String peerName, String content, String reasoning,
                                   List<ChatDtos.TraceSegment> trace, String kind, long createdAt) {
    }

    /** 发送群聊消息请求 */
    public record SendRequest(String input, String modelId, String routingMode, Integer maxHops,
                              com.fasterxml.jackson.databind.JsonNode clientContext) {
        public SendRequest(String input, String modelId, String routingMode, Integer maxHops) {
            this(input, modelId, routingMode, maxHops, null);
        }
    }

    /** 回退请求 */
    public record RewindRequest(Long messageId, Long lastMessageId) {
    }

    /** 一轮群聊调度结果摘要 */
    public record TurnResult(String sessionId, long userMessageId, List<String> speakers,
                             int speeches, boolean stopped) {
    }

    /** 群聊上下文压缩结果 */
    public record CompactResult(String sessionId, boolean compacted, int compactedMessages,
                                long cutoffMessageId) {
    }

    /** 某条成员发言的原始 LLM 调用留痕 */
    public record MessageContextView(long messageId, String context) {
    }
}
