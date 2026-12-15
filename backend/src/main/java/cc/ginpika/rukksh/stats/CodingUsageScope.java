package cc.ginpika.rukksh.stats;

/** 由编码执行线程设置。子任务显式绑定根任务，避免按模型或时间猜测会话归属。 */
public final class CodingUsageScope implements AutoCloseable {
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private final String previous = CURRENT.get();

    private CodingUsageScope(String id) { CURRENT.set(id); }
    public static CodingUsageScope bind(String runId) { return new CodingUsageScope(runId); }
    public static String current() { return CURRENT.get(); }
    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
