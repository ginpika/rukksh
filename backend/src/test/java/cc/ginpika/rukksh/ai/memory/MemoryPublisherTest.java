package cc.ginpika.rukksh.ai.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.TestSqliteDb;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.memory.store.MemoryHandoffStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryPromotionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryShareStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 发布 / 交接 / 提升的回归（memory-v6 §9.2 / §9.3）：收件箱按作用域拉取、状态机、提升凭据。
 */
class MemoryPublisherTest {

    private record Fixture(JdbcTemplate jdbc, MemoryItemStore items, MemoryPublisher publisher) {
    }

    private static Fixture fixture() {
        JdbcTemplate j = TestSqliteDb.jdbc();
        MemoryItemStore items = new MemoryItemStore(j);
        MemoryPublisher publisher = new MemoryPublisher(new MemoryShareStore(j), new MemoryHandoffStore(j),
                new MemoryPromotionStore(j), items);
        return new Fixture(j, items, publisher);
    }

    private static long agentItem(MemoryItemStore items, String agentId, String body) {
        return items.insert(
                new MemoryItemStore.Ownership(null, "AGENT", "AGENT", "L2", null, "s1", null, agentId),
                new MemoryItemStore.Governance(agentId, "inferred", "inferred", "normal",
                        MemoryIdentity.REAL),
                "method", "经验", body, 0.9, "auto", null, null);
    }

    private static MemoryExec exec(String agentId) {
        return new MemoryExec(null, agentId, null, "s1", null, MemorySurface.CHAT, false, null,
                MemoryIdentity.REAL);
    }

    @Test
    void handoffAppearsInInboxUntilAccepted() {
        Fixture f = fixture();
        long item = agentItem(f.items(), "a1", "并发 Bug 的解法");
        long[] ids = f.publisher().handoff(item, "agent", "a1", "交给后续处理");

        List<MemoryPublisher.InboxEntry> inbox = f.publisher().inbox(exec("a1"), 20);
        assertEquals(1, inbox.size(), "交接在我自己的收件箱里可发现");
        assertEquals(ids[1], inbox.get(0).handoffId());

        assertEquals(0, f.publisher().inbox(exec("a2"), 20).size(), "别的 Agent 收不到");
        f.publisher().move(ids[1], "accepted");
        assertEquals(0, f.publisher().inbox(exec("a1"), 20).size(), "accept 后不再出现在待接收");
    }

    @Test
    void humanInboxSeesEverything() {
        Fixture f = fixture();
        long item = agentItem(f.items(), "a1", "给谁都不清楚的交接");
        f.publisher().handoff(item, "agent", "a9", null);

        assertEquals(1, f.publisher().inbox(MemoryExec.system(null), 20).size(),
                "管理页（human）看全量待接收（T18）");
    }

    @Test
    void promoteRecordsProvenanceAndChangesLayer() {
        Fixture f = fixture();
        long item = agentItem(f.items(), "a1", "值得沉淀的经验");

        long promotionId = f.publisher().promote(item, "L4", 3, "复用三次");
        assertEquals("L2", f.items().findById(item).orElseThrow().layer(), "候选阶段不改条目");

        assertEquals(1, f.publisher().applyPromotion(promotionId));
        MemoryItemStore.ItemRow after = f.items().findById(item).orElseThrow();
        assertEquals("L4", after.layer());
        assertEquals(promotionId, after.promotedFrom(), "L4 有可追溯来源（I6）");
        assertTrue(f.publisher().promotionCandidates(10).isEmpty(), "落地后不再挂候选");
    }

    @Test
    void publishRejectsUnknownTargetKind() {
        Fixture f = fixture();
        long item = agentItem(f.items(), "a1", "内容");
        assertThrows(IllegalArgumentException.class,
                () -> f.publisher().publish(item, "galaxy", null, null));
    }
}
