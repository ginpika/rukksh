package cc.ginpika.rukksh.agent.work;

import static cc.ginpika.rukksh.agent.work.Work.*;
import static cc.ginpika.rukksh.shared.error.DomainException.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Only called inside the goal version/lease transaction. No model or network calls here. */
@Component
class WorkFlow {
    private final JdbcTemplate db;

    WorkFlow(JdbcTemplate db) { this.db = db; }

    Step apply(Goal goal, List<Item> items, WorkContext.Snapshot source, JsonNode result, long now) {
        String action = result.path("action").asText();
        if ("ask".equals(action) && !goal.phase().equals("verify")) {
            return ask(goal, "clarify", field(result, "question", 500), field(result, "recommendation", 800), now);
        }
        return switch (goal.phase()) {
            case "discover" -> {
                if ("idle".equals(action)) {
                    String reason = field(result, "reason", 800);
                    if ("D".equals(goal.mode())) {
                        yield new Step("discover","上次巡检暂无新需求。复查目标与资料是否变化。理由：" + reason,
                                now + java.time.Duration.ofDays(1).toMillis());
                    }
                    yield ask(goal, "conclude", "目前没有发现新的工作，是否结束这个目标？", reason, now);
                }
                if (!"plan".equals(action)) throw invalid();
                String title = field(result, "title", 160);
                if (items.stream().anyMatch(i -> !"dropped".equals(i.status()) && i.title().equalsIgnoreCase(title))) {
                    yield ask(goal, "clarify", "这个方向与已有事项重复，要换一个方向吗？", "请补充新的关注点，或结束目标。", now);
                }
                var steps = result.path("plan");
                if (!steps.isArray() || steps.isEmpty() || steps.size() > 8) throw invalid();
                var lines = new ArrayList<String>();
                for (var step : steps) lines.add(text(step, 400));
                boolean approval = goal.mode().equals("A");
                String reason = field(result, "reason", 800);
                db.update("""
                        INSERT INTO work_item(goal_id,title,reason,plan,criteria,status,source_digest,created_at,updated_at)
                        VALUES(?,?,?,?,?,?,?,?,?)
                        """, goal.id(), title, reason, String.join("\n", lines), field(result,"criteria",800),
                        approval ? "candidate" : "ready", source.digest(), now, now);
                yield approval ? ask(goal,"plan","是否按计划开展「" + title + "」？",reason,now) : new Step("execute");
            }
            case "execute" -> {
                var item = items.getFirst();
                String report = field(result,"report",6000);
                String key = field(result,"source",200);
                String quote = field(result,"quote",500);
                String original = source.sources().get(key);
                if (original == null || !original.contains(quote) || quote.length() < Math.min(4, original.strip().length())) {
                    throw conflict("报告的原文引用无法核实，已停止验收，请重试");
                }
                db.update("""
                        UPDATE work_item SET status='verifying',report=?,evidence=?,source_digest=?,updated_at=? WHERE id=?
                        """, report, key + " · " + quote, source.digest(), now, item.id());
                yield new Step("verify");
            }
            case "verify" -> review(goal, items.getFirst(), result, now);
            default -> throw conflict("当前阶段无需推进");
        };
    }

    private Step review(Goal g, Item item, JsonNode result, long now) {
        if (!result.path("pass").isBoolean()) throw invalid();
        String review = field(result, "review", 1200);
        if (!result.get("pass").asBoolean()) {
            db.update("UPDATE work_item SET review=?,status='ready',revisions=revisions+1,updated_at=? WHERE id=?",
                    review, now, item.id());
            return item.revisions() == 0 ? new Step("execute")
                    : ask(g, "clarify", "修订后仍未通过验收，需要调整要求吗？", review, now);
        }
        String next = field(result,"next",16);
        if (!List.of("continue","ask","finish").contains(next)) throw invalid();
        boolean approval = g.mode().equals("C");
        db.update("UPDATE work_item SET review=?, status=?, updated_at=? WHERE id=?",
                review, approval ? "review" : "done", now, item.id());
        String suggestion = next.equals("finish") ? "建议接受报告并结束本目标。" : field(result, "recommendation",800);
        if (approval) {
            String question = next.equals("finish") ? "报告通过检查，是否接受这份交付？"
                    : "报告通过检查，是否接受并继续？" + (next.equals("ask") ? field(result,"question",500) : "");
            return ask(g, next.equals("finish") ? "review" : "review_next", question, suggestion, now);
        }
        if (next.equals("finish")) return new Step("done");
        if (next.equals("continue") && g.mode().equals("D")) {
            return new Step("discover", suggestion, now);
        }
        return ask(g, "next", next.equals("ask") ? field(result,"question",500) : "是否继续下一阶段分析？",
                suggestion, now);
    }

    Step ask(Goal g, String kind, String question, String recommendation, long now) {
        db.update("INSERT INTO work_decision(goal_id,kind,question,recommendation,created_at) VALUES(?,?,?,?,?)",
                g.id(),kind,question,recommendation,now);
        return new Step("waiting");
    }

    Step answer(Goal goal, Decision d, Item item, String action, String note, long now) {
        if (!List.of("approve","redirect","end").contains(action)) throw badRequest("无效的答复");
        if ("redirect".equals(action) && note.isBlank()) throw badRequest("请说明调整方向");
        db.update("UPDATE work_decision SET answer=?,note=?,answered_at=? WHERE id=? AND answer IS NULL",
                action,note,now,d.id());
        if (item != null && !"done".equals(item.status())) {
            String state = switch (action) {
                case "approve" -> d.kind().equals("apply") ? "approved" : d.kind().startsWith("review") ? "done" : "ready";
                default -> "dropped";
            };
            db.update("UPDATE work_item SET status=?,updated_at=? WHERE id=?",state,now,item.id());
        }
        if ("end".equals(action)) return new Step("done");
        if ("redirect".equals(action)) return new Step("discover",note,now);
        return switch (d.kind()) {
            case "review", "conclude" -> new Step("done");
            case "apply" -> new Step("verify");
            case "plan" -> new Step("execute");
            case "clarify" -> new Step(item != null && !"done".equals(item.status()) ? "execute" : "discover",
                    note.isBlank() ? d.recommendation() : note,now);
            default -> new Step("discover", note.isBlank() ? d.recommendation() : note,now);
        };
    }

    private static String field(JsonNode node, String name, int max) { return text(node.path(name), max); }
    private static String text(JsonNode node, int max) {
        if (!node.isTextual() || node.asText().isBlank() || node.asText().length() > max) throw invalid();
        return node.asText().strip();
    }
    private static RuntimeException invalid() { return conflict("分析结果缺少有效的结构化字段，请重试"); }
}
