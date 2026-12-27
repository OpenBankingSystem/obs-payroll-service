package ua.obs.payroll.domain.tax;

import ua.obs.payroll.domain.PayrollProblem;

/** Eligibility is confirmed by the employer and retained with the employee profile. */
public record EmployeeTaxProfile(
        ContributionCategory contributionCategory,
        boolean primaryEmployment,
        boolean fullMonthOrAllScheduledDays,
        boolean minimumContributionEligible,
        String supportingDocumentReference,
        SocialTaxBenefit socialTaxBenefit) {

    public EmployeeTaxProfile {
        if (contributionCategory == null) {
            throw new PayrollProblem(400, "INVALID_TAX_PROFILE", "Contribution category is required");
        }
        if (contributionCategory == ContributionCategory.DISABILITY
                && (supportingDocumentReference == null || supportingDocumentReference.isBlank())) {
            throw new PayrollProblem(400, "DISABILITY_EVIDENCE_REQUIRED", "Disability contribution requires a supporting document reference");
        }
    }

    public static EmployeeTaxProfile standard() {
        return new EmployeeTaxProfile(ContributionCategory.STANDARD, true, true, true, null, null);
    }

    public boolean requiresMinimumContribution() {
        return contributionCategory == ContributionCategory.STANDARD
                && primaryEmployment && fullMonthOrAllScheduledDays && minimumContributionEligible;
    }
}
