package ua.obs.payroll.domain.tax;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.compensation.Compensation;
import ua.obs.payroll.domain.compensation.CompensationType;
import ua.obs.payroll.domain.compensation.WorkSummary;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PayrollCalculatorTest {
    private final PayrollCalculator calculator = new PayrollCalculator();
    private final YearMonth period = YearMonth.of(2026, 10);
    private final TaxPolicy policy = TaxPolicy.ukrainian2026(UUID.fromString("11111111-1111-1111-1111-111111111111"));

    @Test
    void settlesMonthlySalaryBonusAndPaidAdvance() {
        PayrollCalculation result = calculator.calculate(period, fixed(3_000_000L),
                work(9_600, 9_600, 500_000, 0, 1_000_000, 3_500_000L, 2_695_000L),
                EmployeeTaxProfile.standard(), policy);
        assertAll(
                () -> assertEquals(3_000_000L, result.grossBaseMinor()),
                () -> assertEquals(3_500_000L, result.grossMinor()),
                () -> assertEquals(630_000L, result.incomeTaxMinor()),
                () -> assertEquals(175_000L, result.militaryLevyMinor()),
                () -> assertEquals(770_000L, result.employerContributionMinor()),
                () -> assertEquals(2_695_000L, result.netMinor()),
                () -> assertEquals(1_695_000L, result.payableNetMinor()),
                () -> assertEquals(4_270_000L, result.employerCostMinor()),
                () -> assertEquals(policy.id(), result.policyId()),
                () -> assertEquals(policy.version(), result.policyVersion()),
                () -> assertEquals(policy.source(), result.policySource()));
    }

    @Test
    void proratesFixedSalaryByActualAndPlannedMinutes() {
        PayrollCalculation result = calculate(fixed(3_000_000), work(4_800, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard());
        assertEquals(1_500_000, result.grossBaseMinor());
        assertEquals(1_155_000, result.netMinor());
    }

    @Test
    void hourlyPayUsesExactMinutesAndRoundsOnlyAtTheMonetaryBoundary() {
        PayrollCalculation result = calculate(new Compensation(CompensationType.HOURLY, 20_001),
                work(61, 0, 1, 2, 0, null, null), secondaryProfile());
        assertAll(
                () -> assertEquals(20_334, result.grossBaseMinor()),
                () -> assertEquals(20_337, result.grossMinor()),
                () -> assertEquals(3_661, result.incomeTaxMinor()),
                () -> assertEquals(1_017, result.militaryLevyMinor()),
                () -> assertEquals(4_474, result.employerContributionMinor()));
    }

    @Test
    void roundsHalfAKopeckUp() {
        PayrollCalculation result = calculate(new Compensation(CompensationType.HOURLY, 1),
                work(30, 0, 0, 0, 0, null, null), secondaryProfile());
        assertEquals(1, result.grossBaseMinor());
    }

    @Test
    void verifiedBenefitReducesPitOnly() {
        EmployeeTaxProfile profile = new EmployeeTaxProfile(ContributionCategory.STANDARD, true, true, true, null,
                new SocialTaxBenefit(policy.standardBenefitMinor(), policy.standardBenefitIncomeThresholdMinor(), "benefit-application-1"));
        PayrollCalculation result = calculate(fixed(450_000), work(9_600, 9_600, 0, 0, 0, null, null), profile);
        assertAll(
                () -> assertEquals(166_400, result.benefitAppliedMinor()),
                () -> assertEquals(283_600, result.incomeTaxBaseMinor()),
                () -> assertEquals(51_048, result.incomeTaxMinor()),
                () -> assertEquals(450_000, result.militaryLevyBaseMinor()),
                () -> assertEquals(22_500, result.militaryLevyMinor()),
                () -> assertEquals(376_452, result.netMinor()));
    }

    @Test
    void benefitAppliesAtTheExactThreshold() {
        EmployeeTaxProfile profile = benefitProfile(166_400, 466_000);
        PayrollCalculation result = calculate(fixed(466_000), work(9_600, 9_600, 0, 0, 0, null, null), profile);
        assertEquals(166_400, result.benefitAppliedMinor());
    }

    @Test
    void bonusCanRemoveBenefitWhenMonthlyIncomeExceedsThreshold() {
        PayrollCalculation result = calculate(fixed(466_000), work(9_600, 9_600, 1, 0, 0, null, null), benefitProfile(166_400, 466_000));
        assertEquals(0, result.benefitAppliedMinor());
        assertEquals(466_001, result.incomeTaxBaseMinor());
    }

    @Test
    void verifiedBenefitCannotMakePitBaseNegative() {
        PayrollCalculation result = calculate(fixed(100_000), work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(166_400, 466_000));
        assertEquals(0, result.incomeTaxBaseMinor());
        assertEquals(0, result.incomeTaxMinor());
        assertEquals(5_000, result.militaryLevyMinor());
    }

    @Test
    void unclaimedBenefitIsNeverAssumed() {
        PayrollCalculation result = calculate(fixed(400_000), work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard());
        assertEquals(0, result.benefitAppliedMinor());
        assertEquals(72_000, result.incomeTaxMinor());
        assertNull(EmployeeTaxProfile.standard().socialTaxBenefit());
    }

    @Test
    void minimumContributionFloorIsAnEmployerExpense() {
        PayrollCalculation result = calculate(fixed(400_000), work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard());
        assertEquals(864_700, result.employerContributionBaseMinor());
        assertEquals(190_234, result.employerContributionMinor());
        assertEquals(308_000, result.netMinor());
        assertEquals(590_234, result.employerCostMinor());
    }

    @Test
    void secondaryEmploymentUsesActualContributionBase() {
        PayrollCalculation result = calculate(fixed(400_000), work(9_600, 9_600, 0, 0, 0, null, null), secondaryProfile());
        assertEquals(400_000, result.employerContributionBaseMinor());
        assertEquals(88_000, result.employerContributionMinor());
    }

    @Test
    void partialEmploymentDoesNotApplyMinimumContributionWithoutAllScheduledDays() {
        EmployeeTaxProfile profile = new EmployeeTaxProfile(ContributionCategory.STANDARD, true, false, true, null, null);
        PayrollCalculation result = calculate(fixed(400_000), work(4_800, 9_600, 0, 0, 0, null, null), profile);
        assertEquals(200_000, result.employerContributionBaseMinor());
    }

    @Test
    void disabilityContributionUsesActualBaseAndReducedRate() {
        EmployeeTaxProfile profile = new EmployeeTaxProfile(ContributionCategory.DISABILITY, true, true, true, "disability-evidence-1", null);
        PayrollCalculation result = calculate(fixed(400_000), work(9_600, 9_600, 0, 0, 0, null, null), profile);
        assertEquals(400_000, result.employerContributionBaseMinor());
        assertEquals(33_640, result.employerContributionMinor());
        assertEquals(308_000, result.netMinor());
    }

    @Test
    void maximumContributionBaseCapsBothCategories() {
        PayrollCalculation standard = calculate(fixed(30_000_000), work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard());
        EmployeeTaxProfile disabilityProfile = new EmployeeTaxProfile(ContributionCategory.DISABILITY, true, true, true, "proof", null);
        PayrollCalculation disability = calculate(fixed(30_000_000), work(9_600, 9_600, 0, 0, 0, null, null), disabilityProfile);
        assertAll(
                () -> assertEquals(17_294_000, standard.employerContributionBaseMinor()),
                () -> assertEquals(3_804_680, standard.employerContributionMinor()),
                () -> assertEquals(17_294_000, disability.employerContributionBaseMinor()),
                () -> assertEquals(1_454_425, disability.employerContributionMinor()),
                () -> assertEquals(30_000_000, standard.incomeTaxBaseMinor()));
    }

    @Test
    void noEarningsDoesNotInventContributionBaseOrNet() {
        PayrollCalculation result = calculate(fixed(3_000_000), work(0, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard());
        assertEquals(0, result.grossMinor());
        assertEquals(0, result.employerContributionMinor());
        assertEquals(0, result.netMinor());
    }

    @Test
    void rejectsClaimedGrossAndNetDiscrepancies() {
        assertProblem("GROSS_AMOUNT_MISMATCH", () -> calculate(fixed(3_000_000), work(9_600, 9_600, 0, 0, 0, 2_999_999L, null), EmployeeTaxProfile.standard()));
        assertProblem("NET_AMOUNT_MISMATCH", () -> calculate(fixed(3_000_000), work(9_600, 9_600, 0, 0, 0, null, 2_309_999L), EmployeeTaxProfile.standard()));
    }

    @Test
    void paidAdvanceCannotExceedMonthlyNet() {
        assertProblem("ADVANCE_EXCEEDS_NET", () -> calculate(fixed(3_000_000), work(9_600, 9_600, 0, 0, 2_310_001, null, null), EmployeeTaxProfile.standard()));
    }

    @Test
    void paidAdvanceDoesNotChangeGrossOrMonthlyTaxes() {
        PayrollCalculation noAdvance = calculate(fixed(3_000_000), work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard());
        PayrollCalculation advance = calculate(fixed(3_000_000), work(9_600, 9_600, 0, 0, 2_310_000, null, 2_310_000L), EmployeeTaxProfile.standard());
        assertEquals(noAdvance.incomeTaxMinor(), advance.incomeTaxMinor());
        assertEquals(noAdvance.militaryLevyMinor(), advance.militaryLevyMinor());
        assertEquals(noAdvance.employerContributionMinor(), advance.employerContributionMinor());
        assertEquals(0, advance.payableNetMinor());
    }

    @Test
    void rejectsUnknownPeriodPolicyInsteadOfReusingPreviousYear() {
        assertProblem("TAX_POLICY_UNAVAILABLE", () -> calculator.calculate(YearMonth.of(2027, 1), fixed(3_000_000),
                work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard(), policy));
        assertFalse(policy.covers(YearMonth.of(2025, 12)));
        assertTrue(policy.covers(YearMonth.of(2026, 1)));
        assertTrue(policy.covers(YearMonth.of(2026, 12)));
    }

    @Test
    void policyMustCoverWholeMonth() {
        TaxPolicy partial = revisedPolicy(LocalDate.of(2026, 10, 2), LocalDate.of(2026, 12, 31), new BigDecimal("0.18"));
        assertProblem("TAX_POLICY_UNAVAILABLE", () -> calculator.calculate(period, fixed(3_000_000),
                work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard(), partial));
    }

    @Test
    void usesSuppliedPolicyRatesAndRetainsVersion() {
        TaxPolicy revised = revisedPolicy(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), new BigDecimal("0.19"));
        PayrollCalculation result = calculator.calculate(period, fixed(3_000_000), work(9_600, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard(), revised);
        assertEquals(570_000, result.incomeTaxMinor());
        assertEquals("revision-2", result.policyVersion());
    }

    @Test
    void refusesOverflowInGrossAndHourlyArithmetic() {
        assertProblem("PAYROLL_AMOUNT_OVERFLOW", () -> calculate(fixed(Long.MAX_VALUE), work(9_600, 9_600, 1, 0, 0, null, null), secondaryProfile()));
        assertProblem("PAYROLL_AMOUNT_OVERFLOW", () -> calculate(new Compensation(CompensationType.HOURLY, Long.MAX_VALUE), work(61, 0, 0, 0, 0, null, null), secondaryProfile()));
    }

    @Test
    void rejectsImpossibleFixedAndCalendarMinutes() {
        assertProblem("INVALID_FIXED_WORK_MINUTES", () -> calculate(fixed(3_000_000), work(1, 0, 0, 0, 0, null, null), EmployeeTaxProfile.standard()));
        assertProblem("INVALID_FIXED_WORK_MINUTES", () -> calculate(fixed(3_000_000), work(9_601, 9_600, 0, 0, 0, null, null), EmployeeTaxProfile.standard()));
        assertProblem("INVALID_WORK_MINUTES", () -> calculate(new Compensation(CompensationType.HOURLY, 10_000), work(44_641, 0, 0, 0, 0, null, null), secondaryProfile()));
    }

    @Test
    void requiresExplicitEvidenceForTaxPrivileges() {
        assertProblem("DISABILITY_EVIDENCE_REQUIRED", () -> new EmployeeTaxProfile(ContributionCategory.DISABILITY, true, true, true, null, null));
        assertProblem("INVALID_TAX_BENEFIT", () -> new SocialTaxBenefit(166_400, 466_000, " "));
    }

    @Test
    void rejectsBenefitsFromAnotherYearAndArbitraryThresholds() {
        assertProblem("TAX_BENEFIT_POLICY_MISMATCH", () -> calculate(fixed(400_000),
                work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(151_400, 424_000)));
        assertProblem("TAX_BENEFIT_POLICY_MISMATCH", () -> calculate(fixed(400_000),
                work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(166_400, 500_000)));
        assertProblem("TAX_BENEFIT_POLICY_MISMATCH", () -> calculate(fixed(400_000),
                work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(166_401, 466_000)));
    }

    @Test
    void supportsVerifiedChildBenefitsAndMixedDisabilityChildAmounts() {
        PayrollCalculation children = calculate(fixed(900_000), work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(332_800, 932_000));
        PayrollCalculation mixedChildren = calculate(fixed(900_000), work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(416_000, 932_000));
        assertEquals(332_800, children.benefitAppliedMinor());
        assertEquals(416_000, mixedChildren.benefitAppliedMinor());
        assertEquals(45_000, mixedChildren.militaryLevyMinor());
    }

    @Test
    void supportsVerifiedOneHundredFiftyAndTwoHundredPercentBenefits() {
        PayrollCalculation increased = calculate(fixed(400_000), work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(249_600, 466_000));
        PayrollCalculation doubled = calculate(fixed(400_000), work(9_600, 9_600, 0, 0, 0, null, null), benefitProfile(332_800, 466_000));
        assertEquals(249_600, increased.benefitAppliedMinor());
        assertEquals(332_800, doubled.benefitAppliedMinor());
    }

    @Test
    void refusesInvalidMoneyRatesAndMissingInputs() {
        assertProblem("INVALID_COMPENSATION", () -> fixed(0));
        assertProblem("INVALID_COMPENSATION", () -> new Compensation(null, 1));
        assertProblem("INVALID_WORK_SUMMARY", () -> work(1, 1, -1, 0, 0, null, null));
        assertProblem("INVALID_WORK_SUMMARY", () -> work(1, 1, 0, 0, 0, -1L, null));
        assertProblem("PAYROLL_INPUT_REQUIRED", () -> calculator.calculate(null, fixed(1), work(1, 1, 0, 0, 0, null, null), secondaryProfile(), policy));
        assertProblem("INVALID_TAX_POLICY", () -> revisedPolicy(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), new BigDecimal("0.96")));
    }

    private PayrollCalculation calculate(Compensation compensation, WorkSummary work, EmployeeTaxProfile profile) {
        return calculator.calculate(period, compensation, work, profile, policy);
    }

    private Compensation fixed(long rate) {
        return new Compensation(CompensationType.FIXED, rate);
    }

    private WorkSummary work(long worked, long planned, long bonus, long adjustment, long advances, Long gross, Long net) {
        return new WorkSummary(worked, planned, bonus, adjustment, advances, gross, net);
    }

    private EmployeeTaxProfile secondaryProfile() {
        return new EmployeeTaxProfile(ContributionCategory.STANDARD, false, true, true, null, null);
    }

    private EmployeeTaxProfile benefitProfile(long benefit, long threshold) {
        return new EmployeeTaxProfile(ContributionCategory.STANDARD, true, true, true, null,
                new SocialTaxBenefit(benefit, threshold, "verified-application"));
    }

    private TaxPolicy revisedPolicy(LocalDate from, LocalDate to, BigDecimal rate) {
        return new TaxPolicy(UUID.randomUUID(), "revision-2", from, to, rate,
                policy.militaryLevyRate(), policy.employerContributionRate(), policy.disabilityContributionRate(),
                policy.minimumWageMinor(), policy.maximumContributionBaseMinor(), policy.standardBenefitMinor(),
                policy.standardBenefitIncomeThresholdMinor(), "verified-source");
    }

    private void assertProblem(String code, Runnable action) {
        PayrollProblem exception = assertThrows(PayrollProblem.class, action::run);
        assertEquals(code, exception.code());
    }
}
