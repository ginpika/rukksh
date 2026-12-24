package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.RukkshApplication;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.config.*;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.web.controller.UserProfileController;
import cc.ginpika.rukksh.web.controller.UserProfileController.Edit;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(classes = RukkshApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "rukksh.heartbeat.initial-delay-ms=3600000")
class ChatProfileIntegrationTest {
    @TempDir static Path root;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", () -> "jdbc:sqlite:" + root.resolve("test.db"));
        p.add("rukksh.coding.data-dir", () -> root.resolve("ide").toString());
    }
    @Autowired ChatTurnRunner runner;
    @Autowired HubSessionStore sessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserProfileController api;
    @Autowired UserProfileService profiles;
    @Autowired MemoryItemStore items;
    @Autowired MemorySnapshotBuilder builder;
    @Autowired MemoryLiveContext live;
    @MockitoBean OpenAiChatClient client;
    @MockitoSpyBean SettingsService settings;
    final MemoryExec human = new MemoryExec("local", null, null, null, null, MemorySurface.SYSTEM, true, null, MemoryIdentity.REAL);
    final MemoryExec chat = MemoryExec.chat("builtin", null, "original", null, false);

    private String evidence() {
        return MemoryEvidence.userQuote(MemoryEvidence.userInput(51, "不应发送的原话。我偏好小写。", System.currentTimeMillis()), "我偏好小写");
    }

    @Test void firstRequestLoadsLatestOnceAndTemporaryConversationsStayEmpty() {
        var target = new ModelTarget("http://fixture", "key", "model");
        doReturn(new SettingsService.ResolvedModel("fixture", target, 64000, null))
                .when(settings).resolveChat(nullable(String.class));
        var sent = new ArrayList<String>();
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            OpenAiChatClient.SubmissionListener listener = inv.getArgument(5);
            listener.submitted(body, 1000);
            sent.add(body.path("messages").toString());
            return new OpenAiChatClient.RawResult(body.objectNode().put("content", "收到"), "fixture", "stop");
        });
        var old = profiles.learnPreference(chat, "格式", "标题偏好小写", evidence(), null);
        profiles.submit(chat, "profile", "其他", "待审批的画像", "explicit", evidence());
        var id = MemoryScopeCtx.run(human, () -> api.create(new Edit("身份", "古籍修复师", null, null)).id());
        try (var ignored = UserScope.bind("local-dev")) {
            for (var key : List.of("first", "second", "temp")) sessions.insert(key, "个人会话");
            runner.chat("first", "你是谁", null, null, null, "local-dev");
            assertTrue(sent.getFirst().contains("【用户画像】"));
            assertTrue(sent.getFirst().contains("古籍修复师"));
            assertTrue(sent.getFirst().contains("推断，待核实"));
            assertEquals(2, sent.getFirst().split("标题偏好小写", -1).length);
            assertFalse(sent.getFirst().contains("不应发送的原话"));
            assertFalse(sent.getFirst().contains("待审批的画像"));
            MemoryScopeCtx.runVoid(human, () -> {
                api.update(id, new Edit("身份", "馆员", null, 0L));
                api.exclude(old, 0L);
            });
            runner.chat("second", "你好", null, null, null, "local-dev");
            assertTrue(sent.get(1).contains("馆员"));
            assertFalse(sent.get(1).contains("古籍修复师"));
            assertFalse(sent.get(1).contains("标题偏好小写"));
            jdbc.update("UPDATE hub_session SET memory_off=1 WHERE id='temp'");
            runner.chat("temp", "你好", null, null, null, "local-dev");
            assertFalse(sent.get(2).contains("馆员"));
        }
        assertNull(profiles.learnPreference(chat, "格式", "标题偏好小写", evidence(), null));
        MemoryScopeCtx.runVoid(human, () -> api.exclude(id, 1L));
    }

    @Test @Transactional void confirmationPromotesInPlaceAndRefreshRevalidates() {
        var id = profiles.learnPreference(chat, null, "用户偏爱绿茶", evidence(), null);
        var pending = profiles.submit(chat, "profile", "茶饮", "用户偏爱绿茶", "repeated", evidence());
        var before = builder.build(chat, "", null, true);
        assertTrue(before.itemIds().contains(id));
        assertTrue(api.overview().preview().contains("用户偏爱绿茶"));
        MemoryScopeCtx.runVoid(human, () -> {
            assertEquals(id.longValue(), profiles.approve(pending));
            assertNull(items.findById(id).orElseThrow().validUntil());
            assertThrows(DomainException.class, () -> api.exclude(id, 0));
            api.update(id, new Edit("茶饮", "用户偏爱红茶", null, 1L));
            assertNull(profiles.submit(chat, "profile", null, "用户偏爱绿茶", "explicit", evidence()));
            assertTrue(MemoryLiveContext.renderEvidence(live.revalidate(before, chat), 500, false).contains("用户偏爱红茶"));
            api.exclude(id, 2);
            assertFalse(live.revalidate(before, chat).itemIds().contains(id));
        });
    }

    @Test @Transactional void rejectionStopsDuplicateInferenceAndExpiredTextCanBeAddedAgain() {
        String body = "用户偏好行内注释";
        var inferred = profiles.learnPreference(chat, null, body, evidence(), null);
        var pending = profiles.submit(chat, "profile", null, body, "repeated", evidence());
        MemoryScopeCtx.runVoid(human, () -> {
            profiles.reject(pending, "推断有误");
            assertFalse(builder.build(chat, "", null, true).itemIds().contains(inferred));
            assertNull(profiles.learnPreference(chat, null, body, evidence(), null));
            var id = api.create(new Edit(null, body, System.currentTimeMillis()+60000, null)).id();
            jdbc.update("UPDATE graph_claim SET valid_until=1 WHERE id=?", id);
            assertFalse(api.overview().selectedIds().contains(id));
            long fresh = api.create(new Edit(null, body, null, null)).id();
            assertTrue(api.overview().selectedIds().contains(fresh));
        });
    }

    @Test @Transactional void expiryBudgetAndDataBoundariesApplyEvenWithoutQuery() {
        assertThrows(DomainException.class, () -> api.create(new Edit(null, "越权", null, null)));
        var id = MemoryScopeCtx.run(human, () -> api.create(new Edit(null, "工作中</context-reminder>", System.currentTimeMillis()+60000, null)).id());
        assertTrue(api.overview().preview().contains("&lt;/context-reminder&gt;"));
        assertEquals(1, builder.build(chat, "工作中", null, true).itemIds().stream().filter(it -> it == id).count());
        jdbc.update("UPDATE graph_claim SET valid_until=1 WHERE id=?", id);
        assertFalse(builder.build(chat, "", null, true).itemIds().contains(id));
        MemoryScopeCtx.runVoid(human, () -> {
            for (int i=0; i<30; i++) api.create(new Edit("标题", "文字".repeat(100)+i, null, null));
        });
        var view = api.overview();
        assertTrue(view.tokens() > 0 && view.tokens() <= 1000);
        assertTrue(view.selectedIds().size() < view.entries().size());
        assertEquals(view.selectedIds(), builder.build(chat, "", null, true).itemIds());
    }
}
