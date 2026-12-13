package cc.ginpika.rukksh.project;

import cc.ginpika.rukksh.ai.computer.terminal.TerminalService;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.coding.dto.CodingDtos;
import cc.ginpika.rukksh.coding.workspace.WorkspaceProjects;
import cc.ginpika.rukksh.shared.error.DomainException;
import com.fasterxml.jackson.databind.JsonNode;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 项目与本地工作空间的绑定服务（AI IDE、单聊项目工具、多 Agent 群聊共享同一目录绑定）。
 */
@Service
public class ProjectWorkspaceService {
    public record Location(String projectId, String repositoryId, String workspaceId, String workspaceName,
                           String directory, String root, boolean enabled) {}

    private final ProjectWorkspaceStore store;
    private final WorkspaceProjects workspaces;
    private final ProjectStore projects;

    public ProjectWorkspaceService(ProjectWorkspaceStore store, WorkspaceProjects workspaces, ProjectStore projects) {
        this.store = store;
        this.workspaces = workspaces;
        this.projects = projects;
    }

    public List<CodingDtos.Workspace> workspaces() {
        return workspaces.workspaces();
    }

    public List<Location> list() {
        return store.list().stream().map(this::readLocation).toList();
    }

    public Optional<Location> find(String project) {
        return store.find(project).map(this::readLocation);
    }

    private Location readLocation(ProjectWorkspaceStore.Binding binding) {
        try {
            return location(binding);
        } catch (DomainException error) {
            return new Location(binding.projectId(), binding.repositoryId(), null, "绑定已失效", null, null, false);
        }
    }

    public Location bind(String project, CodingDtos.OpenProject request) {
        projects.findById(project)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "项目不存在"));
        String owner = UserScope.get();
        if (owner == null || owner.isBlank()) {
            throw new DomainException(DomainException.ErrorKind.UNAUTHORIZED, "缺少用户身份");
        }
        if (request == null || request.directory() == null || request.directory().isBlank()) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "请明确选择工作空间内的项目目录");
        }
        var selected = workspaces.open(owner, new CodingDtos.OpenProject(
                request.workspaceId(), request.directory(),
                request.create() ? request.name() : null, request.create(), request.validationCommand()));
        if (!selected.enabled()) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "所选项目的工作空间绑定已失效，请先核对原工作空间连接配置");
        }
        store.bind(project, selected.id());
        return location(store.find(project).orElseThrow());
    }

    private Location location(ProjectWorkspaceStore.Binding binding) {
        var p = workspaces.project(UserScope.get(), binding.repositoryId());
        var b = workspaces.binding(binding.repositoryId());
        return new Location(binding.projectId(), p.id(), p.workspaceId(), p.workspaceName(),
                p.directory(), b.root(), p.enabled());
    }

    public Location forProject(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            return null;
        }
        return store.find(projectId).map(this::readLocation).orElse(null);
    }

    public String contextForProject(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            return "";
        }
        Location p = forProject(projectId);
        if (p == null) {
            return "";
        }
        if (!p.enabled()) {
            return "\n【项目工作目录】当前绑定已失效，请用户在项目设置中重新核对工作空间配置。";
        }
        return "\n【项目工作目录】工作空间：" + p.workspaceName() + "；相对目录：" + p.directory()
                + "；实际根路径：" + p.root() + "；coding_task repositoryId=" + p.repositoryId() + "。";
    }

    public String terminalForProject(JsonNode call, String projectId, Set<String> allowed, TerminalService terminal) {
        return projectResult(call, projectId, allowed, terminal).content();
    }

    public ToolResult projectResult(JsonNode call, String projectId, Set<String> allowed, TerminalService terminal) {
        String name = call.path("function").path("name").asText();
        String args = call.path("function").path("arguments").asText();
        try {
            Location p = forProject(projectId);
            if (p == null) {
                return terminal.run(call, TerminalService.SOURCE_CHAT, allowed);
            }
            if (!p.enabled()) {
                return new ToolResult(name, args, "项目绑定已失效或工作空间未启用，未执行；请重新核对项目工作空间绑定。", false, ToolResult.Status.DENIED);
            }
            return terminal.runScoped(call, TerminalService.SOURCE_CHAT, allowed, p.workspaceId(), p.root());
        } catch (DomainException error) {
            return new ToolResult(name, args, "项目工作目录不可用，未执行：" + error.getMessage(), false, ToolResult.Status.DENIED);
        }
    }
}
