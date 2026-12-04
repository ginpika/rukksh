package cc.ginpika.rukksh.ai.core.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一的中英文查询词切分器（Knowledge 与 Memory 共用，零外部依赖）：
 * <ul>
 *   <li>英文 / 代码 token（≥2 字符）供 unicode61 或 trigram FTS5 匹配；</li>
 *   <li>连续中文串为 trigram FTS5 生成重叠 3 字窗口（避免整句加引号导致 0 命中），
 *       同时为 chunks_fts_cn 生成 8 字头/中/尾短语窗口；</li>
 *   <li>对 2 字短中文词保留子串回退项，确保无向量模型时「咖啡」「偏好」等短词仍可召回。</li>
 * </ul>
 */
public final class QueryTerms {

    private static final Pattern EN = Pattern.compile("[A-Za-z0-9_]+");
    private static final Pattern CN =
            Pattern.compile("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]+");
    /** 高频中文虚词/口语连接字：若一个切块完全由这些字组成，则不具备检索辨识度，应过滤避免 FTS5 OR 噪声 */
    private static final String CN_STOP_CHARS =
            "的了是在我你他她它这那一个有和就不人都也很要去说看会能吗呢吧啊嘛么把被让给对从向着过还再才又只真太挺更最些么什怎为以可请帮查问知记想觉应";
    private static final java.util.Set<String> CN_STOP_TERMS = java.util.Set.of(
            "我之前", "帮我查", "查一下", "是什么", "怎么样", "告诉我", "记得吗", "说过的", "有没有",
            "能不能", "请问一", "可以帮", "一下我", "为什么", "是不是", "的时候", "有一个", "这个是",
            "那个是", "应该是", "我觉得", "我想问", "给我看", "帮我看", "看一眼",
            "之前", "一下", "帮我", "什么", "怎么", "请问", "可以", "知道", "记得", "说过", "告诉", "这个", "那个");

