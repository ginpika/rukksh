package cc.ginpika.rukksh.web.advice;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

class WebExceptionAdviceTest {
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new IoController()).setControllerAdvice(new WebExceptionAdvice()).build();

    @Test
    void applicationIoFailureReturnsAnErrorResponse() throws Exception {
        mvc.perform(get("/storage-failure"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{\"message\":\"请求处理失败\"}"));
    }

    @Test
    void unavailableStreamKeepsItsCommittedResponse() throws Exception {
        mvc.perform(get("/disconnected-stream"))
                .andExpect(status().isOk())
                .andExpect(content().string("first event"));
    }

    @RestController
    static class IoController {
        @GetMapping("/storage-failure")
        String storageFailure() throws IOException {
            throw new IOException("internal storage failure");
        }

        @GetMapping("/disconnected-stream")
        void disconnectedStream(HttpServletResponse response) throws IOException {
            response.getWriter().write("first event");
            response.flushBuffer();
            throw new AsyncRequestNotUsableException("test disconnect");
        }
    }
}
