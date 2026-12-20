package cc.ginpika.rukksh.ai.knowledge.web;

import com.google.gson.JsonObject;
import com.microsoft.playwright.CDPSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.function.Consumer;

/** Only the private CDP world can publish samples. Never expose the binding to page scripts. */
final class BrowserAudio implements AutoCloseable {
    private static final String WORLD = "rukksh-media";
    private static final String BINDING = "rukkshAudioPacket";
    private final CDPSession cdp;
    private final Consumer<JsonObject> listener;
    private String scriptId;
    private int contextId;

    BrowserAudio(CDPSession cdp, Consumer<byte[]> receive) {
        this.cdp = cdp;
        listener = event -> {
            if (!BINDING.equals(event.get("name").getAsString())) return;
            String data = event.get("payload").getAsString();
            int id = event.get("executionContextId").getAsInt();
            if ("ready".equals(data)) contextId = id;
            else if (id == contextId && data.length() <= 48_000) {
                try { receive.accept(Base64.getDecoder().decode(data)); }
                catch (IllegalArgumentException ignored) { }
            }
        };
        try (var stream = BrowserAudio.class.getResourceAsStream("/web/BrowserAudio.js")) {
            if (stream == null) return;
            JsonObject script = new JsonObject();
            script.addProperty("source", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            script.addProperty("worldName", WORLD);
            script.addProperty("runImmediately", true);
            cdp.send("Page.enable");
            cdp.send("Runtime.enable");
            JsonObject binding = new JsonObject();
            binding.addProperty("name", BINDING);
            binding.addProperty("executionContextName", WORLD);
            cdp.on("Runtime.bindingCalled", listener);
            cdp.send("Runtime.addBinding", binding);
            scriptId = cdp.send("Page.addScriptToEvaluateOnNewDocument", script).get("identifier").getAsString();
        } catch (IOException | RuntimeException unsupported) {
            // Older Chromium versions can still stream the picture.
            close();
        }
    }

    @Override public void close() {
        if (scriptId != null) {
            JsonObject remove = new JsonObject();
            remove.addProperty("identifier", scriptId);
            try { cdp.send("Page.removeScriptToEvaluateOnNewDocument", remove); } catch (RuntimeException ignored) { }
            scriptId = null;
        }
        if (contextId != 0) {
            JsonObject stop = new JsonObject();
            stop.addProperty("contextId", contextId);
            stop.addProperty("expression", "globalThis.stopRukkshAudio?.()");
            try { cdp.send("Runtime.evaluate", stop); } catch (RuntimeException ignored) { }
            contextId = 0;
        }
        try {
            cdp.off("Runtime.bindingCalled", listener);
            JsonObject binding = new JsonObject();
            binding.addProperty("name", BINDING);
            cdp.send("Runtime.removeBinding", binding);
            cdp.send("Runtime.disable");
        } catch (RuntimeException ignored) { }
    }
}
