package ua.obs.payroll.domain.tax;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import ua.obs.payroll.domain.compensation.Compensation;
import ua.obs.payroll.domain.compensation.CompensationType;
import ua.obs.payroll.domain.compensation.WorkSummary;
import ua.obs.payroll.domain.PayrollProblem;

/** Pure monthly payroll calculation with no database, HTTP or framework dependencies. */
public final class PayrollCalculator {

    public PayrollCalculation calculate(YearMonth period, Compensation compensation, WorkSummary work,
                                        EmployeeTaxProfile profile, TaxPolicy policy) {
        if (period == null || compensation == null || work == null || profile == null || policy == null) {
            throw new PayrollProblem(400, "PAYROLL_INPUT_REQUIRED", "Period, compensation, work, employee profile and policy are required");
        }
        if (!policy.covers(period)) {
            throw new PayrollProblem(409, "TAX_POLICY_UNAVAILABLE", "A verified tax policy must cover the entire payroll month");
        }
        validateBenefit(profile.socialTaxBenefit(), policy);
        if (work.workedMinutes() > period.lengthOfMonth() * 24L * 60L
                || work.plannedMinutes() > period.lengthOfMonth() * 24L * 60L) {
            throw new PayrollProblem(400, "INVALID_WORK_MINUTES", "Work minutes cannot exceed calendar minutes in the payroll month");
        }
        if (compensation.type() == CompensationType.FIXED
                && (work.plannedMinutes() == 0 || work.workedMinutes() > work.plannedMinutes())) {
            throw new PayrollProblem(400, "INVALID_FIXED_WORK_MINUTES", "Fixed salary requires positive planned minutes and worked minutes within the plan");
        }
        try {
            long divisor = compensation.type() == CompensationType.HOURLY ? 60L : work.plannedMinutes();
            long base = BigDecimal.valueOf(compensation.rateMinor()).multiply(BigDecimal.valueOf(work.workedMinutes()))
                    .divide(BigDecimal.valueOf(divisor), 0, RoundingMode.HALF_UP).longValueExact();
            long gross = Math.addExact(Math.addExact(base, work.bonusMinor()), work.adjustmentsMinor());
            long benefit = applicableBenefit(gross, profile.socialTaxBenefit());
            long incomeTaxBase = gross - benefit;
            long incomeTax = percentage(incomeTaxBase, policy.incomeTaxRate());
            long militaryLevy = percentage(gross, policy.militaryLevyRate());
            long contributionBase = gross;
            if (gross > 0 && profile.requiresMinimumContribution()) {
                contributionBase = Math.max(contributionBase, policy.minimumWageMinor());
            }
            contributionBase = Math.min(contributionBase, policy.maximumContributionBaseMinor());
            BigDecimal contributionRate = profile.contributionCategory() == ContributionCategory.DISABILITY
                    ? policy.disabilityContributionRate() : policy.employerContributionRate();
            long contribution = percentage(contributionBase, contributionRate);
            long net = Math.subtractExact(Math.subtractExact(gross, incomeTax), militaryLevy);
            if (net < 0) {
                throw new PayrollProblem(422, "WITHHOLDING_EXCEEDS_GROSS", "Rounded withholding exceeds gross income");
            }
            if (work.advancesPaidMinor() > net) {
                throw new PayrollProblem(422, "ADVANCE_EXCEEDS_NET", "Already paid advances cannot exceed monthly net income");
            }
            if (work.claimedGrossMinor() != null && work.claimedGrossMinor() != gross) {
                throw new PayrollProblem(422, "GROSS_AMOUNT_MISMATCH", "Submitted gross income differs from calculated income");
            }
            if (work.claimedNetMinor() != null && work.claimedNetMinor() != net) {
                throw new PayrollProblem(422, "NET_AMOUNT_MISMATCH", "Submitted net income differs from calculated monthly net income");
            }
            long payable = Math.subtractExact(net, work.advancesPaidMinor());
            long employerCost = Math.addExact(gross, contribution);
            return new PayrollCalculation(base, work.bonusMinor(), work.adjustmentsMinor(), gross, benefit,
                    incomeTaxBase, incomeTax, gross, militaryLevy, contributionBase, contribution, net,
                    work.advancesPaidMinor(), payable, employerCost, policy.id(), policy.version(), policy.source());
        } catch (ArithmeticException exception) {
            throw new PayrollProblem(422, "PAYROLL_AMOUNT_OVERFLOW", "Payroll amount exceeds the supported minor-unit range");
        }
    }

    private long applicableBenefit(long gross, SocialTaxBenefit benefit) {
        if (benefit == null || gross > benefit.incomeThresholdMinor()) {
            return 0L;
        }
        return Math.min(gross, benefit.benefitMinor());
    }

    private void validateBenefit(SocialTaxBenefit benefit, TaxPolicy policy) {
        if (benefit == null) {
            return;
        }
        if (policy.standardBenefitMinor() == 0 || policy.standardBenefitIncomeThresholdMinor() == 0
                || benefit.benefitMinor() < policy.standardBenefitMinor()
                || benefit.incomeThresholdMinor() < policy.standardBenefitIncomeThresholdMinor()
                || benefit.incomeThresholdMinor() % policy.standardBenefitIncomeThresholdMinor() != 0) {
            throw new PayrollProblem(422, "TAX_BENEFIT_POLICY_MISMATCH", "Benefit and income threshold must match the effective policy");
        }
        BigDecimal basicBenefit = BigDecimal.valueOf(policy.standardBenefitMinor());
        BigDecimal twiceBenefit = BigDecimal.valueOf(benefit.benefitMinor()).multiply(BigDecimal.valueOf(2L));
        long thresholdMultiplier = benefit.incomeThresholdMinor() / policy.standardBenefitIncomeThresholdMinor();
        BigDecimal maximumBenefit = basicBenefit.multiply(BigDecimal.valueOf(2L)).multiply(BigDecimal.valueOf(thresholdMultiplier));
        if (twiceBenefit.remainder(basicBenefit).signum() != 0
                || BigDecimal.valueOf(benefit.benefitMinor()).compareTo(maximumBenefit) > 0) {
            throw new PayrollProblem(422, "TAX_BENEFIT_POLICY_MISMATCH", "Verified benefit must use statutory increments within the effective income threshold");
        }
    }

    private long percentage(long baseMinor, BigDecimal rate) {
        return BigDecimal.valueOf(baseMinor).multiply(rate).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }
}
