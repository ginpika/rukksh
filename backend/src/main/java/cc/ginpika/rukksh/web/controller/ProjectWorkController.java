package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.agent.heartbeat.HeartbeatService;
import cc.ginpika.rukksh.agent.work.Work;
import cc.ginpika.rukksh.agent.work.WorkService;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/project-work")
public class ProjectWorkController {
    private final WorkService work;
    private final HeartbeatService heartbeats;

    public ProjectWorkController(WorkService work, HeartbeatService heartbeats) {
        this.work = work;
        this.heartbeats = heartbeats;
    }

    private static String owner(HttpServletRequest http) {
        if (http.getAttribute(SsoInterceptor.ATTR) instanceof SsoUser u && u.getId()!=null && !u.getId().isBlank())
            return u.getId();
        throw DomainException.unauthorized("需要登录");
    }

    @GetMapping
    public List<Work.Board> boards(HttpServletRequest http, @RequestParam(required=false) String projectId) {
        var boards=work.boards(owner(http),projectId);
        if(boards.stream().anyMatch(b->b.coding()!=null)) CodingAccess.owner(http);
        return boards;
    }

    @GetMapping("/messages")
    public List<Work.Notice> messages(HttpServletRequest http,@RequestParam String sessionId) {
        var rows=work.notices(owner(http),sessionId);
        if (rows.stream().anyMatch(Work.Notice::coding)) CodingAccess.owner(http);
        return rows;
    }

    @GetMapping("/inbox")
    public List<Work.Summary> inbox(HttpServletRequest http) {
        var inbox=work.inbox(owner(http));
        if(inbox.stream().anyMatch(Work.Summary::coding)) CodingAccess.owner(http);
        return inbox;
    }

    @PostMapping
    public Work.Goal create(HttpServletRequest http, @RequestBody Work.Create req) {
        return work.create(req.coding()==null ? owner(http) : CodingAccess.owner(http),req);
    }

    @PostMapping("/{id}")
    public Work.Goal action(HttpServletRequest http, @PathVariable String id, @RequestBody Work.Action action) {
        String owner = owner(http);
        if(work.isCoding(id)) CodingAccess.owner(http);
        if ("run".equals(action.action())) {
            var goal = work.find(owner,id);
            heartbeats.startWork(goal.agentId(),new WorkService.Target(owner,id,action.version()),false);
            return work.find(owner,id);
        }
        var previous=work.channel(work.find(owner,id));
        var goal=work.act(owner,id,action);
        if (previous!=null) work.refreshChannel(previous.sessionId());
        work.flushNotices();
        boolean apply="approve".equals(action.action()) && "verify".equals(goal.phase()) && work.isCoding(id);
        boolean fromChat=action.advance() && action.messageId()!=null
                && ("approve".equals(action.action()) || "redirect".equals(action.action()));
        if ((apply || fromChat) && goal.version()==action.version()+1 && !goal.paused()
                && List.of("discover","execute","verify").contains(goal.phase())) {
            try { heartbeats.startWork(goal.agentId(),new WorkService.Target(owner,id,goal.version()),false); }
            catch (DomainException e) { if (e.statusCode()!=409) throw e; } // still queued, or already claimed
            return work.find(owner,id);
        }
        return goal;
    }

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<Map<String,String>> error(DomainException e) {
        return ResponseEntity.status(e.statusCode()).body(Map.of("error",e.getMessage()));
    }
}
