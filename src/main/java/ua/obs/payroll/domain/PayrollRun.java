package ua.obs.payroll.domain;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import ua.obs.payroll.domain.tax.TaxPolicy;

public record PayrollRun(YearMonth period, LocalDate paymentDate, String documentNumber, String state,
        long projectRevision, ProjectDetails project, TaxPolicy taxPolicy, List<PayrollLine> lines,
        PayrollTotals totals, UUID registerDocumentId) {
    public PayrollRun {
        if(period==null || paymentDate==null || project==null || taxPolicy==null || lines==null || totals==null
                || projectRevision<1 || !("CALCULATED".equals(state) || "FINALIZED".equals(state)))
            throw new PayrollProblem(400,"INVALID_PAYROLL_RUN");
        PayrollRules.text(documentNumber,64);
        lines=List.copyOf(lines);
        if(lines.isEmpty() || lines.size()>500 || lines.stream().map(PayrollLine::employeeId).distinct().count()!=lines.size()
                || !taxPolicy.covers(period) || !PayrollTotals.from(lines).equals(totals)
                || lines.stream().anyMatch(line->!period.equals(line.report().period()) || !taxPolicy.id().equals(line.calculation().policyId()))
                || "FINALIZED".equals(state)!=(registerDocumentId!=null))
            throw new PayrollProblem(422,"INVALID_PAYROLL_SNAPSHOT");
    }
    public PayrollRun finalized(UUID documentId) {
        if (!state.equals("CALCULATED")) throw new PayrollProblem(409,"RUN_NOT_CALCULATED");
        return new PayrollRun(period,paymentDate,documentNumber,"FINALIZED",projectRevision,project,taxPolicy,lines,totals,documentId);
    }
}
