package cc.ginpika.rukksh.ai.core.tool;

/**
 * 一次工具调用的结果——工具名、调用参数原始 JSON、回给模型的内容、是否写知识库
 * （写库的应记入执行留痕的写库清单）。
 *
 * <p>全项目共用：对话、执行引擎、子代理、潜意识四处都拿它把一次工具调用落地。
 */
public record ToolResult(String name, String args, String content, boolean write, Status status) {
    public enum Status { DONE, FAILED, DENIED, CANCELLED, UNCERTAIN, LEGACY }

    /** Machine-readable outcomes for adapters whose transport still returns text. */
    public static String denied(String message) { return error(Status.DENIED, message); }
    public static String failed(String message) { return error(Status.FAILED, message); }

    private static String error(Status status, String message) {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("status", status.name().toLowerCase(java.util.Locale.ROOT)).put("error",message).toString();
    }

    public ToolResult(String name, String args, String content, boolean write) {
        this(name, args, content, write, Status.LEGACY);
    }
}
