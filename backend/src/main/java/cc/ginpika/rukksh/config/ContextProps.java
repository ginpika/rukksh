package cc.ginpika.rukksh.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 上下文平面的注入开关（STEP 2，prefix: rukksh.context）。
 *
 * <p>知识检索默认<b>关</b>（行为变更，验证后再开）；记忆默认<b>开</b>——记忆是产品能力，
 * 默认就该工作，未配置模型时自动空转（不注入、不报错）。关时对应 provider 一律短路返回空。
 *
 * <p>开启后每轮进模型前会各多做一次 embedding 召回（知识 / 记忆），有网络与耗时成本。
 */
@ConfigurationProperties(prefix = "rukksh.context")
public class ContextProps {

    /** 知识检索注入：按本次用户输入做三路召回（关键词 + 向量 + 图谱），命中的 chunk 与图谱证据注入 system */
    private boolean injectKnowledge = false;

    /** 记忆注入：按本次用户输入召回相关记忆条目注入非 system 动态提醒块。默认开 */
    private boolean injectMemory = true;

    /**
     * 是否启用逐轮头删的固定工作滑窗（默认关）：
     * <ul>
     *   <li>关闭（默认，Prefix-Cache-First）：历史在每个 Epoch 内严格只追加，吃满跨轮 85–95% 前缀缓存，
     *       到达压缩高水位时由后台异步一次性结构化压缩；</li>
     *   <li>开启（兼容长文本 RP 紧缩场景）：按 {@code workingWindowTurns / workingWindowTokenCap}
     *       主动收敛默认回放轮数。</li>
     * </ul>
     */
    private boolean slidingWorkingWindow = false;

    /** 当前任务段默认回放的已完成 Turn 上限（仅当 slidingWorkingWindow=true 时生效） */
    private int workingWindowTurns = 8;

    /** 自动压缩触发占比（单聊按可用于历史的预算计算，默认 65%） */
    private int compactHighWaterPercent = 65;

    /** 可选的绝对触发上限，0 表示只按比例判断 */
    private long compactHighWaterTokens;

    public long compactThreshold(long available) {
        long byShare = Math.max(0, available) * compactHighWaterPercent / 100;
        return compactHighWaterTokens > 0 ? Math.min(byShare, compactHighWaterTokens) : byShare;
    }

    /**
     * 历史正文预算的下限与基准（tokens）。小窗口按它兜底；大窗口按「窗口 / 32」自动放宽
     * （1M 窗口约 31K），最终仍不超过可用输入预算的占比上限。调大它会同时抬高所有窗口的下限。
     */
    private long workingWindowTokenCap = 8192;

    private int workingWindowSharePercent = 25;

    /**
     * 贴临界裁历史（默认<b>开</b>）：组装请求体前估算 token，只有逼近「模型上下文窗口」时才降级——
     * 先从最早的轮次整条丢掉，仍超才对保留部分做截断。不到临界一行不动，普通会话完全不受影响。
     *
     * <p>裁的是「这次发给模型什么」，不动库里任何一行；按<b>轮</b>丢（用户提问 + 它的回答与工具往返
     * 一起走），工具调用与结果不会被拆散，协议保持闭合。
     */
    private boolean compressHistory = true;

    /**
     * 给模型输出预留的 token：<b>输入与输出共用同一个上下文窗口</b>，历史预算必须把它扣掉，
     * 否则会贴着窗口发请求、被供应商直接拒收。默认 8k，够常规回答与一段思考。
     */
    private int reserveOutputTokens = 8192;

    /** 按需延迟加载专用工具（默认开）：仅常驻 ~16 个核心工具，其余经 load_tools 按需展开，大幅降低 token 税 */
    private boolean deferredTools = true;

    /** 单次 Turn 默认最大模型往返轮次（防止无限工具循环） */
    private int maxToolRounds = 24;

    /** 模型请求瞬时错误（429/5xx/超时）默认重试次数 */
    private int maxModelRetries = 2;

