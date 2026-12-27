package ua.obs.payroll.infrastructure.persistence;

import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import ua.obs.payroll.application.port.PayrollJson;
import ua.obs.payroll.application.port.PayrollStore;
import ua.obs.payroll.domain.*;
import ua.obs.payroll.domain.tax.TaxPolicy;

@Repository
public class JpaPayrollStore implements PayrollStore {
    private final PayrollRecordRepository records;
    private final PayrollRows rows;
    private final PayrollJson json;
    private final Clock clock;
    JpaPayrollStore(PayrollRecordRepository records,PayrollRows rows,PayrollJson json,Clock clock) {
        this.records=records; this.rows=rows; this.json=json; this.clock=clock;
    }
    public Optional<RecordSnapshot> find(UUID client,UUID project,String kind,UUID id) {
        return records.findByClientIdAndProjectIdAndKindAndId(client,project,kind,id).map(PayrollRecordEntity::snapshot);
    }
    public Optional<RecordSnapshot> lock(UUID client,UUID project,String kind,UUID id) { lockScope(client,project,"records"); return find(client,project,kind,id); }
    public Optional<RecordSnapshot> locate(UUID client,UUID project,String kind,UUID employee,String period) {
        return records.findByClientIdAndProjectIdAndKindAndEmployeeIdAndPeriod(client,project,kind,employee,period).map(PayrollRecordEntity::snapshot);
    }
    public List<RecordSnapshot> list(UUID client,UUID project,String kind,UUID employee,String from,String to,int size,int page) {
        if (size<1 || size>500 || page<0 || page>1000000) throw new PayrollProblem(400,"INVALID_PAGE");
        return records.scoped(client,project,kind,employee,from,to,PageRequest.of(page,size)).stream().map(PayrollRecordEntity::snapshot).toList();
    }
    public void save(RecordSnapshot record) { records.saveAndFlush(new PayrollRecordEntity(record)); }
    public TaxPolicy policy(YearMonth period) {
        List<String> policies=rows.policies(period.atDay(1).toString(),period.atEndOfMonth().toString());
        if (policies.size()!=1) throw new PayrollProblem(422,"TAX_POLICY_UNAVAILABLE");
        return json.read(policies.getFirst(),TaxPolicy.class);
    }
    public void lockScope(UUID client,UUID project,String scope) {
        rows.lock(client+":"+project+":"+scope);
    }
    public String replay(UUID client,String actor,String key,String fingerprint) {
        PayrollRules.text(actor,255); PayrollRules.text(key,128);
        lockScope(client,client,"receipt:"+actor+":"+key);
        Optional<PayrollRows.Receipt> result=rows.receipt(client,actor,key);
        if (result.isEmpty()) return null;
        if (!result.get().fingerprint().equals(fingerprint)) throw new PayrollProblem(409,"IDEMPOTENCY_KEY_REUSED");
        return result.get().response();
    }
    public void receipt(UUID client,String actor,String key,String fingerprint,String response) {
        rows.receipt(client,actor,key,fingerprint,response);
    }
    public void audit(UUID client,UUID project,UUID subject,String actor,String event) {
        rows.audit(PayrollRules.nextId(clock.instant()),client,project,subject,actor,event,clock.instant());
    }
    public boolean settled(UUID client,UUID employee,YearMonth period) {
        return rows.settled(client,employee,period.toString());
    }
    public void settle(UUID client,UUID employee,YearMonth period,UUID run) {
        rows.settle(client,employee,period.toString(),run);
    }
}
