package ua.obs.payroll.domain;

import java.util.List;

public record PayrollTotals(long grossMinor,long incomeTaxMinor,long militaryLevyMinor,long contributionMinor,
        long netMinor,long payableNetMinor,long employerCostMinor,long incomeTaxPayableMinor,
        long militaryLevyPayableMinor,long contributionPayableMinor) {
    public static PayrollTotals from(List<PayrollLine> lines) {
        try {
            long[] totals = new long[10];
            for (PayrollLine line : lines) {
                long[] values={line.calculation().grossMinor(),line.calculation().incomeTaxMinor(),line.calculation().militaryLevyMinor(),
                        line.calculation().employerContributionMinor(),line.calculation().netMinor(),line.calculation().payableNetMinor(),
                        line.calculation().employerCostMinor(),line.incomeTaxPayableMinor(),line.militaryLevyPayableMinor(),line.contributionPayableMinor()};
                for(int index=0;index<totals.length;index++) totals[index]=Math.addExact(totals[index],values[index]);
            }
            return new PayrollTotals(totals[0],totals[1],totals[2],totals[3],totals[4],totals[5],totals[6],totals[7],totals[8],totals[9]);
        } catch(ArithmeticException exception) { throw new PayrollProblem(422,"PAYROLL_TOTAL_OVERFLOW"); }
    }
}
