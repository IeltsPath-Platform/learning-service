package com.ieltspath.learning.api.shared.exception;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A missing query parameter is treated like the other unreadable inputs of this service (422), not as a server
 * error. Controllers outside the study-data advice, such as practice progress, rely on this handler.
 */
class MissingRequestParameterHandlingTest {

    @RestController
    static class ProbeController {
        @GetMapping("/api/learning/practice-progress")
        String progress(@RequestParam("skill") String skill, @RequestParam("scope") String scope) {
            return skill + scope;
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void missingParameterIsAClientErrorInVietnamese() throws Exception {
        mvc.perform(get("/api/learning/practice-progress").param("skill", "WRITING"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("Dữ liệu gửi lên không hợp lệ."));
    }
}
