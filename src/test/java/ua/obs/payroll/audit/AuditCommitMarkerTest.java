package ua.obs.payroll.audit;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditCommitMarkerTest {
    @Test void businessReceiptRollbackCannotSuppressFailureCapture() { check(TransactionSynchronization.STATUS_ROLLED_BACK,false); }
    @Test void committedBusinessEventSuppressesFalseResponseFailure() { check(TransactionSynchronization.STATUS_COMMITTED,true); }
    private void check(int status,boolean expectedCommitted) {
        AuditTrail trail=mock(AuditTrail.class);var audit=new ServiceAudit(trail);
        var request=new MockHttpServletRequest();RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            var context=AuditContext.system("marker-test");audit.enter(context);
            audit.success(context,"RESOURCE_UPDATED","UPDATE","RESOURCE",UUID.randomUUID(),1L);
            audit.completedCall();
            assertThat(audit.businessCommitted()).isFalse();
            assertThat(request.getAttribute(AuditHttpFailureFilter.BUSINESS_COMMITTED)).isNull();
            for(var synchronization:TransactionSynchronizationManager.getSynchronizations()) synchronization.afterCompletion(status);
            assertThat(audit.businessCommitted()).isEqualTo(expectedCommitted);
            assertThat(Boolean.TRUE.equals(request.getAttribute(AuditHttpFailureFilter.BUSINESS_COMMITTED))).isEqualTo(expectedCommitted);
            var rejected=new IllegalArgumentException("RESPONSE_MAPPING_FAILED");
            audit.transportFailure("RESOURCE_UPDATED","UPDATE",rejected);
            if(expectedCommitted) verify(trail,never()).failure(any(),anyString(),anyString(),any(),any(),anyString(),anyBoolean());
            else verify(trail).failure(context,"RESOURCE_UPDATED","UPDATE",null,null,"INVALID_REQUEST",false);
        } finally { TransactionSynchronizationManager.clearSynchronization();TransactionSynchronizationManager.setActualTransactionActive(false);audit.exit();RequestContextHolder.resetRequestAttributes(); }
    }
}
