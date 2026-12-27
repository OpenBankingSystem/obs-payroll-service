package ua.obs.payroll.domain;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import ua.obs.payroll.domain.compensation.Compensation;
import ua.obs.payroll.domain.compensation.WorkSummary;

public record MonthlyReport(YearMonth period, String basis, Compensation appliedCompensation, WorkSummary work,
        AlreadyPaidTaxes alreadyPaidTaxes, List<UUID> supportingDocuments, String externalReference, ua.obs.payroll.domain.tax.EmployeeTaxProfile appliedTaxProfile) {
    public MonthlyReport(YearMonth period,String basis,Compensation appliedCompensation,WorkSummary work,
            AlreadyPaidTaxes alreadyPaidTaxes,List<UUID> supportingDocuments,String externalReference) {
        this(period,basis,appliedCompensation,work,alreadyPaidTaxes,supportingDocuments,externalReference,null);
    }
    public MonthlyReport {
        if (period == null || !("DAILY".equals(basis) || "MONTHLY".equals(basis)) || appliedCompensation == null || work == null)
            throw new PayrollProblem(400,"INVALID_MONTHLY_REPORT");
        alreadyPaidTaxes = alreadyPaidTaxes == null ? AlreadyPaidTaxes.none() : alreadyPaidTaxes;
        supportingDocuments = supportingDocuments == null ? List.of() : List.copyOf(supportingDocuments);
        if (supportingDocuments.size()>32) throw new PayrollProblem(400,"TOO_MANY_SUPPORTING_DOCUMENTS");
        if ((work.advancesPaidMinor()>0 || alreadyPaidTaxes.incomeTaxMinor()>0 || alreadyPaidTaxes.militaryLevyMinor()>0
                || alreadyPaidTaxes.contributionMinor()>0) && supportingDocuments.isEmpty())
            throw new PayrollProblem(400,"PAID_AMOUNT_EVIDENCE_REQUIRED");
        PayrollRules.text(externalReference,128);
    }
}
