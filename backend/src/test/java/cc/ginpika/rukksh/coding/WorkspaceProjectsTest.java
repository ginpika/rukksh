package cc.ginpika.rukksh.coding;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.agent.workspace.WorkspaceService;
import cc.ginpika.rukksh.ai.computer.terminal.ExecTarget;
import cc.ginpika.rukksh.ai.computer.terminal.TerminalService;
import cc.ginpika.rukksh.ai.computer.terminal.store.TerminalStore;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.coding.config.CodingProps;
import cc.ginpika.rukksh.coding.repository.CodingWorkspace;
import cc.ginpika.rukksh.coding.runner.WorkspaceCommands;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.coding.workspace.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class WorkspaceProjectsTest {
    private WorkspaceProjects projects;private TerminalStore terminals;private ExecTarget exec;private CodingStore store;
    private final ObjectMapper json=new ObjectMapper();
    private SingleConnectionDataSource source;
    private TerminalStore.TargetRow target(boolean enabled){return new TerminalStore.TargetRow("w1","Docker Dev","docker",enabled,"/workspace",60000L,40000,"[]","[]",null,"node:22","dev",null,null,null,null,"credential-must-not-leak",null,null,null,null,null,0,0);}
    @BeforeEach void setup(){
        source=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);var jdbc=new JdbcTemplate(source);
        new ResourceDatabasePopulator(new ClassPathResource("coding/schema.sql")).execute(source);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));store=new CodingStore(jdbc,tx,json);
        terminals=mock(TerminalStore.class);exec=mock(ExecTarget.class);when(exec.kind()).thenReturn("docker");
        when(terminals.targets()).thenReturn(List.of(target(true)));when(terminals.targetById("w1")).thenReturn(Optional.of(target(true)));
        when(exec.run(any(),anyString(),any())).thenReturn(new ExecTarget.ExecOutcome(0,"/workspace/app\n","",1,false,false));
        projects=new WorkspaceProjects(terminals,mock(WorkspaceService.class),List.of(exec),jdbc,tx,store,mock(CodingWorkspace.class),new CodingProps(),json);
    }
    @AfterEach void close(){source.destroy();}
    @Test void projectBindingsReuseWorkspaceAndAreOwned(){
        var request=new OpenProject("w1","app",null,false,null);var first=projects.open("alice",request);
        assertEquals(first.id(),projects.open("alice",request).id());assertEquals("app",first.directory());assertEquals("w1",first.workspaceId());
        assertEquals(1,projects.projects("alice").size());assertTrue(projects.projects("bob").isEmpty());assertThrows(Exception.class,()->projects.project("bob",first.id()));
        assertEquals("workspace://w1/app",store.repository(first.id(),"alice").path());
    }
    @Test void reopeningAfterWorkdirChangeUsesNewRootWithoutMovingHistory(@TempDir Path temp) throws Exception {
        Path opt = Files.createDirectory(temp.resolve("opt")).toRealPath();
        Path old = Files.createDirectory(opt.resolve("workspace"));
        var row = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(target(true));
        row.put("name", "doro").put("workdir", old.toString());
        when(terminals.targetById("w1")).thenReturn(Optional.of(json.treeToValue(row, TerminalStore.TargetRow.class)));
        when(exec.run(any(), anyString(), any())).thenAnswer(call -> {
            ExecTarget.ExecOptions options = call.getArgument(2);
            // Exercise the SSH/Docker workdir wrapper, using HostCommands for the timeout.
            String script = "timeout() { shift 3; \"$@\"; }\n"
                    + ExecTarget.wrap(options.workdir(), call.getArgument(1), options.timeoutMs());
            var result = cc.ginpika.rukksh.coding.runner.HostCommands.run(
                    List.of("sh", "-c", script), temp, 8, 4096);
            return new ExecTarget.ExecOutcome(result.exitCode(), result.stdout(), result.stderr(), 1, false, false);
        });
        var first = projects.open("alice", new OpenProject("w1", ".", null, false, "old-command"));
        var other = projects.open("bob", new OpenProject("w1", ".", null, false, null));
        Files.delete(old);
        var request = new OpenProject("w1", ".", null, false, null);
        assertThrows(DomainException.class, () -> projects.open("alice", request));
        assertFalse(projects.project("alice", first.id()).recentHidden());
        row.put("workdir", opt.toString());
        when(terminals.targetById("w1")).thenReturn(Optional.of(json.treeToValue(row, TerminalStore.TargetRow.class)));
        var current = projects.open("alice", request);
        assertEquals(opt.toString(), current.rootPath());
        assertTrue(current.enabled());
        assertNotEquals(first.id(), current.id());
        assertNull(current.validationCommand());
        assertEquals("NONE", projects.git("alice", current.id()).state());
        assertEquals(current.id(), projects.open("alice", request).id());
        assertEquals(old.toString(), projects.binding(first.id()).root());
        assertFalse(projects.project("alice", first.id()).enabled());
        assertThrows(DomainException.class, () -> projects.git("alice", first.id()));
        assertTrue(projects.project("alice", first.id()).recentHidden());
        assertFalse(projects.project("bob", other.id()).recentHidden());
        assertEquals(2, projects.projects("alice").size());
    }

    @Test void changedPhysicalRootAndConnectionAreIndependentEvenForTheSameRelativePath() throws Exception {
        var request = new OpenProject("w1", "app", null, false, null);
        var original = projects.open("alice", request);
        when(exec.run(any(), anyString(), any())).thenReturn(new ExecTarget.ExecOutcome(0, "/workspace/other\n", "", 1, false, false));
        var moved = projects.open("alice", request);
        assertNotEquals(original.id(), moved.id());
        assertEquals("/workspace/other", moved.rootPath());
        var changed = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(target(true));
        changed.put("hostWorkdir", "/srv/rebound");
        when(terminals.targetById("w1")).thenReturn(Optional.of(json.treeToValue(changed, TerminalStore.TargetRow.class)));
        var rebound = projects.open("alice", request);
        assertNotEquals(moved.id(), rebound.id());
        assertTrue(rebound.enabled());
        when(terminals.targetById("w1")).thenReturn(Optional.of(target(true)));
        assertEquals(moved.id(), projects.open("alice", request).id());
        assertFalse(projects.project("alice", moved.id()).recentHidden());
        assertTrue(projects.project("alice", rebound.id()).recentHidden());
    }

    @Test void projectGitChecksOwnerAndBindingBeforeExecution() {
        var project = projects.open("alice", new OpenProject("w1", "app", null, false, null));
        assertEquals("/workspace/app", project.rootPath());
        clearInvocations(exec);
        assertThrows(DomainException.class, () -> projects.git("bob", project.id()));
        when(terminals.targetById("w1")).thenReturn(Optional.of(target(false)));
        assertThrows(DomainException.class, () -> projects.git("alice", project.id()));
        verifyNoInteractions(exec);
    }

    @Test void projectGitUsesWorkspaceRefsAndStopsAtWorkspaceRoot(@TempDir Path temp) throws Exception {
        var git = new CodingWorkspace(new CodingProps(), json);
        git.git(temp, "init", "-q");
        Path workspace = Files.createDirectory(temp.resolve("workspace"));
        Path app = Files.createDirectory(workspace.resolve("app's folder"));
        when(exec.run(any(), anyString(), any())).thenAnswer(call -> {
            var result = cc.ginpika.rukksh.coding.runner.HostCommands.run(List.of("sh", "-c", call.getArgument(1)), workspace, 8, 4096);
            return new ExecTarget.ExecOutcome(result.exitCode(), result.stdout(), result.stderr(), 1, false, false);
        });
        var project = projects.open("alice", new OpenProject("w1", "app's folder", null, false, null));
        assertEquals(app.toRealPath().toString(), project.rootPath());
        assertEquals("NONE", projects.git("alice", project.id()).state());
        git.git(workspace, "init", "-q", "-b", "main");
        assertEquals(new ProjectGit("OK", "main", "", ""), projects.git("alice", project.id()));
        git.git(workspace, "-c", "user.name=Test", "-c", "user.email=test@localhost", "-c", "commit.gpgSign=false",
                "commit", "--allow-empty", "-q", "-m", "fixture");
        String head = git.git(workspace, "rev-parse", "--short=8", "HEAD").strip();
        git.git(workspace, "checkout", "-q", "-b", "feature/ui", "--track", "main");
        assertEquals(new ProjectGit("OK", "feature/ui", head, "main"), projects.git("alice", project.id()));
        git.git(workspace, "checkout", "-q", "--detach");
        assertEquals(new ProjectGit("OK", "", head, ""), projects.git("alice", project.id()));
    }

    @Test void removingRecentPreservesProjectAndRestoresOnOpen(){
        var request=new OpenProject("w1","app",null,false,null);
        var first=projects.open("alice",request);
        assertFalse(first.recentHidden());
        assertThrows(DomainException.class,()->projects.removeRecent("bob",first.id()));
        assertFalse(projects.project("alice",first.id()).recentHidden());
        clearInvocations(exec);
        projects.removeRecent("alice",first.id());
        projects.removeRecent("alice",first.id());
        assertTrue(projects.projects("alice").getFirst().recentHidden());
        assertNotNull(projects.binding(first.id()));
        assertNotNull(store.repository(first.id(),"alice"));
        verifyNoInteractions(exec);
        assertEquals(first.id(),projects.open("alice",request).id());
        assertFalse(projects.project("alice",first.id()).recentHidden());
        assertEquals(1,projects.projects("alice").size());
    }
    @Test void changingHostDirectoryRequiresProjectBindingReview() throws Exception {
        var project = projects.open("alice", new OpenProject("w1", "app", null, false, null));
        assertTrue(projects.project("alice", project.id()).enabled());
        var changed = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(target(true));
        changed.put("hostWorkdir", "/srv/rebound");
        when(terminals.targetById("w1")).thenReturn(Optional.of(json.treeToValue(changed, TerminalStore.TargetRow.class)));
        assertFalse(projects.project("alice", project.id()).enabled());
        when(terminals.targetById("w1")).thenReturn(Optional.of(target(true)));
        assertTrue(projects.project("alice", project.id()).enabled());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void existingRemoteContentIsConfirmedOnlyAfterLivePathRecheck(boolean stable,@TempDir Path temp) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
        var jdbc=new JdbcTemplate(source);var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        var props=new CodingProps();props.setDataDir(temp.resolve("coding").toString());
        var files=new CodingWorkspace(props,json);
        projects=new WorkspaceProjects(terminals,mock(WorkspaceService.class),List.of(exec),jdbc,tx,store,files,props,json);
        var project=projects.open("alice",new OpenProject("w1","app",null,false,null));
        var run=store.create("alice",new StartRun(project.id(),"验证既有产物",null,Mode.EXECUTE,Runner.WORKSPACE,0),0);
        files.prepareImported(run.id(),Map.of("main.ts","old".getBytes(),"obsolete.txt","old".getBytes()),Set.of());
        var content=Map.of("main.ts","reviewed".getBytes(),"new.ts","new".getBytes());
        files.replaceImported(run.id(),content,Set.of());var artifact=files.diff(run.id());
        String snapshot=Base64.getEncoder().encodeToString(WorkspaceArchive.pack(content,Set.of()));
        when(exec.run(any(),anyString(),any())).thenAnswer(inv->{
            String command=inv.getArgument(1);
            if(command.contains("base64 < \"$tmp\""))return new ExecTarget.ExecOutcome(0,snapshot,"",1,false,false);
            if(!stable && command.contains("sha256sum"))return new ExecTarget.ExecOutcome(1,"","live content changed",1,false,false);
            return new ExecTarget.ExecOutcome(0,"","",1,false,false);
        });
        clearInvocations(exec);
        if(stable){
            projects.accept(run,artifact.artifactHash());
            assertTrue(files.confirmedExisting(run.id(),artifact.artifactHash()));
            assertThrows(IllegalArgumentException.class,()->projects.deliver(run,artifact.artifactHash(),true));
        }
        else {assertThrows(Exception.class,()->projects.accept(run,artifact.artifactHash()));assertFalse(Files.exists(files.task(run.id()).resolve("accepted.json")));}
        var commands=org.mockito.ArgumentCaptor.forClass(String.class);verify(exec,atLeastOnce()).run(any(),commands.capture(),any());
        assertTrue(commands.getAllValues().stream().anyMatch(command->command.contains("sha256sum './main.ts'") && command.contains("test ! -e './obsolete.txt'")));
        assertFalse(commands.getAllValues().stream().anyMatch(command->command.contains("cp -p") || command.contains("mv -f") || command.contains("sh '") || command.contains("tar -xzf")),"确认已有内容不能再写项目文件");
    }
    @Test void chatUndoUsesTheWorkspaceDeliveryGuards(@TempDir Path temp) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
        var jdbc=new JdbcTemplate(source);
        var props=new CodingProps();
        props.setDataDir(temp.resolve("coding").toString());
        var files=new CodingWorkspace(props,json);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        projects=new WorkspaceProjects(terminals,mock(WorkspaceService.class),List.of(exec),jdbc,tx,store,files,props,json);
        Path workspace=Files.createDirectory(temp.resolve("workspace"));
        Path app=Files.createDirectory(workspace.resolve("app"));
        Files.writeString(app.resolve("sample.ts"),"original");
        Files.writeString(app.resolve("gone.ts"),"restore me");
        when(exec.run(any(),anyString(),any())).thenAnswer(inv -> {
            var result=cc.ginpika.rukksh.coding.runner.HostCommands.run(
                    List.of("sh","-c",inv.getArgument(1)),workspace,10,1_000_000);
            return new ExecTarget.ExecOutcome(result.exitCode(),result.stdout(),result.stderr(),1,false,false);
        });
        var project=projects.open("alice",new OpenProject("w1","app",null,false,null));
        var run=store.create("alice",new StartRun(project.id(),"撤销",null,Mode.EDIT,Runner.WORKSPACE,0),0);
        projects.prepare(run);
        files.replaceImported(run.id(),Map.of("sample.ts","fixed".getBytes(),"new.ts","new".getBytes()),Set.of());
        String hash=files.diff(run.id()).artifactHash();
        projects.accept(run,hash);
        assertEquals("fixed",Files.readString(app.resolve("sample.ts")));
        assertFalse(Files.exists(app.resolve("gone.ts")));
        Files.writeString(app.resolve("sample.ts"),"mine");
        assertThrows(DomainException.class,()->projects.deliver(run,hash,true));
        assertEquals("mine",Files.readString(app.resolve("sample.ts")));
        Files.writeString(app.resolve("sample.ts"),"fixed");
        projects.deliver(run,hash,true);
        assertEquals("original",Files.readString(app.resolve("sample.ts")));
        assertEquals("restore me",Files.readString(app.resolve("gone.ts")));
        assertFalse(Files.exists(app.resolve("new.ts")));
    }

    @Test void disabledWorkspaceCannotBeOpened(){
        when(terminals.targetById("w1")).thenReturn(Optional.of(target(false)));
        assertThrows(Exception.class,()->projects.open("alice",new OpenProject("w1","app",null,false,null)));verify(exec,never()).run(any(),anyString(),any());
    }
    @Test void interactiveTerminalsRequireBashAndEnterTheProjectInBash() throws Exception {
        var project=projects.open("alice",new OpenProject("w1","app",null,false,null));
        var shell=mock(ExecTarget.Shell.class);when(exec.openShell(any(),anyString(),anyInt(),anyInt())).thenReturn(shell);
        assertSame(shell,projects.openShell("alice",project.id(),80,24));
        verify(exec).run(any(),argThat(command->command.contains("command -v bash")),any());
        verify(exec).openShell(any(),argThat(command->command.endsWith("exec bash -i")),eq(80),eq(24));
        when(exec.run(any(),argThat(command->command.contains("command -v bash")),any())).thenReturn(new ExecTarget.ExecOutcome(127,"","工作空间未安装 bash",1,false,false));
        assertTrue(assertThrows(Exception.class,()->projects.openShell("alice",project.id(),80,24)).getMessage().contains("未安装 bash"));
        verify(exec,times(1)).openShell(any(),anyString(),anyInt(),anyInt());
    }
    @Test void creationUsesOneQuotedChildDirectory(){
        projects.open("alice",new OpenProject("w1",".","App's demo; name",true,null));
        verify(exec).run(any(),argThat(command->command.contains("mkdir -- "+ExecTarget.quote("App's demo; name"))),any());
    }
    @Test void invalidPathsAreRejectedBeforeTransport(){
        for(String path:List.of("../app","app/../../outside","/root","C:/root","app\\file","app\nfile",".ssh",".rukksh-coding")){
            assertThrows(Exception.class,()->projects.open("alice",new OpenProject("w1",path,null,false,null)));
        }
        verify(exec,never()).run(any(),anyString(),any());
    }
    @Test void workspacePayloadNeverContainsStoredCredentials() throws Exception {
        assertFalse(json.writeValueAsString(projects.workspaces()).contains("credential-must-not-leak"));
    }
    @Test void uncertainDirectoryProbeDoesNotCreateABinding(){
        when(exec.run(any(),anyString(),any())).thenReturn(new ExecTarget.ExecOutcome(-1,"partial","",1,true,true));
        assertThrows(Exception.class,()->projects.open("alice",new OpenProject("w1","app",null,false,null)));assertTrue(projects.projects("alice").isEmpty());
    }
    @Test void archivePreservesBytesAndExecutableModeAndExcludesSecrets() throws Exception {
        var content=Map.of("src/main.bin",new byte[]{0,1,(byte)255},"run.sh","echo test\r\n".getBytes(),".env","secret".getBytes());
        var snapshot=WorkspaceArchive.unpack(WorkspaceArchive.pack(content,Set.of("run.sh")),new CodingProps());
        assertArrayEquals(content.get("src/main.bin"),snapshot.files().get("src/main.bin"));assertTrue(snapshot.executable().contains("run.sh"));assertFalse(snapshot.files().containsKey(".env"));
    }
    @Test void archiveRejectsTraversalAndLinks() throws Exception {
        assertThrows(IOException.class,()->WorkspaceArchive.unpack(archive("../outside",false),new CodingProps()));
        assertThrows(IOException.class,()->WorkspaceArchive.unpack(archive("src/link",true),new CodingProps()));
    }
    @Test void decompressedArchiveEnforcesByteBudget() throws Exception {
        var props=new CodingProps();props.setMaxWorkspaceBytes(2);
        byte[] packed=WorkspaceArchive.pack(Map.of("large.txt",new byte[3]),Set.of());
        assertThrows(IOException.class,()->WorkspaceArchive.unpack(packed,props));
    }
    @Test void modelCommandsMustPassExistingWorkspaceRulesBeforeSynchronizing() throws Exception {
        var bridge=mock(WorkspaceProjects.class);var terminal=mock(TerminalService.class);
        when(bridge.binding("repo")).thenReturn(new WorkspaceProjects.Binding("repo","w1","app","/workspace/app","fingerprint"));
        when(terminal.commandRejection("w1","denied command")).thenReturn("denied");
        var runner=new WorkspaceCommands(bridge,terminal,terminals,store,mock(CodingWorkspace.class),new CodingProps(),json);
        var run=new Run("00000000-0000-0000-0000-000000000000",1,"alice","repo","goal",null,Mode.EXECUTE,Runner.WORKSPACE,"RUNNING",1,0,null,null,"NOT_RUN",null,0,0);
        assertThrows(IllegalArgumentException.class,()->runner.start(run,"denied command",60));verify(bridge,never()).pushExecution(any());
    }
    @Test void workspaceModesDoNotInheritWindowsExecutableDefaults(@TempDir Path directory) throws Exception {
        var props=new CodingProps();props.setDataDir(directory.toString());var workspace=new CodingWorkspace(props,json);
        String id=UUID.randomUUID().toString();Files.createDirectories(workspace.checkout(id));
        Files.writeString(workspace.checkout(id).resolve("run.sh"),"echo run");Files.writeString(workspace.checkout(id).resolve("source.ts"),"const value = 1");
        json.writeValue(workspace.task(id).resolve("workspace-modes.json").toFile(),Set.of("run.sh"));
        assertTrue(workspace.manifest(id).get("run.sh").executable());assertFalse(workspace.manifest(id).get("source.ts").executable());
        workspace.replaceImported(id,Map.of("source.ts","const value = 2".getBytes()),Set.of());
        assertFalse(Files.exists(workspace.checkout(id).resolve("run.sh")));assertFalse(workspace.manifest(id).get("source.ts").executable());
    }
    private static byte[] archive(String name,boolean link) throws IOException {
        var bytes=new ByteArrayOutputStream();
        try(var tar=new TarArchiveOutputStream(new GZIPOutputStream(bytes))){var entry=link?new TarArchiveEntry(name,TarConstants.LF_SYMLINK):new TarArchiveEntry(name);if(link){entry.setLinkName("/etc/passwd");}entry.setSize(0);tar.putArchiveEntry(entry);tar.closeArchiveEntry();}
        return bytes.toByteArray();
    }
}
