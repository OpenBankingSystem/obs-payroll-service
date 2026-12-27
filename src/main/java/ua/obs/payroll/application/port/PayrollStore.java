package ua.obs.payroll.application.port;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ua.obs.payroll.domain.RecordSnapshot;
import ua.obs.payroll.domain.tax.TaxPolicy;

public interface PayrollStore {
    Optional<RecordSnapshot> find(UUID clientId,UUID projectId,String kind,UUID id);
    Optional<RecordSnapshot> lock(UUID clientId,UUID projectId,String kind,UUID id);
    Optional<RecordSnapshot> locate(UUID clientId,UUID projectId,String kind,UUID employeeId,String period);
    List<RecordSnapshot> list(UUID clientId,UUID projectId,String kind,UUID employeeId,String from,String to,int size,int page);
    void save(RecordSnapshot record);
    TaxPolicy policy(YearMonth period);
    void lockScope(UUID clientId,UUID projectId,String scope);
    String replay(UUID clientId,String actor,String key,String fingerprint);
    void receipt(UUID clientId,String actor,String key,String fingerprint,String response);
    void audit(UUID clientId,UUID projectId,UUID subjectId,String actor,String event);
    boolean settled(UUID clientId,UUID employeeId,YearMonth period);
    void settle(UUID clientId,UUID employeeId,YearMonth period,UUID runId);
}
