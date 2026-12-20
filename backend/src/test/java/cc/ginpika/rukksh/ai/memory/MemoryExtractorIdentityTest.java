package cc.ginpika.rukksh.ai.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ginpika.rukksh.TestSqliteDb;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;

class MemoryExtractorIdentityTest {

    @ParameterizedTest
    @EnumSource(value = MemoryIdentity.class, names = {"FICTION", "PROJECT_PREF"})
    void extractsWithinIdentityAndAuditsRealUpdatesAsAgent(MemoryIdentity identity) {
        var ds = TestSqliteDb.dataSource();
        try {
            var jdbc = new JdbcTemplate(ds);
            var items = new MemoryGraphStore(jdbc).claims();
            var candidates = new MemoryCandidateStore(jdbc);
            var revocations = new MemoryRevocationStore(jdbc);
            var settings = mock(SettingsService.class);
            var chat = mock(OpenAiChatClient.class);
            var embeddings = mock(MemoryItemEmbeddingWriter.class);
            var profiles = new UserProfileService(candidates, revocations, items, embeddings);
            when(settings.chatModel()).thenReturn(new ModelTarget("http://stub", "key", "model"));
            var extractor = new MemoryExtractor(new MemoryProps(), settings, chat, new ObjectMapper(),
                    items, embeddings, profiles, revocations, new MemoryRetractionStore(jdbc, items, candidates));
            var own = new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p", "real", null, "a");
            String body = "真实项目的主数据库使用 PostgreSQL";
            long id = items.insert(own, new MemoryItemStore.Governance("a", "inferred", "inferred", "normal", MemoryIdentity.REAL),
                    "fact", "主数据库", body, 0.9, "auto", null, null);
            var original = items.findById(id).orElseThrow();
            when(chat.chat(any(), anyList(), eq("memory-consolidate"))).thenReturn(completion(
                    "{\"action\":\"UPDATE\",\"target_id\":" + id + ",\"merged_body\":\"已确认的数据库细节\"}"));
            when(chat.chat(any(), anyList(), eq("memory-extract"))).thenReturn(completion("""
                    [{"scope":"fact","title":"主数据库","body":"真实项目的主数据库使用 PostgreSQL","confidence":0.9},
                     {"scope":"fact","title":"主数据库","body":"剧情中的主数据库使用 MySQL","confidence":0.9}]
                    """));

            var otherScope = MemoryExec.chat("a", "p", "other", null, "other-turn", identity);
            assertTrue(extractor.extractConversationAsync(otherScope, "创作场景", false,
                    MemoryEvidence.ref("chat_message", 1, "创作场景")).join());
            verify(chat, never()).chat(any(), anyList(), eq("memory-consolidate"));
            var realAfter = items.findById(id).orElseThrow();
            assertEquals(original.body(), realAfter.body());
            assertEquals(original.version(), realAfter.version());
            assertEquals(original.sourceRefs(), realAfter.sourceRefs());
            assertEquals("active", realAfter.status());
            assertTrue(items.listAll().stream().anyMatch(item -> identity.name().equals(item.identity())
                    && item.body().contains("剧情中的主数据库")));

            when(chat.chat(any(), anyList(), eq("memory-extract"))).thenReturn(completion("""
                    [{"scope":"fact","title":"主数据库","body":"真实项目主数据库改用 PostgreSQL 17","confidence":0.9}]
                    """));
            var realScope = MemoryExec.chat("a", "p", "real", null, "real-turn", MemoryIdentity.REAL);
            assertTrue(extractor.extractConversationAsync(realScope, "真实更新", false,
                    MemoryEvidence.ref("chat_message", 2, "真实更新")).join());
            assertEquals("已确认的数据库细节", items.findById(id).orElseThrow().body());
            var revision = new MemoryRevisionStore(jdbc).byItem(id, 10).getFirst();
            assertEquals("update", revision.op());
            assertEquals("AGENT", revision.actorKind());
            assertEquals("real-turn", revision.turnId());
        } finally {
            ds.destroy();
        }
    }

    private static OpenAiChatClient.Completion completion(String content) {
        return new OpenAiChatClient.Completion(content, null, null);
    }
}
