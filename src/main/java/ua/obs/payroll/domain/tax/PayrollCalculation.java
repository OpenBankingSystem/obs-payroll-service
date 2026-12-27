package ua.obs.payroll.domain.tax;

import java.util.UUID;

/** Settlement snapshot, including tax bases and exact policy provenance. All amounts are UAH minor units. */
public record PayrollCalculation(
        long grossBaseMinor,
        long bonusMinor,
        long adjustmentsMinor,
        long grossMinor,
        long benefitAppliedMinor,
        long incomeTaxBaseMinor,
        long incomeTaxMinor,
        long militaryLevyBaseMinor,
        long militaryLevyMinor,
        long employerContributionBaseMinor,
        long employerContributionMinor,
        long netMinor,
        long advancesPaidMinor,
        long payableNetMinor,
        long employerCostMinor,
        UUID policyId,
        String policyVersion,
        String policySource) {
}
