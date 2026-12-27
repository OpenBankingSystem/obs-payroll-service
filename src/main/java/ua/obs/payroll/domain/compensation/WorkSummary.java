package ua.obs.payroll.domain.compensation;

import ua.obs.payroll.domain.PayrollProblem;

/** Monthly settlement input. Claims are reconciled with calculated monthly totals. */
public record WorkSummary(
        long workedMinutes,
        long plannedMinutes,
        long bonusMinor,
        long adjustmentsMinor,
        long advancesPaidMinor,
        Long claimedGrossMinor,
        Long claimedNetMinor) {

    public WorkSummary {
        if (workedMinutes < 0 || plannedMinutes < 0 || bonusMinor < 0 || adjustmentsMinor < 0 || advancesPaidMinor < 0
                || (claimedGrossMinor != null && claimedGrossMinor < 0)
                || (claimedNetMinor != null && claimedNetMinor < 0)) {
            throw new PayrollProblem(400, "INVALID_WORK_SUMMARY", "Minutes and monetary amounts must be non-negative");
        }
    }
}
