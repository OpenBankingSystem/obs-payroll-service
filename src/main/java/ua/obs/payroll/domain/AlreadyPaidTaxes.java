package ua.obs.payroll.domain;
public record AlreadyPaidTaxes(long incomeTaxMinor, long militaryLevyMinor, long contributionMinor) {
    public AlreadyPaidTaxes {
        if (incomeTaxMinor < 0 || militaryLevyMinor < 0 || contributionMinor < 0) throw new PayrollProblem(400,"INVALID_PAID_TAXES");
    }
    public static AlreadyPaidTaxes none() { return new AlreadyPaidTaxes(0,0,0); }
}
