package cc.ginpika.rukksh.config;

import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;

/** Public allowlist of settings that the application can show or change. */
record DeploymentOption(String key, String property, String group, String label, String hint,
                        Kind kind, Integer min, Integer max, boolean launcher, boolean hostAccess,
                        List<String> choices) {
    enum Kind { TEXT, BOOLEAN, INTEGER, DECIMAL, URL, PROXY, CHOICE, TIMEZONE, COOKIE }

    private static final Pattern COOKIE_NAME = Pattern.compile("[A-Za-z0-9!#$%&'*+.^_`|~-]+");

    static final List<DeploymentOption> ALL = List.of(
            startup("RUKKSH_PORT", "server.port", "后端监听端口", "由启动参数控制。容器内默认监听 18081。"),
            startup("RUKKSH_HOST_PORT", "RUKKSH_HOST_PORT", "Docker 宿主机端口", "由 docker run 的 -p 或 Compose 端口映射控制。"),
            startup("RUKKSH_DB_PATH", "spring.datasource.url", "SQLite 数据库", "由启动参数和数据卷决定。设置也保存于此数据库。"),
            host("RUKKSH_ARTICLE_DIR", "rukksh.article-dir", "server", "文章目录", "填写后端可访问的目录。更改后，旧文件仍位于原目录。", Kind.TEXT),
            host("RUKKSH_LOG_FILE", "logging.file.name", "server", "日志文件", "填写后端可写入的文件路径。", Kind.TEXT),
            option("RUKKSH_PUBLIC_BASE", "rukksh.public-base", "server", "应用公开地址", "选填。设置后用于 SSO 登录回跳。", Kind.URL),
            option("SSO_SERVER_URL", "rukksh.sso.server-url", "server", "HostID 服务地址", "留空关闭 SSO。启用前确认域名和 Cookie 配置可用。", Kind.URL),
            option("SSO_COOKIE_NAME", "rukksh.sso.cookie-name", "server", "SSO Cookie 名称", "与 HostID 设置一致。", Kind.COOKIE),
            new DeploymentOption("LLM_API_FORMAT", "rukksh.llm.api-format", "server", "内置模型接口协议",
                    "仅用于内置或环境变量模型。设置页添加的模型使用各自的接口协议。", Kind.CHOICE,
                    null, null, false, false, List.of("openai-chat-completions", "anthropic-messages", "google-ai")),
            host("RUKKSH_WEB_EXECUTABLE_PATH", "rukksh.web.executable-path", "browser", "浏览器可执行文件", "留空使用自动发现。路径位于后端所在机器或容器。", Kind.TEXT),
            option("RUKKSH_WEB_HEADLESS", "rukksh.web.headless", "browser", "无头浏览器", "无图形桌面的容器请保持启用。", Kind.BOOLEAN),
            option("RUKKSH_WEB_LOCALE", "rukksh.web.locale", "browser", "浏览器语言", "例如 zh-CN 或 en-US。", Kind.TEXT),
            option("RUKKSH_WEB_TIMEZONE", "rukksh.web.timezone", "browser", "浏览器时区", "填写 IANA 时区，例如 Asia/Shanghai。", Kind.TIMEZONE),
            option("RUKKSH_WEB_PROXY_SERVER", "rukksh.web.proxy-server", "browser", "浏览器代理", "填写不含凭证的代理地址，例如 socks5://proxy:1080。", Kind.PROXY),
            option("RUKKSH_WEB_ALLOW_FAKE_IP", "rukksh.web.allow-fake-ip", "browser", "允许代理 Fake-IP", "默认开启：允许公网域名经 Clash/Surge 等 TUN 代理的 198.18.0.0/15 Fake-IP 解析，原始 IP 与本机/内网地址仍被拒绝。", Kind.BOOLEAN),
            integer("TERMINAL_TIMEOUT_MS", "rukksh.terminal.default-timeout-ms", "terminal", "命令默认超时（毫秒）", "工作空间可另设超时。", 1, 600_000),
            integer("TERMINAL_MAX_OUTPUT", "rukksh.terminal.max-output-chars", "terminal", "默认输出上限（字符）", "标准输出和标准错误各自计算。", 1, 200_000),
            coding("ENABLED", "enabled", "启用编程 Agent", "控制编程工作台和相关执行能力。", Kind.BOOLEAN),
            host("RUKKSH_CODING_DIR", "rukksh.coding.data-dir", "coding", "编程数据目录", "留空时使用 SQLite 数据库旁的 coding 目录。", Kind.TEXT),
            host("RUKKSH_CODING_HOST_DIR", "rukksh.coding.docker-host-data-dir", "coding", "Docker 宿主机对应目录", "填入编程数据目录在 Docker 宿主机上的路径。", Kind.TEXT),
            host("RUKKSH_CODING_IMAGE", "rukksh.coding.docker-image", "coding", "Docker 工具链镜像", "EXECUTE 模式使用。请在 Docker 宿主机准备此镜像。", Kind.TEXT),
            host("RUKKSH_CODING_LOCAL_EXECUTION", "rukksh.coding.allow-local-execution", "coding", "允许本机执行", "启用后命令可使用后端进程的宿主权限。", Kind.BOOLEAN),
            codingNumber("MAX_MINUTES", "max-run-minutes", "单次运行时限（分钟）", "", 1, Integer.MAX_VALUE),
            codingNumber("MAX_TOKENS", "max-estimated-tokens", "累计 token 额度", "0 表示不限。", 0, Integer.MAX_VALUE),
            codingNumber("RESPONSE_TOKENS", "max-response-tokens", "单次输出 token 上限", "0 跟随模型服务。模型设置中的输出上限优先。", 0, 1_000_000),
            codingNumber("RESPONSE_RESERVE", "response-reserve-tokens", "响应预留 token", "模型输出能力未知时使用。", 512, Integer.MAX_VALUE),
            codingNumber("OUTPUT_CONTINUATIONS", "max-output-continuations", "截断后最多续写次数", "", 0, 10),
            codingNumber("SUBAGENTS", "max-concurrent-subagents", "子 Agent 并发上限", "", 1, 8),
            codingNumber("MODEL_RETRIES", "max-model-retries", "模型调用重试次数", "", 0, 10),
            codingNumber("RUNS", "max-concurrent-runs", "编程任务并发上限", "", 1, Integer.MAX_VALUE - 32),
            context("INJECT_KNOWLEDGE", "inject-knowledge", "自动注入知识库", "按用户输入召回文档知识（注入非 system 动态提醒块）。"),
            context("INJECT_MEMORY", "inject-memory", "自动注入记忆", "按当前执行作用域与查询召回记忆（注入非 system 动态提醒块）。"),
            context("DEFERRED_TOOLS", "deferred-tools", "工具按需延迟加载", "默认仅常驻约 16 个核心工具，其余经 load_tools 按需展开以节省 token。"),
            contextNumber("MAX_TOOL_ROUNDS", "max-tool-rounds", "单轮最大工具往返次数", "到达上限时强制收口作答，防止无限循环。", 100),
            contextNumber("MAX_MODEL_RETRIES", "max-model-retries", "模型瞬时错误重试次数", "429 / 5xx / 网络瞬断时的退避重试上限。", 10),
            contextNumber("WORKING_WINDOW_TURNS", "working-window-turns", "工作窗口历史轮数", "开启历史压缩时，当前任务段默认回放的已完成轮次上限。", 10_000),
            contextNumber("WORKING_WINDOW_TOKEN_CAP", "working-window-token-cap", "历史正文 token 基准", "实际额度按模型窗口和历史占比计算。", Integer.MAX_VALUE),
            contextNumber("WORKING_WINDOW_SHARE_PERCENT", "working-window-share-percent", "历史正文最大占比（%）", "", 100),
            context("COMPRESS_HISTORY", "compress-history", "启用工作窗口与自动压缩", "控制有界工作窗口及高水位结构化上下文压缩。"),
            contextNumber("RESERVE_OUTPUT_TOKENS", "reserve-output-tokens", "输出预留 token", "", Integer.MAX_VALUE),
            contextNumber("COMPRESS_KEEP_TURNS", "compress-keep-turns", "压缩保留原文轮数", "", 10_000),
            memory("ENABLED", "enabled", "启用记忆", "控制记忆提炼、巩固和条目召回。", Kind.BOOLEAN),
            memory("REALTIME_PROFILE", "realtime-profile", "实时更新用户画像", "普通个人单聊每轮结束后尽快提炼，可能增加模型调用。关闭后按批次和空闲时间提炼。", Kind.BOOLEAN),
            memory("EXTRACT_MODEL", "extract-model", "记忆提炼模型", "留空沿用默认聊天模型。", Kind.TEXT),
            memoryNumber("TOP_K", "top-k", "自动注入的普通条目上限", "受保护条目另计，全部仍受 token 预算约束。", 0, 50),
            memory("MIN_SCORE", "min-score", "召回最低分", "分数经过层级、领域和证据加权。", Kind.DECIMAL),
            memoryNumber("BATCH_TURNS", "batch-turns", "批量提炼轮数", "", 1, 16),
            memoryNumber("IDLE_MS", "idle-ms", "空闲后提炼（毫秒）", "", 0, Integer.MAX_VALUE),
            memoryNumber("EPISODE_MAX", "episode-max", "情景条目保留上限", "", 1, Integer.MAX_VALUE),
            memoryNumber("BODY_MAX_CHARS", "body-max-chars", "记忆正文长度上限（字符）", "", 120, Integer.MAX_VALUE),
            memoryNumber("CONSOLIDATE_INTERVAL_MS", "consolidate-interval-ms", "巩固扫描周期（毫秒）", "", 60_000, Integer.MAX_VALUE),
            memoryNumber("BUDGET_TOTAL", "budget.total", "总注入预算（token）", "", 0, Integer.MAX_VALUE),
            memoryNumber("BUDGET_SHARED", "budget.shared", "L1 共享预算（token）", "", 0, Integer.MAX_VALUE),
            memoryNumber("BUDGET_AGENT", "budget.agent", "L2 私有预算（token）", "", 0, Integer.MAX_VALUE),
            memoryNumber("BUDGET_TASK", "budget.task", "L3 工作预算（token）", "", 0, Integer.MAX_VALUE),
            memoryNumber("BUDGET_PUBLISH", "budget.publish", "L4 发布预算（token）", "", 0, Integer.MAX_VALUE),
            memoryNumber("BUDGET_EPISODE", "budget.episode", "情景预算（token）", "", 0, Integer.MAX_VALUE),
            memoryNumber("WORK_TTL_MS", "work.ttl-ms", "工作项保留期（毫秒）", "", 0, Integer.MAX_VALUE));

    String validate(String value) {
        if (value == null) return null;
        String v = value.strip();
        if (v.length() > 2048 || v.contains("${") || v.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("包含无效字符或输入过长");
        }
        switch (kind) {
            case BOOLEAN -> { if (!"true".equals(v) && !"false".equals(v)) throw new IllegalArgumentException("请选择开启或关闭"); }
            case INTEGER -> {
                long n = Long.parseLong(v);
                if (n < min || n > max) throw new IllegalArgumentException("数值范围为 " + min + " 至 " + max);
                return Long.toString(n);
            }
            case DECIMAL -> {
                double n = Double.parseDouble(v);
                if (!Double.isFinite(n) || n < min || n > max) throw new IllegalArgumentException("数值范围为 " + min + " 至 " + max);
                return Double.toString(n);
            }
            case URL, PROXY -> {
                if (!v.isEmpty()) {
                    URI uri = URI.create(v);
                    var schemes = kind == Kind.PROXY ? List.of("http", "https", "socks4", "socks5") : List.of("http", "https");
                    if (uri.getHost() == null || uri.getPort() > 65535 || !schemes.contains(uri.getScheme())
                            || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                        throw new IllegalArgumentException("请输入不含凭证、查询参数和片段的有效地址");
                    }
                }
            }
            case TIMEZONE -> java.time.ZoneId.of(v);
            case COOKIE -> { if (!COOKIE_NAME.matcher(v).matches()) throw new IllegalArgumentException("Cookie 名称无效"); }
            case CHOICE -> { if (!choices.contains(v)) throw new IllegalArgumentException("请选择支持的选项"); }
            case TEXT -> { if (v.isEmpty() && (hostAccess && !key.endsWith("_DIR")
                    && !key.endsWith("_PATH") || "RUKKSH_ARTICLE_DIR".equals(key) || "RUKKSH_WEB_LOCALE".equals(key))) {
                throw new IllegalArgumentException("值不能为空，可使用恢复默认值");
            } }
        }
        return v;
    }

    private static DeploymentOption startup(String key, String property, String label, String hint) {
        return new DeploymentOption(key, property, "server", label, hint, Kind.TEXT, null, null, true, false, List.of());
    }

    private static DeploymentOption host(String key, String property, String group, String label, String hint, Kind kind) {
        return new DeploymentOption(key, property, group, label, hint, kind, null, null, false, true, List.of());
    }

    private static DeploymentOption option(String key, String property, String group, String label, String hint, Kind kind) {
        return new DeploymentOption(key, property, group, label, hint, kind, kind == Kind.DECIMAL ? 0 : null,
                kind == Kind.DECIMAL ? Integer.MAX_VALUE : null,
                false, false, List.of());
    }

    private static DeploymentOption integer(String key, String property, String group, String label, String hint, int min, int max) {
        return new DeploymentOption(key, property, group, label, hint, Kind.INTEGER, min, max, false, false, List.of());
    }

    private static DeploymentOption coding(String key, String property, String label, String hint, Kind kind) {
        return option("RUKKSH_CODING_" + key, "rukksh.coding." + property, "coding", label, hint, kind);
    }

    private static DeploymentOption codingNumber(String key, String property, String label, String hint, int min, int max) {
        return integer("RUKKSH_CODING_" + key, "rukksh.coding." + property, "coding", label, hint, min, max);
    }

    private static DeploymentOption context(String key, String property, String label, String hint) {
        return option("CONTEXT_" + key, "rukksh.context." + property, "context", label, hint, Kind.BOOLEAN);
    }

    private static DeploymentOption contextNumber(String key, String property, String label, String hint, int max) {
        return integer("CONTEXT_" + key, "rukksh.context." + property, "context", label, hint, 0, max);
    }

    private static DeploymentOption memory(String key, String property, String label, String hint, Kind kind) {
        return option("MEMORY_" + key, "rukksh.memory." + property, "memory", label, hint, kind);
    }

    private static DeploymentOption memoryNumber(String key, String property, String label, String hint, int min, int max) {
        return integer("MEMORY_" + key, "rukksh.memory." + property, "memory", label, hint, min, max);
    }
}
