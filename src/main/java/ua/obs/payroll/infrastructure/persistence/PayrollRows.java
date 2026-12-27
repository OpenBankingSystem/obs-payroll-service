package ua.obs.payroll.infrastructure.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Spring Data JDBC repository of payroll receipts, settlements, audit, tax policies and scope locks. */
interface PayrollRows extends Repository<PayrollRows.Receipt, UUID> {
    @Table("payroll_receipt")
    record Receipt(String fingerprint, String response) { }

    @Query("select data from payroll_tax_policy where effective_from<=CAST(:from AS date) and effective_to>=CAST(:to AS date)")
    List<String> policies(@Param("from") String from, @Param("to") String to);

    @Query("select count(*) from pg_advisory_xact_lock(hashtextextended(:scope,0))")
    long lock(@Param("scope") String scope);

    @Query("select fingerprint,response from payroll_receipt where client_id=:client and actor=:actor and key=:key")
    Optional<Receipt> receipt(@Param("client") UUID client, @Param("actor") String actor, @Param("key") String key);

    @Modifying
    @Query("insert into payroll_receipt(client_id,actor,key,fingerprint,response) values (:client,:actor,:key,:fingerprint,:response)")
    void receipt(@Param("client") UUID client, @Param("actor") String actor, @Param("key") String key, @Param("fingerprint") String fingerprint,
            @Param("response") String response);

    @Modifying
    @Query("insert into payroll_audit(id,client_id,project_id,subject_id,actor,event,occurred_at) "
            + "values (:id,:client,:project,:subject,:actor,:event,:at)")
    void audit(@Param("id") UUID id, @Param("client") UUID client, @Param("project") UUID project, @Param("subject") UUID subject,
            @Param("actor") String actor, @Param("event") String event, @Param("at") Instant at);

    @Query("select exists(select 1 from payroll_settlement where client_id=:client and employee_id=:employee and period=:period)")
    boolean settled(@Param("client") UUID client, @Param("employee") UUID employee, @Param("period") String period);

    @Modifying
    @Query("insert into payroll_settlement(client_id,employee_id,period,run_id) values (:client,:employee,:period,:run)")
    void settle(@Param("client") UUID client, @Param("employee") UUID employee, @Param("period") String period, @Param("run") UUID run);
}
