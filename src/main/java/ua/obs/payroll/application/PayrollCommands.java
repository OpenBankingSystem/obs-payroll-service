package ua.obs.payroll.application;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
public final class PayrollCommands {
    private PayrollCommands() { }
    public record ReportItem(UUID employeeId,Long expectedRevision,ua.obs.payroll.domain.MonthlyReport details) { }
    public record Reports(List<ReportItem> reports) {
        public Reports {
            if (reports==null || reports.isEmpty() || reports.size()>500) throw new ua.obs.payroll.domain.PayrollProblem(400,"INVALID_REPORT_BATCH");
            reports=List.copyOf(reports);
            if(reports.stream().anyMatch(item->item.employeeId()==null || item.expectedRevision()==null || item.details()==null)
                || reports.stream().map(ReportItem::employeeId).distinct().count()!=reports.size())
                throw new ua.obs.payroll.domain.PayrollProblem(400,"INVALID_REPORT_BATCH");
        }
    }
    public record ReportResults(List<ua.obs.payroll.domain.RecordSnapshot> reports) {
        public ReportResults { reports=List.copyOf(reports); }
    }
    public record Calculate(YearMonth period,LocalDate paymentDate,String documentNumber,List<UUID> employeeIds) {
        public Calculate { employeeIds=employeeIds==null?List.of():List.copyOf(employeeIds); }
    }
}
