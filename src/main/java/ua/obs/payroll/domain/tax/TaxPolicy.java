package ua.obs.payroll.domain.tax;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import ua.obs.payroll.domain.PayrollProblem;

/** An immutable policy revision loaded from persisted effective-date rules. Rates are fractions. */
public record TaxPolicy(
        UUID id,
        String version,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        BigDecimal incomeTaxRate,
        BigDecimal militaryLevyRate,
        BigDecimal employerContributionRate,
        BigDecimal disabilityContributionRate,
        long minimumWageMinor,
        long maximumContributionBaseMinor,
        long standardBenefitMinor,
        long standardBenefitIncomeThresholdMinor,
        String source) {

    public TaxPolicy {
        if (id == null || version == null || version.isBlank() || source == null || source.isBlank()
                || effectiveFrom == null || effectiveTo == null || effectiveTo.isBefore(effectiveFrom)
                || minimumWageMinor <= 0 || maximumContributionBaseMinor < minimumWageMinor
                || standardBenefitMinor < 0 || standardBenefitIncomeThresholdMinor < 0
                || (standardBenefitMinor == 0) != (standardBenefitIncomeThresholdMinor == 0)
                || standardBenefitMinor > standardBenefitIncomeThresholdMinor
                || !validRate(incomeTaxRate) || !validRate(militaryLevyRate)
                || !validRate(employerContributionRate) || !validRate(disabilityContributionRate)) {
            throw new PayrollProblem(400, "INVALID_TAX_POLICY", "Tax policy dates, rates, monetary thresholds and provenance are required");
        }
        if (incomeTaxRate.add(militaryLevyRate).compareTo(BigDecimal.ONE) > 0) {
            throw new PayrollProblem(400, "INVALID_TAX_POLICY", "Combined employee withholding rates cannot exceed one");
        }
    }

    public boolean covers(YearMonth period) {
        return period != null && !period.atDay(1).isBefore(effectiveFrom) && !period.atEndOfMonth().isAfter(effectiveTo);
    }

    /** Initial revision only; calculations always receive a policy from the application repository. */
    public static TaxPolicy ukrainian2026(UUID id) {
        return new TaxPolicy(id, "UA-PAYROLL-2026-1", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("0.18"), new BigDecimal("0.05"), new BigDecimal("0.22"), new BigDecimal("0.0841"),
                864_700L, 17_294_000L, 166_400L, 466_000L,
                "https://zak.tax.gov.ua/media-ark/news-ark/print-1006220.html;"
                        + "https://zir.tax.gov.ua/main/bz/view/?id=43964&src=ques;"
                        + "https://tax.gov.ua/media-tsentr/novini/1027455.html;"
                        + "https://dp.tax.gov.ua/media-ark/news-ark/1044957.html");
    }

    private static boolean validRate(BigDecimal rate) {
        return rate != null && rate.signum() >= 0 && rate.compareTo(BigDecimal.ONE) <= 0;
    }
}
