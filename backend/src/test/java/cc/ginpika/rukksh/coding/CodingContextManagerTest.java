package cc.ginpika.rukksh.coding;

import cc.ginpika.rukksh.coding.context.CodingContextManager;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.stats.CodingUsageScope;
import cc.ginpika.rukksh.stats.TokenUsageService;
import cc.ginpika.rukksh.stats.store.TokenUsageStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CodingContextManagerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final SingleConnectionDataSource db = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final CodingStore store = new CodingStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(db)), json);
    private final TokenUsageStore ledger = new TokenUsageStore(jdbc);
    private final TokenUsageService usage = new TokenUsageService(ledger);
    private final ModelTarget target = new ModelTarget("https://example.org/v1", "private-key", "fixture");
    private CodingContextManager manager;
    private Run run;

    @BeforeEach void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql"),new ClassPathResource("coding/schema.sql")).execute(db);
        var settings = mock(SettingsService.class);
        when(settings.resolveChat("m")).thenReturn(new SettingsService.ResolvedModel("m", target, 64000, 4096));
        manager = new CodingContextManager(store,json,usage,settings);
        var repo = store.register("alice","example","/demo",null,null);
        run = store.create("alice",new StartRun(repo.id(),"goal","m",Mode.EDIT,Runner.WORKSPACE,0),0);
        store.event(run.id(),"model.selected",Map.of("contextWindow",32000,"model","fixture","toolTokens",432,"inputBudget",26000));
        var messages = json.createArrayNode();
        messages.addObject().put("role","system").put("content","private system");
        messages.addObject().put("role","user").put("content","keep this goal");
        for (int i=0;i<4;i++) {
            messages.addObject().put("role","assistant").putArray("tool_calls").addObject().put("id","call"+i);
            messages.addObject().put("role","tool").put("tool_call_id","call"+i).put("content","secret data ".repeat(1500));
        }
        messages.addObject().put("role","assistant").put("content","recent answer");
        store.checkpoint(run.id(),messages,4);
        store.phase(run.id(),"COMPLETED",null);
        run = store.run(run.id(),"alice");
    }
    @AfterEach void close() { db.destroy(); }

    @Test void previewAndApplyPreserveTailGoalAndSessionWithoutRewritingHistory() throws Exception {
        var before = manager.inspect(run,false);
        assertTrue(before.reclaimableTokens()>1000);
        assertEquals(32000,before.windowTokens());
        assertEquals(432,before.toolTokens());
        assertEquals(before.systemTokens()+before.dialogueTokens()+before.resultTokens()+432,before.usedTokens());
        assertFalse(json.writeValueAsString(before).matches(".*(private|secret|example.org).*"));
        manager.compact(run,false,before.revision());
        String next = store.messages(run.id());
        assertEquals(next,store.inheritedMessages(run.id()));
        assertTrue(next.contains("keep this goal") && next.contains("context-compaction") && next.contains("recent answer"));
        assertTrue(next.contains("call3") && !next.contains("call0"));
        Run latest = store.run(run.id(),"alice");
        assertEquals(before.usedTokens()-before.reclaimableTokens(),manager.inspect(latest,false).usedTokens());
        assertThrows(DomainException.class,()->manager.compact(latest,false,before.revision()));
        assertEquals("COMPLETED",latest.status());
    }

    @Test void refusesBusyManagedOrHistoricalAndRollsBackAStaleSession() {
        assertThrows(DomainException.class,()->manager.compact(run,true,run.updatedAt()));
        jdbc.update("UPDATE coding_run SET request_key='work:job'");
        assertThrows(DomainException.class,()->manager.compact(run,false,run.updatedAt()));
        jdbc.update("UPDATE coding_run SET request_key=NULL");
        String old = store.messages(run.id());
        jdbc.update("UPDATE coding_session SET messages='[]'");
        assertThrows(DomainException.class,()->manager.compact(run,false,run.updatedAt()));
        assertEquals(old,store.messages(run.id()));
        store.create("alice",new StartRun(run.repositoryId(),"next","m",Mode.EDIT,Runner.WORKSPACE,0,run.sessionId()),0);
        assertThrows(DomainException.class,()->manager.compact(run,false,run.updatedAt()));
    }

    @Test void aggregatesAllTurnsButNeverOtherUsersOrDuplicateBudgets() {
        var other = store.create("alice",new StartRun(run.repositoryId(),"other","m",Mode.EDIT,Runner.WORKSPACE,0),0);
        var next = store.create("alice",new StartRun(run.repositoryId(),"next","m",Mode.EDIT,Runner.WORKSPACE,0,run.sessionId()),0);
        var two = new BigDecimal("2");
        ledger.savePrice(target.baseUrl(),target.model(),0,"CNY",two,two,BigDecimal.ONE);
        store.event(run.id(),"budget.updated",Map.of("promptTokens",3,"completionTokens",4,"totalTokens",100000));
        store.event(run.id(),"budget.updated",Map.of("usageLinked",true,"promptTokens",100,"completionTokens",20));
        var sample = TokenUsageService.Usage.reported(100L,20L,120L,false,20L,0L,0L);
        try (var root = CodingUsageScope.bind(run.id())) {
            usage.record("coding",target,sample,"success");
            try (var unrelated = CodingUsageScope.bind(other.id())) { usage.record("coding",target,sample,"success"); }
            usage.record("coding-subagent",target,sample,"success");
        }
        assertNull(CodingUsageScope.current());
        try (var scope = CodingUsageScope.bind(next.id())) {
            usage.record("coding",target,sample,"success");
            usage.record("coding",target,sample.partial(),"failed");
        }
        var total = usage.codingUsage("alice",run.sessionId()).totals();
        assertEquals(403,total.promptTokens());
        assertEquals(84,total.completionTokens());
        assertEquals(5,total.calls());
        assertEquals(2,total.unpricedCalls());
        assertEquals(0,new BigDecimal("0.00066").compareTo(total.costs().getFirst().amount()));
        assertEquals(0,usage.codingUsage("bob",run.sessionId()).totals().calls());
    }
}
