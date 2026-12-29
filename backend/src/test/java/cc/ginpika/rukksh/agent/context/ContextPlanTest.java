package cc.ginpika.rukksh.agent.context;

import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.ai.runtime.CalibratedTokenEstimator;
import cc.ginpika.rukksh.shared.error.DomainException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.agent.context.ContextFragment.Layer;
import cc.ginpika.rukksh.agent.context.ContextFragment.Ref;
import cc.ginpika.rukksh.agent.context.ContextFragment.Trust;
import cc.ginpika.rukksh.ai.core.tool.ToolOutput;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContextPlanTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int RESERVE = 1000;
    private static final int SAFETY = 1024;
    private static final ContextPlan.Scope SCOPE = new ContextPlan.Scope("session", "agent", null);

    @Test
    void zeroRemainingHistoryKeepsOnlyRequiredInputAndInstructions() {
        ContextFragment instructions = ContextFragment.system(Layer.INSTRUCTION, "system_base",
                Trust.INSTRUCTION, "required instructions");
        ContextFragment current = turn(Layer.TASK, 21, "current input");
        int required = requiredWindow(instructions, current);
        var plan = plan(required, instructions, turn(Layer.WORK, 20, "historical input"), current);

        var fitted = plan.fit(plan.body());
        assertEquals(2, fitted.body().path("messages").size());
        assertEquals("current input", fitted.body().path("messages").path(1).path("content").asText());
        assertEquals(3, plan.body().path("messages").size());
        assertEquals(1, fitted.selection().omittedCount());
        assertEquals(List.of("work_over_budget"), fitted.selection().omitted().getFirst().reasons());
        assertEquals(21, fitted.selection().historyWatermark());
        assertEquals(required, fitted.selection().estimatedInputTokens() + RESERVE + SAFETY);
    }

    @Test
    void failsWithExplicitBudgetWhenRequiredInputIsOneTokenTooLarge() {
        ContextFragment current = turn(Layer.TASK, 10, "用户当前约束".repeat(200));
        int required = requiredWindow(current);
        var plan = plan(required - 1, current);

        var failure = assertThrows(DomainException.class, () -> plan.fit(plan.body()));
        assertEquals(400, failure.statusCode());
        assertTrue(failure.getMessage().contains("上下文预算不足"));
        assertTrue(failure.getMessage().contains("模型窗口 " + (required - 1)));
    }

    @Test
    void countsDynamicSuffixAndOptionalMediaBeforeSending() {
        ContextFragment suffix = ContextFragment.system(Layer.WORK, "active_subagents",
                Trust.AUTHORITATIVE_STATE, "动态片段".repeat(2000));
        ContextFragment current = turn(Layer.TASK, 8, "继续排查");
        var plan = plan(4500, suffix, current);
        var messages = (ArrayNode) plan.body().path("messages");
        ObjectNode assistant = messages.addObject().put("role", "assistant");
        assistant.putArray("tool_calls").addObject().put("id", "inspect")
                .putObject("function").put("name", "inspect").put("arguments", "{}");
        messages.addObject().put("role", "tool").put("tool_call_id", "inspect").put("content", "inspection");
        messages.add(ToolOutput.observation(JSON, "inspect", List.of("data:image/png;base64,example")));

        var fitted = plan.fit(plan.body());
        assertFalse(fitted.body().toString().contains("动态片段"));
        assertFalse(fitted.body().toString().contains("data:image"));
        assertTrue(plan.body().toString().contains("data:image"));
        assertEquals("inspect", fitted.body().path("messages").path(1).path("tool_calls").path(0).path("id").asText());
        assertEquals("inspect", fitted.body().path("messages").path(2).path("tool_call_id").asText());
        assertTrue(fitted.selection().selected().stream().anyMatch(
                entry -> entry.reasons().contains("live_tool_result_over_budget")));
        assertTrue(ContextPlan.estimateRequest(plan.body()) - fitted.selection().estimatedInputTokens() > 4096);
    }

    @Test
    void workingWindowKeepsAtMostEightTurnsBeforeBudgetPressure() {
        List<ContextFragment> fragments = new java.util.ArrayList<>();
        fragments.add(ContextFragment.system(Layer.INSTRUCTION, "system_base", Trust.INSTRUCTION, "rules"));
        for (int i = 1; i <= 10; i++) {
            fragments.add(turn(Layer.WORK, i, "第" + i + "轮内容"));
        }
        fragments.add(turn(Layer.TASK, 11, "current"));
        ObjectNode body = JSON.createObjectNode().put("model", "fixture");
        var plan = new ContextPlan(body, List.copyOf(fragments), SCOPE,
                new ContextPlan.Window(8, 8192, 3, 2), 20_000, RESERVE, null);

        var fitted = plan.fit(plan.body());
        // 远未到预算也先按窗口收敛：最早的轮次退出默认回放，并留下可定位索引（R6）
        assertTrue(fitted.selection().omitted().stream()
                .anyMatch(entry -> entry.reasons().contains("working_window")
                        && entry.refs().stream().anyMatch(ref -> ref.value().equals("message:1"))));
        assertFalse(fitted.body().path("messages").toString().contains("第1轮内容"));
        assertFalse(fitted.body().path("messages").toString().contains("第2轮内容"));
        assertTrue(fitted.body().path("messages").toString().contains("第9轮内容"));
        assertTrue(fitted.body().path("messages").toString().contains("current"));
        assertTrue(fitted.body().path("messages").toString().contains("【历史证据索引】"));
        assertTrue(fitted.body().path("messages").toString().contains("message:1"));
        // R7：场景与授权代号进 Manifest 对照
        assertEquals(3L, fitted.selection().sceneId());
        assertEquals(2L, fitted.selection().scopeRevision());
    }

    @Test
    void workingWindowAlsoBoundsHistoryByTokenCap() {
        List<ContextFragment> fragments = new java.util.ArrayList<>();
        fragments.add(ContextFragment.system(Layer.INSTRUCTION, "system_base", Trust.INSTRUCTION, "rules"));
        for (int i = 1; i <= 4; i++) {
            fragments.add(turn(Layer.WORK, i, "很长的第" + i + "轮过程记录。".repeat(400)));
        }
        fragments.add(turn(Layer.TASK, 5, "current"));
        ObjectNode body = JSON.createObjectNode().put("model", "fixture");
        var plan = new ContextPlan(body, List.copyOf(fragments), SCOPE,
                new ContextPlan.Window(8, 1200, 0, 0), 20_000, RESERVE, null);

        var fitted = plan.fit(plan.body());
        // 轮数未超限，但历史正文估算超 token 上限：仍从最早轮次退出默认回放
        assertTrue(fitted.selection().omitted().stream()
                .anyMatch(entry -> entry.reasons().contains("working_window")));
        assertTrue(fitted.body().path("messages").toString().contains("current"));
        assertTrue(fitted.body().path("messages").toString().contains("【历史证据索引】"));
    }

    @Test
    void defaultWindowCanArchiveToolsWithoutDroppingCurrentEvidence() {
        var call = JSON.createObjectNode().put("role", "assistant");
        call.putArray("tool_calls").addObject().put("id", "old").putObject("function")
                .put("name", "inspect").put("arguments", "{}");
        var result = JSON.createObjectNode().put("role", "tool").put("tool_call_id", "old")
                .put("content", "过期输出".repeat(1500));
        var history = new ContextFragment(Layer.WORK, "history/USER_INPUT", Trust.TRANSCRIPT,
                List.of(new Ref("user", "message:1"), new Ref("tool", "message:2:tool:0")),
                List.of(JSON.createObjectNode().put("role", "user").put("content", "上轮任务"), call, result));
        var plan = plan(3400, history, ContextFragment.reminder(Layer.EVIDENCE, "memory", Trust.DATA, "当前依据"),
                turn(Layer.TASK, 3, "继续"));
        String canonical = plan.body().toString();
        var fitted = plan.fit(plan.body());
        String wire = fitted.body().toString();
        assertTrue(wire.contains("当前依据") && wire.contains("message:2:tool:0"));
        assertFalse(wire.contains("tool_calls") || wire.contains("tool_call_id"));
        assertEquals(canonical, plan.body().toString());
        assertEquals(fitted.body(), plan.fit(plan.body()).body());
    }

    @Test
    void windowLimitsAreIndependentAndExcludeCurrentInput() {
        var turns = List.of(turn(Layer.WORK, 1, "旧".repeat(1000)), turn(Layer.WORK, 2, "上轮"),
                turn(Layer.TASK, 3, "本轮".repeat(300)));
        for (var bounds : List.of(new ContextPlan.Window(1, 0, 0, 0), new ContextPlan.Window(0, 100, 0, 0))) {
            var plan = new ContextPlan(JSON.createObjectNode(), turns, SCOPE, bounds, 8192, RESERVE, null);
            String wire = plan.fit(plan.body()).body().toString();
            assertTrue(wire.contains("本轮") && wire.contains("上轮"));
            assertFalse(wire.contains("旧旧"));
        }
    }

    @Test
    void oldHistoryGivesWayToFreshEvidenceAndPrivateMetadataIsFree() {
        var evidence = ContextFragment.reminder(Layer.EVIDENCE, "memory", Trust.DATA, "刚核实的项目决定");
        ((ObjectNode) evidence.messages().getFirst()).put("_rukksh_memory", "私有快照".repeat(1000));
        var plan = plan(3100, turn(Layer.WORK, 1, "旧背景".repeat(500)), turn(Layer.WORK, 2, "最近追问"),
                evidence, turn(Layer.TASK, 3, "怎么做？"));
        String wire = plan.fit(plan.body()).body().toString();
        assertTrue(wire.contains("刚核实的项目决定") && wire.contains("最近追问"));
        assertFalse(wire.contains("旧背景") || wire.contains("私有快照"));
    }

    @Test
    void calibrationIsScopedToProviderAndCannotShrinkStructuralEstimates() {
        var target = new ModelTarget("https://fixture.invalid", "test", "model");
        var bounds = new ContextPlan.Window(0, 0, 0, 0);
        var inputs = List.of(turn(Layer.WORK, 1, "旧".repeat(800)), turn(Layer.TASK, 2, "新".repeat(800)));
        try {
            CalibratedTokenEstimator.observe(target.baseUrl(), target.model(), 100, 150);
            var calibrated = new ContextPlan(JSON.createObjectNode(), inputs, SCOPE, bounds.forTarget(target),
                    4100, RESERVE, null);
            var other = new ModelTarget("https://other.invalid", "test", "model");
            CalibratedTokenEstimator.observe(other.baseUrl(), other.model(), 100, 65);
            var regular = new ContextPlan(JSON.createObjectNode(), inputs, SCOPE, bounds.forTarget(other),
                    4100, RESERVE, null);
            var projected = calibrated.fit(calibrated.body());
            assertFalse(projected.body().toString().contains("旧旧"));
            assertTrue(projected.body().toString().contains("新新"));
            assertTrue(projected.selection().estimatedInputTokens() >= 1200);
            var full = regular.fit(regular.body());
            assertTrue(full.body().toString().contains("旧旧"));
            assertEquals(ContextPlan.estimateRequest(full.body()), full.selection().estimatedInputTokens());
        } finally {
            CalibratedTokenEstimator.resetForTest();
        }
    }

    @Test
    void requiredPicturesSurviveMediaTrimmingAndBase64IsNotCountedAsText() {
        var input = JSON.createObjectNode().put("role", "user");
        var parts = input.putArray("content");
        for (int i = 0; i < 3; i++) {
            parts.addObject().put("type", "image_url").putObject("image_url").put("url", "data:image/png;base64," + i);
        }
        var plan = plan(20_000, new ContextFragment(Layer.TASK, "history/USER_INPUT", Trust.TRANSCRIPT,
                List.of(new Ref("user", "message:1")), List.of(input)));
        assertEquals(parts, plan.fit(plan.body()).body().at("/messages/0/content"));
        var image = JSON.createObjectNode().put("type", "image");
        image.putObject("source").put("type", "base64").put("data", "a".repeat(50000));
        assertEquals(4096, ToolOutput.estimateTokens(image));
    }

    @Test
    void continuationStaysSeparateFromTrailingRemindersWhenHistoryIsEmpty() {
        var system = ContextFragment.system(Layer.INSTRUCTION, "system_base", Trust.INSTRUCTION, "static prompt");
        var continuation = ContextFragment.reminder(Layer.TASK, ContextPlan.CONTINUATION_SOURCE,
                Trust.DATA, "历史压缩摘要");
        var memory = ContextFragment.reminder(Layer.EVIDENCE, "memory", Trust.DATA, "记忆摘录");
        var evolution = ContextFragment.reminder(Layer.EVIDENCE, "cognitive_evolution", Trust.DATA, "演化经验");
        var plan = plan(20_000, system, continuation, memory, evolution);

        var fitted = plan.fit(plan.body());
        var messages = fitted.body().path("messages");
        assertEquals(3, messages.size());
        assertEquals("system", messages.get(0).path("role").asText());
        assertTrue(messages.get(1).path("content").asText().contains("source=\"context_continuation\""));
        assertFalse(messages.get(1).path("content").asText().contains("记忆摘录"));
        assertTrue(messages.get(2).path("content").asText().contains("记忆摘录"));
        assertTrue(messages.get(2).path("content").asText().contains("演化经验"));
        var selected = fitted.selection().selected();
        assertEquals(List.of("system_base", "context_continuation", "memory", "cognitive_evolution"),
                selected.stream().map(ContextPlan.Entry::source).toList());
        assertEquals(List.of(0, 1, 2, 2), selected.stream().map(ContextPlan.Entry::from).toList());
        assertEquals(List.of(1, 2, 3, 3), selected.stream().map(ContextPlan.Entry::to).toList());
    }

    private static int requiredWindow(ContextFragment... fragments) {
        var baseline = plan(20_000, fragments);
        return Math.toIntExact(baseline.fit(baseline.body()).selection().estimatedInputTokens()) + RESERVE + SAFETY;
    }

    private static ContextPlan plan(int window, ContextFragment... fragments) {
        ObjectNode body = JSON.createObjectNode().put("model", "fixture");
        body.putArray("tools").addObject().putObject("function").put("name", "inspect")
                .putObject("parameters").put("type", "object");
        return new ContextPlan(body, List.of(fragments), SCOPE, window, RESERVE);
    }

    private static ContextFragment turn(Layer layer, long id, String content) {
        return new ContextFragment(layer, "history/USER_INPUT", Trust.TRANSCRIPT,
                List.of(new Ref("user", "message:" + id)),
                List.of(JSON.createObjectNode().put("role", "user").put("content", content)));
    }
}
