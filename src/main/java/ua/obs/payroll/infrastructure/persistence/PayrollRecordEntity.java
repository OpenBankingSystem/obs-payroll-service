package ua.obs.payroll.infrastructure.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import ua.obs.payroll.domain.RecordSnapshot;

@Entity @Table(name="payroll_record")
class PayrollRecordEntity {
    @Id UUID id;
    @Column(name="client_id",nullable=false) UUID clientId;
    @Column(name="project_id",nullable=false) UUID projectId;
    @Column(name="employee_id") UUID employeeId;
    String kind; String period;
    @Column(name="external_reference") String externalReference;
    @Column(name="tax_id") String taxId;
    long revision;
    @Column(columnDefinition="text") String data;
    @Column(name="created_at") Instant createdAt;
    @Column(name="updated_at") Instant updatedAt;
    protected PayrollRecordEntity() { }
    PayrollRecordEntity(RecordSnapshot record) {
        id=record.id(); clientId=record.clientId(); projectId=record.projectId(); employeeId=record.employeeId();
        kind=record.kind(); period=record.period(); externalReference=record.externalReference(); taxId=record.taxId();
        revision=record.revision(); data=record.data(); createdAt=record.createdAt(); updatedAt=record.updatedAt();
    }
    RecordSnapshot snapshot() { return new RecordSnapshot(id,clientId,projectId,employeeId,kind,period,externalReference,taxId,revision,data,createdAt,updatedAt); }
}
