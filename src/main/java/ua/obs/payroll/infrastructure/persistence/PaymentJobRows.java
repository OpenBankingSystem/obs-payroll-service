package ua.obs.payroll.infrastructure.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Spring Data JDBC repository of the {@code payroll_payment_job} queue; claims are fenced by lease ID and expiry. */
interface PaymentJobRows extends Repository<PaymentJobRows.Row, UUID> {
    @Table("payroll_payment_job")
    record Row(@Id UUID id, UUID clientId, UUID projectId, UUID runId, String instruction, UUID paymentId, Long paymentRevision,
            String paymentState, String state, int attempts, Instant nextAttemptAt, UUID leaseId, Instant leaseUntil, String lastError,
            Instant createdAt) { }

    @Modifying
    @Query("insert into payroll_payment_job(id,client_id,project_id,run_id,instruction) values (:id,:client,:project,:run,:instruction)")
    void enqueue(@Param("id") UUID id, @Param("client") UUID clientId, @Param("project") UUID projectId, @Param("run") UUID runId,
            @Param("instruction") String instruction);

    @Query("""
            update payroll_payment_job set lease_id=:lease,lease_until=:until,attempts=attempts+1
            where id=(select id from payroll_payment_job where state<>'COMPLETE' and next_attempt_at<=:now
              and (lease_until is null or lease_until<:now) order by next_attempt_at,id for update skip locked limit 1)
            returning *
            """)
    Optional<Row> claim(@Param("lease") UUID lease, @Param("until") Instant leaseUntil, @Param("now") Instant now);

    @Modifying
    @Query("""
            update payroll_payment_job set payment_id=:payment,payment_revision=:revision,payment_state=:paymentState,state=:state,
            next_attempt_at=:next,lease_id=null,lease_until=null,last_error=null
            where id=:id and lease_id=:lease and lease_until>=current_timestamp
            """)
    int complete(@Param("payment") UUID paymentId, @Param("revision") long revision, @Param("paymentState") String paymentState,
            @Param("state") String state, @Param("next") Instant next, @Param("id") UUID id, @Param("lease") UUID lease);

    @Modifying
    @Query("update payroll_payment_job set next_attempt_at=:next,lease_id=null,lease_until=null,last_error=:error "
            + "where id=:id and lease_id=:lease and lease_until>=current_timestamp")
    int fail(@Param("next") Instant next, @Param("error") String error, @Param("id") UUID id, @Param("lease") UUID lease);

    @Query("select * from payroll_payment_job where client_id=:client and project_id=:project and run_id=:run order by id")
    List<Row> list(@Param("client") UUID clientId, @Param("project") UUID projectId, @Param("run") UUID runId);
}
