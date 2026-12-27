package ua.obs.payroll.domain;

import java.util.UUID;
import ua.obs.payroll.domain.tax.PayrollCalculation;

public record PayrollLine(UUID id, UUID employeeId, long employeeRevision, long reportRevision,
        EmployeeDetails employee, MonthlyReport report, PayrollCalculation calculation,
        long incomeTaxPayableMinor, long militaryLevyPayableMinor, long contributionPayableMinor) {
    public PayrollLine {
        if(id==null || employeeId==null || employeeRevision<1 || reportRevision<1 || employee==null || report==null || calculation==null)
            throw new PayrollProblem(400,"INVALID_PAYROLL_LINE");
        if(incomeTaxPayableMinor<0 || militaryLevyPayableMinor<0 || contributionPayableMinor<0
                || incomeTaxPayableMinor!=calculation.incomeTaxMinor()-report.alreadyPaidTaxes().incomeTaxMinor()
                || militaryLevyPayableMinor!=calculation.militaryLevyMinor()-report.alreadyPaidTaxes().militaryLevyMinor()
                || contributionPayableMinor!=calculation.employerContributionMinor()-report.alreadyPaidTaxes().contributionMinor())
            throw new PayrollProblem(422,"INVALID_TAX_REMAINDER");
    }
}
