package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.ai.memory.UserProfileService;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/memory/profile")
public class UserProfileController {
    private final UserProfileService profiles;
    private final MemoryProps props;
    private final ContextProps context;

    public UserProfileController(UserProfileService profiles, MemoryProps props, ContextProps context) {
        this.profiles = profiles;
        this.props = props;
        this.context = context;
    }

    public record Edit(String title, String body, Long validUntil, Long version) {}
    public record Saved(long id) {}

    @GetMapping
    public UserProfileService.Overview overview() {
        return profiles.overview(props, context);
    }

    @PostMapping
    public Saved create(@RequestBody Edit edit) {
        return new Saved(profiles.save(null, null, edit.title(), edit.body(), edit.validUntil()));
    }

    @PutMapping("/{id}")
    public Saved update(@PathVariable long id, @RequestBody Edit edit) {
        return new Saved(profiles.save(id, edit.version(), edit.title(), edit.body(), edit.validUntil()));
    }

    @DeleteMapping("/{id}")
    public MemoryController.CountResult exclude(@PathVariable long id, @RequestParam long version) {
        return new MemoryController.CountResult(profiles.exclude(id, version));
    }
}
