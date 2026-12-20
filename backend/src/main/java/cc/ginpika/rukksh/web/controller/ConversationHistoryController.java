package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.project.ConversationHistory;
import cc.ginpika.rukksh.project.ConversationHistory.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/conversation-history")
public class ConversationHistoryController {
    private final ConversationHistory history;

    public ConversationHistoryController(ConversationHistory history) { this.history = history; }

    @GetMapping
    public State state(@RequestParam(required=false) String target) { return history.state(target); }

    @PutMapping("/enabled")
    public State enable(@RequestParam(required=false) String target, @RequestParam boolean enabled,
                        @RequestParam(defaultValue="false") boolean global) {
        if (!global && "*".equals(target)) throw cc.ginpika.rukksh.shared.error.DomainException.badRequest("请指定当前会话");
        history.enable(global ? "*" : target,enabled);
        return history.state(target);
    }

    @PostMapping("/{target}/grants")
    public State grant(@PathVariable String target,@RequestBody Grant request) {
        history.grant(target,request);
        return history.state(target);
    }

    @DeleteMapping("/{target}/grants/{source}")
    public State revoke(@PathVariable String target,@PathVariable String source) {
        history.revoke(target,source);
        return history.state(target);
    }

    @GetMapping("/{target}/search")
    public Page search(@PathVariable String target,@RequestParam String query,
                       @RequestParam(required=false) Long beforeId) {
        return history.search(history.uiScope(target),query,null,null,0,Long.MAX_VALUE,
                beforeId==null ? Long.MAX_VALUE : beforeId);
    }

    @GetMapping("/{target}/messages/{message}")
    public Page read(@PathVariable String target,@PathVariable long message,@RequestParam String source,
                     @RequestParam(defaultValue="0") int offset) {
        return history.read(history.uiScope(target),source,message,offset,Long.MAX_VALUE,2);
    }

    @PutMapping("/{target}/references/{message}")
    public State pin(@PathVariable String target,@PathVariable long message,@RequestParam String source,
                     @RequestParam(defaultValue="0") int offset) {
        history.pin(history.uiScope(target),source,message,offset);
        return history.state(target);
    }

    @DeleteMapping("/{target}/references/{message}")
    public State remove(@PathVariable String target,@PathVariable long message) {
        history.remove(target,message);
        return history.state(target);
    }
}
