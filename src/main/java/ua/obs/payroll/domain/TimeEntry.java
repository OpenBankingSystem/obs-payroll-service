package ua.obs.payroll.domain;

import java.time.LocalDate;

public record TimeEntry(LocalDate date, long workedMinutes, long plannedMinutes, String externalReference, String note) {
    public TimeEntry {
        if (date == null || workedMinutes < 0 || workedMinutes > 1440 || plannedMinutes < 0 || plannedMinutes > 1440)
            throw new PayrollProblem(400,"INVALID_TIME_ENTRY");
        PayrollRules.text(externalReference,128);
        if (note != null) PayrollRules.text(note,256);
    }
}
