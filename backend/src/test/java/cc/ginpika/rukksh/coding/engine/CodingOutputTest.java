package cc.ginpika.rukksh.coding.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CodingOutputTest {
    @Test void pagesStayInsideTheOriginatingTask(@TempDir Path root) throws Exception {
        Path task = root.resolve("one");
        String raw = "日志🧩".repeat(4000) + "唯一证据" + "🎯".repeat(3000);
        String handle = (String) CodingTools.spillLargeOutput(task,raw,4000).get("handle");
        assertThrows(IllegalArgumentException.class,()->CodingTools.readSpill(root.resolve("two"),handle,0,4000));
        StringBuilder rebuilt = new StringBuilder();
        for (int page=0;page<60;page++) {
            var part = CodingTools.readSpill(task,handle,rebuilt.length(),4000);
            rebuilt.append(part.get("content"));
            assertEquals(rebuilt.length(), part.get("nextOffset"));
            if ((boolean)part.get("done")) break;
        }
        assertEquals(raw,rebuilt.toString());
    }
}
