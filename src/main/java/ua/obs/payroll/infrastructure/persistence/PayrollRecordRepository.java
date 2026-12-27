package ua.obs.payroll.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface PayrollRecordRepository extends JpaRepository<PayrollRecordEntity,UUID> {
    Optional<PayrollRecordEntity> findByClientIdAndProjectIdAndKindAndId(UUID clientId,UUID projectId,String kind,UUID id);
    Optional<PayrollRecordEntity> findByClientIdAndProjectIdAndKindAndEmployeeIdAndPeriod(UUID clientId,UUID projectId,String kind,UUID employeeId,String period);
    @Query("select r from PayrollRecordEntity r where r.clientId=:clientId and (:projectId is null or r.projectId=:projectId) and r.kind=:kind and (:employeeId is null or r.employeeId=:employeeId) and (:from is null or r.period>=:from) and (:to is null or r.period<=:to) order by r.createdAt,r.id")
    List<PayrollRecordEntity> scoped(UUID clientId,UUID projectId,String kind,UUID employeeId,String from,String to,Pageable pageable);
}
