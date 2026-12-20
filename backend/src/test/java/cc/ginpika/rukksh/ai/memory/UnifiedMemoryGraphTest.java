package cc.ginpika.rukksh.ai.memory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.core.util.VectorMath;
import cc.ginpika.rukksh.ai.knowledge.anchor.AnchorSeeder;
import cc.ginpika.rukksh.ai.knowledge.anchor.GraphAnchors;
import cc.ginpika.rukksh.ai.knowledge.store.GraphStore;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.*;
import cc.ginpika.rukksh.config.MemoryProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class UnifiedMemoryGraphTest {
    static final class Fixture implements AutoCloseable {
        final SingleConnectionDataSource ds=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
        final JdbcTemplate jdbc=new JdbcTemplate(ds);
        final MemoryGraphStore graph=new MemoryGraphStore(jdbc);
        final MemoryItemStore items=graph.claims();
        final GraphStore view=new GraphStore(jdbc,new ObjectMapper());
        Fixture() throws Exception { ScriptUtils.executeSqlScript(ds.getConnection(),new ClassPathResource("schema.sql"));jdbc.execute("PRAGMA foreign_keys=ON"); }
        long item(String body,String project,String agent,String session,String identity) {
            return items.insert(new MemoryItemStore.Ownership(null,project==null?"AGENT":"PROJECT",project==null?"AGENT":"PROJECT","L2",project,session,null,agent),
                    new MemoryItemStore.Governance(agent,"inferred","inferred","long",MemoryIdentity.valueOf(identity)),"method",body,body,0.9,"auto",null,null);
        }
        public void close() { ds.destroy(); }
    }
    static MemoryExec exec(String agent,String project,String session) {return MemoryExec.chat(agent,project,session,null,"turn",MemoryIdentity.REAL);}

    @Test void privateExtractionIsBoundBeforeRetrievalAndBeforeDeduplication() throws Exception {
        try (var f = new Fixture()) {
            var origin = exec("a",null,"origin");
            var debug = exec("a",null,"debug");
            var governance = new MemoryItemStore.Governance("a","inferred","inferred","normal",MemoryIdentity.REAL);
            var props = new MemoryProps();
            var vectors = new MemoryItemEmbeddingStore(f.jdbc);
            var reads = new MemoryItemRecall(f.items, vectors, mock(EmbeddingClient.class), props);
            var edit = new MemoryEditService(f.items, reads, new MemoryRevocationStore(f.jdbc), null);
            String text = "海岛剧本蓝色灯塔";
            var owner = MemoryExtractor.ownershipFor(origin, "project");
            long id = MemoryScopeCtx.run(origin, () -> f.items.insert(owner, governance, "project", text,
                    text, 1, "explicit", null, MemoryEvidence.ref("chat_message",880,text)));
            assertTrue(reads.recall(debug, text, null, 8).isEmpty(), "同一 Agent 的其他会话不能召回剧情");
            assertTrue(f.items.historicalById(debug,id).isEmpty());
            assertFalse(edit.update(debug,id,null,null,"串改").ok());
            assertFalse(edit.forget(debug,id,null,null).ok());
            assertThrows(IllegalArgumentException.class, () -> f.graph.evidence(debug,id,0,10));
            assertEquals(text,f.graph.evidence(origin,id,0,10).evidence().getFirst().payload());
            assertEquals(id,reads.recall(origin,text,null,8).getFirst().item().id());
            vectors.saveVersion(id,"m",new float[]{1,0},0);
            assertTrue(vectors.nearest(debug,null,"m",new float[]{1,0},8).isEmpty());
            assertEquals(1,vectors.nearest(origin,null,"m",new float[]{1,0},8).size());
            var sameBody = MemoryExtractor.ownershipFor(debug,"project");
            long second = f.items.insert(sameBody,governance,"project",text,text,1,"auto",null,null);
            assertEquals(second,f.items.visible(debug,null,5).getFirst().id());
            assertNotEquals(f.items.findById(id).orElseThrow().fingerprint(), f.items.findById(second).orElseThrow().fingerprint());
            assertNotEquals(MemoryVocabulary.retentionKey(f.items.findById(id).orElseThrow()),
                    MemoryVocabulary.retentionKey(f.items.findById(second).orElseThrow()));
            assertThrows(IllegalArgumentException.class, () -> MemoryScopeCtx.run(debug,
                    () -> f.items.insert(owner,governance,"fact","写入","错会话",1,"auto",null,null)));
        }
    }

    @Test void matchingTaskDoesNotOpenEventsFromAnotherConversation() throws Exception {
        try (var f = new Fixture()) {
            var origin = MemoryExec.chat("a",null,"origin",5L,null,MemoryIdentity.REAL);
            var debug = MemoryExec.chat("a",null,"debug",5L,null,MemoryIdentity.REAL);
            var events = new MemoryEventStore(f.jdbc);
            events.append(origin,"chat_message:1","chat","user",null,"原文","chat_message",1);
            f.graph.episode("chat_message:1","chat","user",null,"原文",origin,1);
            assertTrue(events.window(debug,null,null,null,null,null,10).isEmpty());
            assertTrue(f.graph.windowEpisodes(debug,null,null,null,null,null,10).isEmpty());
            assertEquals(1,events.window(origin,null,null,null,null,null,10).size());
            assertEquals(1,f.graph.windowEpisodes(origin,null,null,null,null,null,10).size());
            var fictional = MemoryExec.chat("a","p","origin",null,true);
            var own = MemoryExtractor.ownershipFor(fictional,"fact");
            assertEquals("L2",own.layer());
            assertEquals("origin",own.sessionId());
        }
    }

    @Test void restartingWithVisibleProfileNamesakePreservesBothEntities() throws Exception {
        try (var f = new Fixture()) {
            new AnchorSeeder(f.view);
            var anchor = f.view.byName("用户");
            long claim = f.items.insert(
                    new MemoryItemStore.Ownership(null, "USER", "USER_PROFILE", "L1", null, null, null, null),
                    new MemoryItemStore.Governance(null, "manual", "explicit", "long", MemoryIdentity.REAL),
                    "profile", "偏好", "用户喜欢茶", 1, "manual", null, null);
            f.items.attachTriples(claim, new ObjectMapper().readTree(
                    "[{\"subject\":\"用户\",\"predicate\":\"喜欢\",\"object\":\"茶\"}]"));
            var before = f.view.lookup(List.of("用户"), 10);
            assertEquals(2, before.size());
            new AnchorSeeder(f.view);
            assertEquals(List.of(anchor), f.view.entitiesByType(GraphAnchors.TYPE, 10));
            assertEquals(new HashSet<>(before), new HashSet<>(f.view.lookup(List.of("用户"), 10)));
            assertThrows(IllegalArgumentException.class, () -> f.view.byName("用户"));
        }
    }

    @Test void missingAnchorIsCreatedSeparatelyFromExplicitNamesake() throws Exception {
        try (var f = new Fixture()) {
            f.view.upsertEntity("PERSON", List.of(), "用户", List.of(), "同名人物", "person:1");
            var other = f.view.byName("用户");
            new AnchorSeeder(f.view).seed();
            assertEquals(other, f.view.byName(other.id()));
            var anchors = f.view.entitiesByType(GraphAnchors.TYPE, 10);
            assertEquals(1, anchors.size());
            assertNotEquals(other.id(), anchors.getFirst().id());
            assertEquals("用户", anchors.getFirst().name());
        }
    }

    @Test void importedDefaultIdentityGetsOnlyTheAnchorTag() throws Exception {
        try (var f = new Fixture()) {
            f.view.upsertEntity("PERSON", "用户", List.of("原别名"), "原摘要");
            var imported = f.view.byName("用户");
            f.view.upsertEntity("PERSON", List.of(), "用户", List.of(), null, "person:2");
            new AnchorSeeder(f.view);
            var updated = f.view.byName(imported.id());
            assertEquals(List.of(updated), f.view.entitiesByType(GraphAnchors.TYPE, 10));
            assertEquals(imported.type(), updated.type());
            assertEquals(imported.aliases(), updated.aliases());
            assertEquals(imported.summary(), updated.summary());
        }
    }

    @Test void defaultKnowledgeGraphOpensAtMostConnectedEntity() throws Exception {
        try (var f = new Fixture()) {
            var admin = f.view.administrativeView();
            for (String name : List.of("A", "B", "C")) admin.upsertEntity("CONCEPT", name, List.of(), null);
            String hub = admin.byName("C").id();
            admin.upsertRelation(hub, "uses", admin.byName("A").id(), null);
            admin.upsertRelation(admin.byName("B").id(), "uses", hub, null);
            assertEquals(hub, admin.hubs(1).getFirst().id());
        }
    }

    @Test void memoryTopologyKeepsClaimAndEndpointIdsWithoutRevivingWithdrawnRelations() throws Exception {
        try (var f = new Fixture()) {
            long first = f.item("first", "p", "a", "s", "REAL");
            long second = f.item("other", "q", "a", "s2", "REAL");
            var triples = new ObjectMapper().readTree("[{\"subject\":\"service\",\"predicate\":\"uses\",\"object\":\"database\"}]");
            f.items.attachTriples(first, triples);
            f.items.attachTriples(second, triples);
            f.view.upsertEntity("CONCEPT", "isolated", List.of(), null);
            var admin = f.view.administrativeView();
            assertThrows(IllegalStateException.class, f.view::topology);
            var graph = admin.topology();
            assertEquals(5, graph.nodes().size());
            assertEquals(2, graph.edges().size());
            assertNull(graph.edges().getFirst().sourceClaim());
            assertEquals(2, graph.edges().stream().map(GraphStore.Link::from).distinct().count());
            f.items.setStatus(first, "revoked");
            var edge = admin.topology().edges().getFirst();
            assertEquals(1, admin.topology().edges().size());
            assertEquals(second, edge.claimId());
            assertEquals("uses", edge.predicate());
            f.jdbc.update("UPDATE graph_entity SET retired=1 WHERE id=?", edge.to());
            assertTrue(admin.topology().edges().isEmpty());
        }
    }

    @Test void galaxyWorkPagesKeepClosedAndDistilledRowsAcrossUpdates() throws Exception {
        try (var f = new Fixture()) {
            var store = new MemoryWorkStore(f.jdbc);
            long a = store.add("s", null, "a", null, "progress", null, "one", null, null, 1L);
            long b = store.add("s", null, "a", null, "tool_result", null, "two", null, null, null);
            store.setStatus(b, "closed");
            var page = store.observedBefore(0, 1);
            assertEquals("closed", page.getFirst().status());
            store.setStatus(a, "distilled");
            assertEquals("distilled", store.observedBefore(page.getFirst().id(), 1).getFirst().status());
            assertTrue(store.observedBefore(a, 1).isEmpty());
        }
    }

    @Test void oldestFactRemainsSearchableAmongOneHundredThousandNewerFacts() throws Exception {
        try(var f=new Fixture()) {
            long target=f.item("orbital-protocol","p","a",null,"REAL");
            f.jdbc.update("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<100000) "
                    +"INSERT INTO graph_claim(scope,body,title,valid_from,created_at,updated_at,owner,domain,layer,project_id,agent_id,status,version,identity) "
                    +"SELECT 'method','irrelevant payload '||n,'noise',1,1,1,'PROJECT','PROJECT','L2','p','a','active',0,'REAL' FROM seq");
            var vectors=new MemoryItemEmbeddingStore(f.jdbc);
            vectors.saveVersion(target,"m",new float[]{1,0},0);
            f.jdbc.update("INSERT INTO memory_item_embedding(item_id,model,dim,vec,updated_at,item_version) SELECT id,'m',2,?,1,0 FROM graph_claim WHERE id<>?",VectorMath.encode(new float[]{0,1}),target);
            var embedding=mock(EmbeddingClient.class);when(embedding.configured()).thenReturn(true);when(embedding.model()).thenReturn("m");when(embedding.embed(anyString())).thenReturn(Optional.of(new float[]{1,0}));
            long start=System.nanoTime();
            var hits=new MemoryItemRecall(f.items,vectors,embedding,new MemoryProps()).recall(exec("a","p","s"),"old semantic fact",null,6);
            assertEquals(target,hits.getFirst().item().id());
            when(embedding.configured()).thenReturn(false);
            assertEquals(target,new MemoryItemRecall(f.items,vectors,embedding,new MemoryProps()).recall(exec("a","p","s"),"orbital-protocol",null,6).getFirst().item().id());
            System.out.println("graph-memory scale check: 100001 claims; semantic + lexical recall ms="+(System.nanoTime()-start)/1_000_000);
        }
    }

    @Test void graphTraversalAndRecallShareStatementStatusAndPermissions() throws Exception {
        try(var f=new Fixture()) {
            long id=f.item("database deployment","p","a",null,"REAL");
            f.items.attachTriples(id,new ObjectMapper().readTree("[{\"subject\":\"service\",\"predicate\":\"uses\",\"object\":\"PostgreSQL\"}]"));
            MemoryScopeCtx.runVoid(exec("a","p","s"),()->{
                var service=f.view.lookup(List.of("service"),10).getFirst();
                assertEquals(1,f.view.edgesTouching(List.of(service.id())).size());
                assertFalse(f.graph.related(exec("a","p","s"),List.of(id),10).isEmpty());
            });
            MemoryScopeCtx.runVoid(exec("b","other","s2"),()->assertTrue(f.view.lookup(List.of("service"),10).isEmpty()));
            f.items.setStatus(id,"revoked");
            MemoryScopeCtx.runVoid(exec("a","p","s"),()->assertTrue(f.view.lookup(List.of("service"),10).isEmpty()));
        }
    }

    @Test void namesAreScopedAndFictionDoesNotLeakIntoRealMemory() throws Exception {
        try(var f=new Fixture()) {
            MemoryScopeCtx.runVoid(exec("a","p","s1"),()->f.view.upsertEntity("PERSON","Alex",List.of(),"first person"));
            String first=MemoryScopeCtx.run(exec("a","p","s1"),()->f.view.byName("Alex").id());
            MemoryScopeCtx.runVoid(exec("a","q","s2"),()->f.view.upsertEntity("PERSON","Alex",List.of(),"other person"));
            String second=MemoryScopeCtx.run(exec("a","q","s2"),()->f.view.byName("Alex").id());
            assertNotEquals(first,second);
            long fictional=f.item("fictional secret","p","a",null,"FICTION");
            assertTrue(f.items.visibleById(exec("a","p","s1"),fictional).isEmpty());
        }
    }

    @Test void duplicateDocumentFactsAccumulateEvidenceAndSurviveOneSourceRemoval() throws Exception {
        try(var f=new Fixture()) {
            f.jdbc.update("INSERT INTO chunks(id,uuid,source,content,created_at) VALUES(1,'c1','test','first original source',1),(2,'c2','test','second original source',2)");
            f.view.upsertEntity("PROJECT","service",List.of(),null);f.view.upsertEntity("CONCEPT","database",List.of(),null);
            String s=f.view.byName("service").id(),o=f.view.byName("database").id();
            assertEquals(1,f.view.upsertRelation(s,"uses",o,1L));assertEquals(0,f.view.upsertRelation(s,"uses",o,2L));
            long claim=f.view.edgesTouching(List.of(s)).getFirst().claimId();
            assertEquals(2,f.graph.evidence(MemoryExec.system(null),claim,0,20).evidence().stream().filter(e->e.sourceRef().startsWith("chunk:")).count());
            f.view.deleteRelationsByChunk(1);assertEquals(1,f.view.edgesTouching(List.of(s)).size());
            f.view.deleteRelationsByChunk(2);assertTrue(f.view.edgesTouching(List.of(s)).isEmpty());
            assertEquals("revoked",f.items.findById(claim).orElseThrow().status());
        }
    }

    @Test void userAnchorCannotBypassProfileApproval() throws Exception {
        try(var f=new Fixture()) {
            f.view.upsertEntity("ANCHOR","用户",List.of(),null);f.view.upsertEntity("CONCEPT","coffee",List.of(),null);
            String user=f.view.byName("用户").id(),coffee=f.view.byName("coffee").id();
            MemoryScopeCtx.runVoid(exec("a",null,"s"),()->{
                assertThrows(IllegalArgumentException.class,()->f.view.upsertRelation(user,"likes",coffee,null));
                assertThrows(IllegalArgumentException.class,()->f.view.upsertEntity("ANCHOR","用户",List.of(),"unapproved preference"));
            });
        }
    }

    @Test void sharingAFactDoesNotShareTheFullPrivateConversation() throws Exception {
        try(var f=new Fixture()) {
            long claim=f.item("use connection pooling",null,"a","s1","REAL");
            String raw=f.graph.episode("chat_message:1","private unrelated details",MemoryExec.chat("a",null,"s1",5L,null,MemoryIdentity.REAL),1);
            f.graph.support(claim,raw);
            new MemoryShareStore(f.jdbc).publish(claim,"AGENT","a",null,"agent","b",null);
            var evidence=f.graph.evidence(exec("b",null,"s2"),claim,0,8).evidence().getFirst();
            assertFalse(evidence.readable());assertEquals("",evidence.payload());
            var sameTask = MemoryExec.chat("b",null,"s2",5L,null,MemoryIdentity.REAL);
            assertFalse(f.graph.evidence(sameTask,claim,0,8).evidence().getFirst().readable());
            assertEquals("private unrelated details",f.graph.evidence(exec("a",null,"s1"),claim,0,8).evidence().getFirst().payload());
        }
    }

    @Test void durableJobsPreserveLongEndingsRetryAndFenceOldWorkers() throws Exception {
        try(var f=new Fixture()) {
            var jobs=new MemoryIngestStore(f.jdbc,f.graph);
            String text="prefix"+" x".repeat(14000)+"IMPORTANT ENDING";
            String group=jobs.enqueue(exec("a",null,"s"),text,MemoryEvidence.ref("chat_message",1,"source"),true,0);
            var first=jobs.claim(group,2);assertFalse(first.isEmpty());
            f.jdbc.update("UPDATE graph_ingest_job SET lease_until=0 WHERE state='running'");
            var restarted=new MemoryIngestStore(f.jdbc,f.graph);var recovered=restarted.claim(group,2);
            var gate=new MemoryRetractionStore(f.jdbc,f.items,new MemoryCandidateStore(f.jdbc));
            assertFalse(gate.current("[{\"ref\":\"graph_job:"+first.getFirst().id()+":"+first.getFirst().token()+"\"}]"));
            assertTrue(gate.current("[{\"ref\":\"graph_job:"+recovered.getFirst().id()+":"+recovered.getFirst().token()+"\"}]"));
            jobs.complete(first,true,null);
            assertEquals(0,f.jdbc.queryForObject("SELECT count(*) FROM graph_ingest_job WHERE state='done'",Integer.class));
            restarted.complete(recovered,false,"model unavailable");
            assertTrue(f.jdbc.queryForObject("SELECT count(*) FROM graph_ingest_job WHERE state='pending'",Integer.class)>0);
            assertEquals(text,f.jdbc.queryForObject("SELECT payload FROM graph_episode WHERE source_ref LIKE 'ingest:%'",String.class));
            assertTrue(f.jdbc.queryForObject("SELECT count(*) FROM graph_episode WHERE source_ref LIKE 'window:%' AND payload LIKE '%IMPORTANT ENDING'",Integer.class)>0);
        }
    }

    @Test void independentPreferencesCoexistAndRetractionReachesGraphChildren() throws Exception {
        try(var f=new Fixture()) {
            long source=f.item("source fact",null,"a",null,"REAL");
            var edges=new MemoryEdgeStore(f.jdbc);
            edges.add(null,"AGENT",null,"a","user","likes","Java",0.9,null,source);
            edges.add(null,"AGENT",null,"a","user","likes","Python",0.9,null,source);
            assertEquals(2,edges.activeBySubject("AGENT",null,"a","user").size());
            edges.invalidateBySourceItem(source);
            assertTrue(edges.activeBySubject("AGENT",null,"a","user").isEmpty());
        }
    }

    @Test void identicalPublicEndpointsHaveIndependentPrivateClaims() throws Exception {
        try(var f=new Fixture()) {
            f.view.upsertEntity("CONCEPT","public source",List.of(),null);f.view.upsertEntity("CONCEPT","public target",List.of(),null);
            String source=f.view.byName("public source").id(),target=f.view.byName("public target").id();
            MemoryScopeCtx.runVoid(exec("a","p","s1"),()->assertEquals(1,f.view.upsertRelation(source,"uses",target,null)));
            MemoryScopeCtx.runVoid(exec("b","q","s2"),()->{
                assertTrue(f.view.edgesTouching(List.of(source)).isEmpty());
                assertEquals(1,f.view.upsertRelation(source,"uses",target,null));
                assertEquals(1,f.view.edgesTouching(List.of(source)).size());
            });
            MemoryScopeCtx.runVoid(exec("a","p","s1"),()->assertEquals(1,f.view.edgesTouching(List.of(source)).size()));
        }
    }

    @Test void rewindRetractsNodeMetadataAndCannotLeaveASecondMemoryInGraphProperties() throws Exception {
        try(var f=new Fixture()) {
            var scope=MemoryExec.chat("a","p","s",7L,"turn",MemoryIdentity.REAL);
            MemoryScopeCtx.runVoid(scope,()->f.view.upsertEntity("PERSON","private person",List.of(),"private description"));
            MemoryScopeCtx.runVoid(scope,()->assertEquals("private description",f.view.byName("private person").summary()));
            var retraction=new MemoryRetractionStore(f.jdbc,f.items,new MemoryCandidateStore(f.jdbc));
            org.springframework.test.util.ReflectionTestUtils.setField(retraction,"graph",f.graph);
            retraction.retractChat("s",List.of(),List.of(7L),List.of("turn"),0);
            MemoryScopeCtx.runVoid(scope,()->assertNull(f.view.byName("private person")));
        }
    }

    @Test void sourcePlaceholdersResolveToOriginalTextWithoutChangingTheFact() throws Exception {
        try(var f=new Fixture()) {
            long claim=f.item("derived statement",null,"a",null,"REAL");
            f.items.attachEvidence(claim,MemoryEvidence.ref("task",17,null));
            f.graph.episode("task:17","original complete execution result",exec("a",null,"s"),System.currentTimeMillis());
            var evidence=f.graph.evidence(MemoryExec.system(null),claim,0,20).evidence();
            assertEquals(1,evidence.size());assertEquals("original complete execution result",evidence.getFirst().payload());
            assertEquals("derived statement",f.items.findById(claim).orElseThrow().body());
        }
    }

    @Test void resettingDerivedMemoryPreservesCanonicalProjectDocumentBodies() throws Exception {
        try(var f=new Fixture()) {
            f.jdbc.update("INSERT INTO project(id,name,created_at,updated_at) VALUES('p','project',1,1)");
            var documents=new cc.ginpika.rukksh.project.ProjectKnowledgeStore(f.jdbc);
            documents.save("p","overview",new cc.ginpika.rukksh.project.ProjectKnowledgeStore.Write("overview","current state","durable project body",0,false),null,"owner");
            long discarded = f.item("discard derived memory",null,"a",null,"REAL");
            long retained = f.jdbc.queryForObject("SELECT id FROM graph_claim WHERE source_kind='project_document'", Long.class);
            var embeddings = new MemoryItemEmbeddingStore(f.jdbc);
            embeddings.save(discarded, "m", new float[]{1});
            embeddings.save(retained, "m", new float[]{2});
            f.items.clearAll();
            assertEquals("durable project body",documents.read("p","overview",null).content());
            assertEquals(1,f.jdbc.queryForObject("SELECT count(*) FROM graph_claim",Integer.class));
            assertEquals(Set.of(retained), embeddings.byItemIds("m", List.of(discarded, retained)).keySet());
            assertTrue(f.jdbc.queryForList("PRAGMA foreign_key_check").isEmpty());
        }
    }

    @Test void deletingClaimRemovesDependentsAndKeepsCanonicalProjectDocument() throws Exception {
        try (var f = new Fixture()) {
            long claim = f.item("discard derived memory", null, "a", null, "REAL");
            new MemoryItemEmbeddingStore(f.jdbc).save(claim, "m", new float[]{1});
            new MemoryShareStore(f.jdbc).publish(claim, "AGENT", "a", null, "agent", "b", null);
            new MemoryHandoffStore(f.jdbc).offer(claim, "agent", "b", null);
            f.jdbc.update("""
                    INSERT INTO memory_edge(id,owner,subject,predicate,object,learned_at,source_item,created_at)
                    VALUES('legacy-edge','AGENT','subject','relates','object',1,?,1)
                    """, claim);
            f.jdbc.update("INSERT INTO project(id,name,created_at,updated_at) VALUES('p','project',1,1)");
            f.jdbc.update("""
                    INSERT INTO project_document(project_id,doc_key,version,kind,title,content,graph_claim_id,author,updated_at)
                    VALUES('p','legacy',1,'overview','title','durable project body',?,'author',1),
                          ('p','linked',1,'overview','title','',?,'author',1)
                    """, claim, claim);

            assertEquals(1, f.items.delete(claim));
            assertTrue(f.items.findById(claim).isEmpty());
            assertEquals(0, f.jdbc.queryForObject("SELECT count(*) FROM memory_share", Integer.class));
            assertEquals(0, f.jdbc.queryForObject("SELECT count(*) FROM memory_handoff", Integer.class));
            assertNull(f.jdbc.queryForObject("SELECT source_item FROM memory_edge WHERE id='legacy-edge'", Long.class));
            var documents = new cc.ginpika.rukksh.project.ProjectKnowledgeStore(f.jdbc);
            assertEquals("durable project body", documents.read("p", "legacy", null).content());
            assertEquals("discard derived memory", documents.read("p", "linked", null).content());
            assertEquals(0, f.jdbc.queryForObject("SELECT count(*) FROM project_document WHERE graph_claim_id IS NOT NULL", Integer.class));
            assertTrue(f.jdbc.queryForList("PRAGMA foreign_key_check").isEmpty());
        }
    }

    @Test void resettingKnowledgeRemovesItsClaimEmbeddingsAndKeepsPersonalClaims() throws Exception {
        try (var f = new Fixture()) {
            String source = f.view.upsertEntity("CONCEPT", List.of(), "source", List.of(), null, null);
            String target = f.view.upsertEntity("CONCEPT", List.of(), "target", List.of(), null, null);
            f.view.upsertRelation(source, "RELATES", target, null);
            long knowledge = f.view.edgesTouching(List.of(source)).getFirst().claimId();
            long personal = f.item("private memory", null, "a", null, "REAL");
            var embeddings = new MemoryItemEmbeddingStore(f.jdbc);
            embeddings.save(knowledge, "m", new float[]{1});
            embeddings.save(personal, "m", new float[]{2});

            f.view.clearAll();

            assertTrue(f.items.findById(knowledge).isEmpty());
            assertTrue(f.items.findById(personal).isPresent());
            assertEquals(Set.of(personal), embeddings.byItemIds("m", List.of(knowledge, personal)).keySet());
            assertTrue(f.jdbc.queryForList("PRAGMA foreign_key_check").isEmpty());
        }
    }

    @Test void homonymsInsideOneNamespaceRequireExplicitIdentityInsteadOfMerging() throws Exception {
        try(var f=new Fixture()) {
            String first=f.view.upsertEntity("PERSON",List.of(),"Alex",List.of(),"first Alex","person:1");
            String second=f.view.upsertEntity("PERSON",List.of(),"Alex",List.of(),"second Alex","person:2");
            assertNotEquals(first,second);assertEquals(2,f.view.lookup(List.of("Alex"),10).size());
            assertThrows(IllegalArgumentException.class,()->f.view.byName("Alex"));
            assertThrows(IllegalArgumentException.class,()->f.view.upsertEntity("PERSON","Alex",List.of(),"ambiguous update"));
            assertEquals("first Alex",f.view.byName(first).summary());
            assertEquals(first,f.view.upsertEntity("PERSON",List.of(),"Alex",List.of(),"first Alex updated","person:1"));
            assertEquals("second Alex",f.view.byName(second).summary());
        }
    }

    @Test void sharingARelationDoesNotLeakPrivateAliasesThroughSearch() throws Exception {
        try(var f=new Fixture()) {
            var owner=exec("a","p","s1");var receiver=exec("b","p","s2");
            String source=MemoryScopeCtx.run(owner,()->{
                f.view.upsertEntity("PERSON","Alex",List.of("secret-nickname"),"private summary");
                f.view.upsertEntity("CONCEPT","database",List.of(),null);
                String id=f.view.byName("Alex").id();f.view.upsertRelation(id,"uses",f.view.byName("database").id(),null);return id;
            });
            long claim=MemoryScopeCtx.run(owner,()->f.view.edgesTouching(List.of(source)).getFirst().claimId());
            new MemoryShareStore(f.jdbc).publish(claim,"PROJECT","a","p","agent","b",null);
            MemoryScopeCtx.runVoid(receiver,()->{
                assertTrue(f.view.lookup(List.of("secret-nickname"),10).isEmpty());
                assertNull(f.view.byName(source).aliases());assertNull(f.view.byName(source).summary());
                assertEquals(1,f.view.edgesTouching(List.of(source)).size());
            });
        }
    }

    @Test void quarantinedLegacyKnowledgeHasAnExplicitVersionedReviewPath() throws Exception {
        try(var f=new Fixture()) {
            f.view.upsertEntity("CONCEPT","source",List.of(),null);f.view.upsertEntity("CONCEPT","target",List.of(),null);
            String source=f.view.byName("source").id(),target=f.view.byName("target").id();f.view.upsertRelation(source,"uses",target,null);
            long claim=f.view.edgesTouching(List.of(source)).getFirst().claimId();f.items.markConflicted(claim);
            assertTrue(f.view.edgesTouching(List.of(source)).isEmpty());
            f.graph.reviewLegacy(claim,0,true,"已人工核对原始资料");
            assertEquals(1,f.view.edgesTouching(List.of(source)).size());
            assertThrows(IllegalArgumentException.class,()->f.graph.reviewLegacy(claim,0,true,"重复提交"));
            assertTrue(f.graph.evidence(MemoryExec.system(null),claim,0,20).evidence().stream().anyMatch(e->e.sourceRef().startsWith("human_review:")));
        }
    }
}
