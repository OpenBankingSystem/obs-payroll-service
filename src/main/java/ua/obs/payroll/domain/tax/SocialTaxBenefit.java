package ua.obs.payroll.domain.tax;

import ua.obs.payroll.domain.PayrollProblem;

/** Explicitly verified PIT benefit; the calculator does not infer entitlement. */
public record SocialTaxBenefit(long benefitMinor, long incomeThresholdMinor, String evidenceReference) {
    public SocialTaxBenefit {
        if (benefitMinor <= 0 || incomeThresholdMinor <= 0
                || evidenceReference == null || evidenceReference.isBlank()) {
            throw new PayrollProblem(400, "INVALID_TAX_BENEFIT", "Positive benefit, threshold and evidence reference are required");
        }
    }
}
