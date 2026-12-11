package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.staff.usecase.SearchWorkItemsUseCase;
import com.ieltspath.search.CursorPage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers=WorkItemSearchController.class,properties={"spring.cloud.config.enabled=false","app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@Import(CommonSecurityAutoConfiguration.class)
class WorkItemSearchControllerTest {
    static final String SECRET=java.util.Base64.getEncoder().encodeToString(new java.security.SecureRandom().generateSeed(32));
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) { registry.add("app.auth.internal-jwt-secret",()->SECRET); }
    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserProvider currentUser;
    @MockitoBean SearchWorkItemsUseCase search;

    @Test void onlyExaminersCanSearchTheWorkQueue() throws Exception {
        for(String role:List.of("ADMIN","CONTENT_AUTHOR","CUSTOMER"))
            mvc.perform(get("/api/learning/admin/work-items/search").with(user("staff").roles(role))).andExpect(status().isForbidden());
        verifyNoInteractions(search);
    }
    @Test void forwardsTheCurrentExaminerAndValidatedCursorRequest() throws Exception {
        UUID id=UUID.randomUUID();when(currentUser.requireUserId()).thenReturn(id);
        when(search.execute(eq(id),any(),eq("EXAMINER"),eq("ACTIVE"),eq("AI_RESULT_REPORT")))
                .thenReturn(new CursorPage<>(List.of(),20,false,null,0L));
        mvc.perform(get("/api/learning/admin/work-items/search").param("queue","EXAMINER").param("status","ACTIVE")
                .param("kind","AI_RESULT_REPORT").param("includeTotal","true").with(user("examiner").roles("EXAMINER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasMore").value(false)).andExpect(jsonPath("$.totalElements").value(0));
        verify(search).execute(eq(id),argThat(request->request.includeTotal()&&request.size()==20),eq("EXAMINER"),eq("ACTIVE"),eq("AI_RESULT_REPORT"));
    }
    @Test void rejectsInvalidSizeAndConversion() throws Exception {
        mvc.perform(get("/api/learning/admin/work-items/search").param("size","51").with(user("examiner").roles("EXAMINER"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/learning/admin/work-items/search").param("size","bad").with(user("examiner").roles("EXAMINER"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/learning/admin/work-items/search").param("includeTotal","bad").with(user("examiner").roles("EXAMINER"))).andExpect(status().isBadRequest());
        verifyNoInteractions(search);
    }
}
