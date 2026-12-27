package ua.obs.payroll.domain;

import java.time.LocalDate;
import java.util.UUID;

public record ProjectDetails(String legalName, String legalTaxId, String providerCode, String bankProjectReference,
        String contractNumber, LocalDate contractDate, UUID sourceAccountId, UUID commissionAccountId,
        String transitIban, Payee incomeTaxRecipient, Payee militaryLevyRecipient, Payee contributionRecipient) {
    public ProjectDetails {
        PayrollRules.text(legalName,140); PayrollRules.taxId(legalTaxId); PayrollRules.text(contractNumber,64);
        if (providerCode == null || !providerCode.matches("[A-Z0-9_-]{1,32}") || contractDate == null || sourceAccountId == null)
            throw new PayrollProblem(400,"INVALID_PROJECT_DETAILS");
        if (bankProjectReference != null) PayrollRules.text(bankProjectReference,128);
        if (transitIban != null) PayrollRules.iban(transitIban);
        if (incomeTaxRecipient == null || militaryLevyRecipient == null || contributionRecipient == null)
            throw new PayrollProblem(400,"TAX_RECIPIENTS_REQUIRED");
        if (incomeTaxRecipient.budgetCode() == null || militaryLevyRecipient.budgetCode() == null)
            throw new PayrollProblem(400,"BUDGET_CODE_REQUIRED");
    }
}