    /** 降级时至少保留最近几轮原文（兜底，不因窗口小而把最近对话也丢空） */
    private int compressKeepTurns = 2;

    public boolean isSlidingWorkingWindow() {
        return slidingWorkingWindow;
    }

    public void setSlidingWorkingWindow(boolean slidingWorkingWindow) {
        this.slidingWorkingWindow = slidingWorkingWindow;
    }

    public int getCompactHighWaterPercent() {
        return compactHighWaterPercent;
    }

    public void setCompactHighWaterPercent(int compactHighWaterPercent) {
        this.compactHighWaterPercent = Math.max(20, Math.min(95, compactHighWaterPercent));
    }

    public long getCompactHighWaterTokens() {
        return compactHighWaterTokens;
    }

    public void setCompactHighWaterTokens(long compactHighWaterTokens) {
        this.compactHighWaterTokens = Math.max(0L, compactHighWaterTokens);
    }

    public boolean isDeferredTools() {
        return deferredTools;
    }

    public void setDeferredTools(boolean deferredTools) {
        this.deferredTools = deferredTools;
    }

    public int getMaxToolRounds() {
        return maxToolRounds;
    }

    public void setMaxToolRounds(int maxToolRounds) {
        this.maxToolRounds = maxToolRounds;
    }

    public int getMaxModelRetries() {
        return maxModelRetries;
    }

    public void setMaxModelRetries(int maxModelRetries) {
        this.maxModelRetries = maxModelRetries;
    }

    public boolean isInjectKnowledge() {
        return injectKnowledge;
    }

    public void setInjectKnowledge(boolean injectKnowledge) {
        this.injectKnowledge = injectKnowledge;
    }

    public boolean isInjectMemory() {
        return injectMemory;
    }

    public void setInjectMemory(boolean injectMemory) {
        this.injectMemory = injectMemory;
    }

    public boolean isCompressHistory() {
        return compressHistory;
    }

    public void setCompressHistory(boolean compressHistory) {
        this.compressHistory = compressHistory;
    }

    /** Anthropic 必带 max_tokens，Google AI 在配置了 maxOutputTokens 时也会显式下发；输入预算必须实际预留。 */
    public int outputReserve(ModelTarget target) {
        if (target.apiFormat() == ModelApiFormat.ANTHROPIC_MESSAGES) {
            return Math.max(reserveOutputTokens, target.maxOutputTokens() == null
                    ? ModelTarget.DEFAULT_ANTHROPIC_MAX_OUTPUT_TOKENS : target.maxOutputTokens());
        }
        if (target.apiFormat() == ModelApiFormat.GOOGLE_AI && target.maxOutputTokens() != null) {
            return Math.max(reserveOutputTokens, target.maxOutputTokens());
        }
        return reserveOutputTokens;
    }

    public int getReserveOutputTokens() {
        return reserveOutputTokens;
    }

    public void setReserveOutputTokens(int reserveOutputTokens) {
        this.reserveOutputTokens = reserveOutputTokens;
    }

    public int getCompressKeepTurns() {
        return compressKeepTurns;
    }

    public void setCompressKeepTurns(int compressKeepTurns) {
        this.compressKeepTurns = compressKeepTurns;
    }

    public int getWorkingWindowTurns() {
        return workingWindowTurns;
    }

    public void setWorkingWindowTurns(int workingWindowTurns) {
        this.workingWindowTurns = workingWindowTurns;
    }

    public long getWorkingWindowTokenCap() {
        return workingWindowTokenCap;
    }

    public void setWorkingWindowTokenCap(long workingWindowTokenCap) {
        this.workingWindowTokenCap = workingWindowTokenCap;
    }

    public int getWorkingWindowSharePercent() {
        return workingWindowSharePercent;
    }

    public void setWorkingWindowSharePercent(int workingWindowSharePercent) {
        this.workingWindowSharePercent = workingWindowSharePercent;
    }
}
