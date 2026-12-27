package ua.obs.payroll.domain.compensation;

import ua.obs.payroll.domain.PayrollProblem;

/** The agreed monthly salary or hourly rate, in UAH minor units. */
public record Compensation(CompensationType type, long rateMinor) {
    public Compensation {
        if (type == null || rateMinor <= 0) {
            throw new PayrollProblem(400, "INVALID_COMPENSATION", "Compensation type and a positive rate are required");
        }
    }
}
