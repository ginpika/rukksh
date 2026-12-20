package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.ai.knowledge.web.*;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/web")
public class WebSnapshotController {
    private static final long STREAM_TIMEOUT_MS = 300_000L;
    private final WebBrowserService browser;
    private final WebSnapshotService snapshots;
    private final WebSnapshotStore store;
    private final ObjectMapper om;
    private final ScheduledExecutorService sseExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "web-browser-sse"); t.setDaemon(true); return t;
    });
    public WebSnapshotController(WebBrowserService browser,WebSnapshotService snapshots,WebSnapshotStore store,ObjectMapper om){this.browser=browser;this.snapshots=snapshots;this.store=store;this.om=om;}
    @PreDestroy void shutdownSse(){sseExecutor.shutdownNow();}
    private String owner(HttpServletRequest request){
        SsoUser user=(SsoUser)request.getAttribute(SsoInterceptor.ATTR);
        if(user==null)throw new IllegalStateException("缺少用户身份");
        return "human:"+user.getId();
    }
    @PostMapping("/browser") public JsonNode command(HttpServletRequest request,@RequestBody WebDtos.Command command){
        // A closed browser is JSON null, rather than an empty response that breaks response.json().
        return om.valueToTree(browser.command(owner(request),null,command,true));
    }
    @GetMapping("/browser") public List<WebDtos.BrowserView> views(HttpServletRequest request,@RequestParam(required=false) String chatSessionId){
        // Chat is an existing shared workspace in Rukksh; this endpoint is observation-only.
        return browser.views(owner(request),chatSessionId);
    }
    @GetMapping("/browser/live") public List<WebDtos.LiveBrowserView> liveViews(HttpServletRequest request){
        return browser.liveViews(owner(request));
    }
    @PostMapping("/browser/open") public WebDtos.LiveBrowserView openLive(HttpServletRequest request,@RequestBody WebDtos.OpenBrowserRequest body){
        return browser.openForUser(owner(request),body);
    }
    @PostMapping("/browser/{id}/interact") public JsonNode interactLive(HttpServletRequest request,@PathVariable String id,
            @RequestBody WebDtos.Command command, @RequestParam(defaultValue="false") boolean streaming){
        return om.valueToTree(streaming ? browser.interactAsUser(owner(request),id,command,true)
                : browser.interactAsUser(owner(request),id,command));
    }

    /** Big-endian length, high bit marks opt-in PCM. Zero is a heartbeat. */
    @GetMapping("/browser/{id}/frames")
    public ResponseEntity<ResponseBodyEmitter> frames(HttpServletRequest request, @PathVariable String id,
            @RequestParam(defaultValue="false") boolean audio) {
        var reader = browser.watch(owner(request), id, audio);
        var emitter = new ResponseBodyEmitter(STREAM_TIMEOUT_MS);
        emitter.onCompletion(reader::close);
        emitter.onTimeout(reader::close);
        emitter.onError(error -> reader.close());
        Thread.startVirtualThread(() -> {
            try (reader) {
                while (!reader.isClosed()) {
                    var frame = reader.nextPacket(2000);
                    if (reader.isClosed()) break;
                    byte[] packet = frame == null ? new byte[4] : ByteBuffer.allocate(4 + frame.data().length)
                            .putInt(frame.data().length | (frame.audio() ? Integer.MIN_VALUE : 0)).put(frame.data()).array();
                    emitter.send(packet, MediaType.APPLICATION_OCTET_STREAM);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException | IllegalStateException disconnected) {
                return;
            }
            emitter.complete();
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(emitter);
    }
    @PatchMapping("/browser/{id}/sharing") public WebDtos.LiveBrowserView updateSharing(HttpServletRequest request,@PathVariable String id,@RequestBody WebDtos.SharingRequest body){
        if(body==null||body.shared()==null)throw new IllegalArgumentException("缺少共享状态 shared");
        return browser.updateSharing(owner(request),id,body.shared(),body.chatSessionId());
    }
    @PatchMapping("/browser/{id}/viewport") public WebDtos.LiveBrowserView updateViewport(HttpServletRequest request,@PathVariable String id,
            @RequestBody WebDtos.ViewportRequest body,@RequestParam(defaultValue="false") boolean streaming){
        if(body==null||body.width()==null||body.height()==null)throw new IllegalArgumentException("缺少视口尺寸 width / height");
        return browser.updateViewport(owner(request),id,body.width(),body.height(),streaming);
    }
    @GetMapping(value="/browser/stream",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest request){
        String userOwner=owner(request);
        SseEmitter emitter=new SseEmitter(STREAM_TIMEOUT_MS);
        AtomicBoolean alive=new AtomicBoolean(true);
        Runnable unsubscribe=browser.subscribe(userOwner,event->sseExecutor.execute(()->{
            if(!alive.get())return;
            try{
                emitter.send(SseEmitter.event().id(Long.toString(event.seq())).name("browser").data(om.writeValueAsString(event)));
            }catch(Exception e){
                alive.set(false);
            }
        }));
        ScheduledFuture<?> ping=sseExecutor.scheduleAtFixedRate(()->{
            if(!alive.get())return;
            try{emitter.send(SseEmitter.event().comment("keepalive"));}
            catch(Exception e){alive.set(false);}
        },20,20,TimeUnit.SECONDS);
        Runnable cleanup=()->{alive.set(false);ping.cancel(false);unsubscribe.run();};
        emitter.onCompletion(cleanup);
        emitter.onTimeout(()->{cleanup.run();emitter.complete();});
        emitter.onError(e->cleanup.run());
        return emitter;
    }
    @PostMapping("/browser/{id}/capture") public WebDtos.Capture capture(HttpServletRequest request,@PathVariable String id,@RequestBody(required=false) WebDtos.MediaOptions media){return browser.capture(owner(request),id,media);}
    @PostMapping("/distill") public WebDtos.SaveRequest distill(HttpServletRequest request,@RequestBody WebDtos.DistillRequest input){return snapshots.distill(owner(request),input);}
    @PostMapping("/snapshots") public WebDtos.Snapshot save(HttpServletRequest request,@RequestBody WebDtos.SaveRequest input){return snapshots.save(owner(request),input);}
    @GetMapping("/snapshots") public List<WebDtos.Snapshot> list(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size){return store.list(Math.max(1,page),Math.max(1,Math.min(50,size)));}
    @GetMapping("/snapshots/{id}") public WebDtos.Snapshot detail(@PathVariable String id){return store.get(id);}
    @PatchMapping("/snapshots/{id}/title") public WebDtos.Renamed rename(@PathVariable String id,@RequestBody WebDtos.Rename input){return store.rename(id,input.title());}
    @GetMapping("/snapshots/{id}/images") public SnapshotImages.Catalog images(@PathVariable String id){return SnapshotImages.extract(store.get(id)).catalog();}
    @GetMapping(value="/snapshots/{id}/images.zip",produces="application/zip") public ResponseEntity<StreamingResponseBody> imageZip(@PathVariable String id){
        var snapshot=store.get(id);
        var archive=SnapshotImages.extract(snapshot);
        if(archive.catalog().imageCount()==0)throw new IllegalArgumentException("该快照没有可导出的离线图片");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
                .header("Content-Disposition","attachment; filename=\"snapshot-"+snapshot.id()+"-images.zip\"")
                .header("X-Content-Type-Options","nosniff")
                .body(output->archive.writeZip(output,om));
    }
    @PatchMapping("/snapshots/{id}") public WebDtos.Snapshot toggle(@PathVariable String id,@RequestBody WebDtos.Toggle input){
        var snapshot=store.toggle(id,input.enabled());if(input.enabled())snapshots.index(id);return snapshot;
    }
    @DeleteMapping("/snapshots/{id}") public java.util.Map<String,Boolean> delete(@PathVariable String id){store.delete(id);return java.util.Map.of("deleted",true);}
    @PostMapping("/snapshots/{id}/index") public WebDtos.Snapshot index(@PathVariable String id){snapshots.index(id);return store.get(id);}
    @GetMapping(value="/snapshots/{id}/html",produces="text/html;charset=UTF-8") public ResponseEntity<byte[]> html(@PathVariable String id){
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\"snapshot-"+store.get(id).id()+".html\"")
                .header("Content-Security-Policy","default-src 'none'; img-src data:; media-src data:; style-src 'unsafe-inline'; sandbox")
                .body(SnapshotHtml.render(store.get(id)).getBytes(StandardCharsets.UTF_8));
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Error> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(new Error(e.getMessage()));}
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<Error> unavailable(IllegalStateException e){return ResponseEntity.status(502).body(new Error(e.getMessage()));}
    public record Error(String error){}
}