    private static boolean isStopCnTerm(String term) {
        if (term == null || term.isEmpty()) return true;
        if (CN_STOP_TERMS.contains(term)) return true;
        for (int i = 0; i < term.length(); i++) {
            if (CN_STOP_CHARS.indexOf(term.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    private static final java.util.Set<String> EN_STOP_WORDS = java.util.Set.of(
            "the", "and", "for", "that", "this", "with", "from", "are", "was", "were", "have", "has",
            "had", "not", "but", "what", "when", "where", "which", "who", "how", "why", "can", "will",
            "would", "should", "could", "about", "into", "your", "our", "their", "there", "here", "then",
            "than", "also", "just", "only", "very", "some", "any", "all", "one", "two", "use", "using");

    public static List<String> filterEnStopwords(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) return List.of();
        List<String> filtered = tokens.stream()
                .filter(t -> t != null && !t.isBlank() && !EN_STOP_WORDS.contains(t.toLowerCase(Locale.ROOT)))
                .distinct().toList();
        return filtered.isEmpty() ? tokens : filtered;
    }

    /** 供知识图谱实体锚点匹配用的词项（拆开自然问句，不再用整句中文去 LIKE 实体名） */
    public static List<String> entityTerms(Parsed q, int maxTerms) {
        if (q == null || maxTerms <= 0) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String en : filterEnStopwords(q.enTokens())) {
            out.add(en);
            if (out.size() >= maxTerms) return List.copyOf(out);
        }
        for (String run : q.cnRuns()) {
            if (run.length() >= 2 && run.length() <= 6 && !isStopCnTerm(run)) {
                out.add(run);
                if (out.size() >= maxTerms) return List.copyOf(out);
            }
        }
        for (String tri : ftsTrigramTerms(q.raw(), maxTerms)) {
            out.add(tri);
            if (out.size() >= maxTerms) return List.copyOf(out);
        }
        for (String sub : fallbackSubstrings(q.raw(), maxTerms)) {
            if (sub.length() >= 2) {
                out.add(sub);
                if (out.size() >= maxTerms) return List.copyOf(out);
            }
        }
        return List.copyOf(out);
    }

    public record Parsed(String raw, List<String> enTokens, List<String> cnRuns,
                         List<String> cnPhrases) {
        public boolean hasKeyword() {
            return !enTokens.isEmpty() || !cnPhrases.isEmpty() || !cnRuns.isEmpty();
        }
    }

    private QueryTerms() {
    }

    public static Parsed parse(String raw) {
        String text = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        List<String> en = new ArrayList<>();
        Matcher em = EN.matcher(text);
        while (em.find()) {
            String t = em.group();
            if (t.length() >= 2) {
                en.add(t);
            }
        }
        List<String> runs = new ArrayList<>();
        Matcher cm = CN.matcher(text);
        while (cm.find()) {
            runs.add(cm.group());
        }
        List<String> phrases = new ArrayList<>();
        for (String run : runs) {
            if (run.length() >= 3) {
                phrases.addAll(windows(run));
            }
        }
        return new Parsed(text, en, runs, phrases);
    }

    /**
     * 为 SQLite FTS5 {@code tokenize='trigram'} 表提取检索词（至少 3 字符）：
     * 英文/代码 token（≥3）保留原词；中文长串切为重叠 3 字 trigram，避免整句加引号 0 命中。
     */
    public static List<String> ftsTrigramTerms(String raw, int maxTerms) {
        if (raw == null || raw.isBlank() || maxTerms <= 0) {
            return List.of();
        }
        Parsed parsed = parse(raw);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String t : parsed.enTokens()) {
            if (t.length() >= 3) {
                out.add(t);
                if (out.size() >= maxTerms) {
                    return List.copyOf(out);
                }
            }
        }
        for (String run : parsed.cnRuns()) {
            int n = run.length();
            if (n < 3) {
                continue;
            }
            if (n <= 4 && !isStopCnTerm(run)) {
                out.add(run);
                if (out.size() >= maxTerms) {
                    return List.copyOf(out);
                }
            }
            // 过滤停用词后再按步长 1 滑窗，避免长句步长 2 跳过奇数位起始的核心 3 字概念词（如「数据库」）
            for (int i = 0; i + 3 <= n && out.size() < maxTerms; i++) {
                String tri = run.substring(i, i + 3);
                if (!isStopCnTerm(tri)) {
                    out.add(tri);
                }
            }
            if (n >= 3 && out.size() < maxTerms) {
                String tail = run.substring(n - 3);
                if (!isStopCnTerm(tail)) {
                    out.add(tail);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * 当 trigram FTS5 无命中时的子串回退词（处理 2 字中文词或 2 字符英文缩写，避免整句 instr 漏召回）。
     */
    public static List<String> fallbackSubstrings(String raw, int maxTerms) {
        if (raw == null || raw.isBlank() || maxTerms <= 0) {
            return List.of();
        }
        Parsed parsed = parse(raw);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String t : parsed.enTokens()) {
            if (t.length() >= 2) {
                out.add(t);
                if (out.size() >= maxTerms) {
                    return List.copyOf(out);
                }
            }
        }
        for (String run : parsed.cnRuns()) {
            int n = run.length();
            if (n == 2) {
                if (!isStopCnTerm(run)) {
                    out.add(run);
                }
            } else if (n >= 3) {
                // 取首尾及步长 2 的 2 字切块，供 2 字中文概念（如「咖啡」「架构」）在无向量时仍能召回
                for (int i = 0; i + 2 <= n && out.size() < maxTerms; i += 2) {
                    String bi = run.substring(i, i + 2);
                    if (!isStopCnTerm(bi)) {
                        out.add(bi);
                    }
                }
                if (out.size() < maxTerms) {
                    String tail = run.substring(n - 2);
                    if (!isStopCnTerm(tail)) {
                        out.add(tail);
                    }
                }
            }
            if (out.size() >= maxTerms) {
                return List.copyOf(out);
            }
        }
        if (out.isEmpty() && !parsed.raw().isBlank()) {
            out.add(parsed.raw());
        }
        return List.copyOf(out);
    }

    /** 头/中/尾 8 字窗口；≤8 字原样单 phrase */
    private static List<String> windows(String run) {
        int n = run.length();
        if (n <= 8) {
            return List.of(run);
        }
        List<String> out = new ArrayList<>();
        out.add(run.substring(0, 8));
        out.add(run.substring(n - 8));
        if (n >= 20) {
            int mid = n / 2 - 4;
            out.add(run.substring(mid, mid + 8));
        }
        return out;
    }
}
