package ua.obs.payroll.audit;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditHttpFailureFilterTest {
    private static final UUID USER=UUID.fromString("019a1b2c-1000-7000-8000-000000000001");
    private static final UUID PROFILE=UUID.fromString("019a1b2c-1000-7000-8000-000000000002");
    private static final UUID CLIENT=UUID.fromString("019a1b2c-1000-7000-8000-000000000003");
    private static final UUID SESSION=UUID.fromString("019a1b2c-1000-7000-8000-000000000004");
    @Test void unauthenticatedMutationRetainsResponseAndRecordsAnonymousAttempt() throws Exception {
        AuditTrail trail=mock(AuditTrail.class);
        var response=new MockHttpServletResponse();
        new AuditHttpFailureFilter(trail).doFilter(new MockHttpServletRequest("POST","/api/v1/payroll/projects"),response,(request,out) -> ((jakarta.servlet.http.HttpServletResponse)out).setStatus(403));
        var actor=ArgumentCaptor.forClass(AuditContext.class);
        verify(trail).failure(actor.capture(),eq("PAYROLL_PROJECT_CREATED"),eq("CREATE"),isNull(),isNull(),eq("ACCESS_DENIED"),eq(true));
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(actor.getValue().actorType()).isEqualTo(ua.obs.audit.api.v1.AuditActorType.AUDIT_ACTOR_TYPE_ANONYMOUS);
        assertThat(UUID.fromString(actor.getValue().actorId()).version()).isEqualTo(7);
    }
    @Test void mvcValidationRetainsOnlyVerifiedIdentity() throws Exception {
        AuditTrail trail=mock(AuditTrail.class);
        var request=new MockHttpServletRequest("POST","/api/v1/payroll/projects");
        AuditHttpFailureFilter.capture(request,new ua.obs.payroll.application.access.PayrollIdentity(USER,SESSION,PROFILE,CLIENT));
        new AuditHttpFailureFilter(trail).doFilter(request,new MockHttpServletResponse(),(incoming,out) -> ((jakarta.servlet.http.HttpServletResponse)out).setStatus(400));
        var actor=ArgumentCaptor.forClass(AuditContext.class);
        verify(trail).failure(actor.capture(),eq("PAYROLL_PROJECT_CREATED"),eq("CREATE"),isNull(),isNull(),eq("INVALID_REQUEST"),eq(false));
        assertThat(actor.getValue().actorId()).isEqualTo(USER.toString());
        assertThat(actor.getValue().profileId()).isEqualTo(PROFILE);
        assertThat(actor.getValue().sessionId()).isEqualTo(SESSION.toString());
        assertThat(actor.getValue().toString()).doesNotContain("never-audit-token");
    }
    @Test void readsAndAlreadyRecordedFailuresAreExcluded() throws Exception {
        AuditTrail trail=mock(AuditTrail.class);var filter=new AuditHttpFailureFilter(trail);
        filter.doFilter(new MockHttpServletRequest("GET","/api/v1/payroll/projects"),new MockHttpServletResponse(),(incoming,out) -> ((jakarta.servlet.http.HttpServletResponse)out).setStatus(403));
        var request=new MockHttpServletRequest("POST","/api/v1/payroll/projects");request.setAttribute(AuditHttpFailureFilter.RECORDED,true);
        filter.doFilter(request,new MockHttpServletResponse(),(incoming,out) -> ((jakarta.servlet.http.HttpServletResponse)out).setStatus(403));
        verifyNoInteractions(trail);
    }
    @Test void auditUnavailableCannotReplaceOriginalRejectionResponse() throws Exception {
        AuditTrail trail=mock(AuditTrail.class);
        doThrow(new IllegalStateException("DB_UNAVAILABLE")).when(trail).failure(any(),anyString(),anyString(),isNull(),isNull(),anyString(),anyBoolean());
        var response=new MockHttpServletResponse();
        new AuditHttpFailureFilter(trail).doFilter(new MockHttpServletRequest("POST","/api/v1/payroll/projects"),response,(incoming,out) -> ((jakarta.servlet.http.HttpServletResponse)out).setStatus(401));
        assertThat(response.getStatus()).isEqualTo(401);
    }
}
