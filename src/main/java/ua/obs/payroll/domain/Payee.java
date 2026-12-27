package ua.obs.payroll.domain;

public record Payee(String name, String taxId, String iban, String bankName, String budgetCode) {
    public Payee {
        PayrollRules.text(name,140); PayrollRules.taxId(taxId); PayrollRules.iban(iban); PayrollRules.text(bankName,140);
        if (budgetCode != null && !budgetCode.matches("[0-9]{8}")) throw new PayrollProblem(400,"INVALID_BUDGET_CODE");
    }
}
