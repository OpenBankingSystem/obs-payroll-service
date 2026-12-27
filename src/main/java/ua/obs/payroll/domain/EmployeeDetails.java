package ua.obs.payroll.domain;

import java.time.LocalDate;
import java.util.UUID;
import ua.obs.payroll.domain.compensation.Compensation;
import ua.obs.payroll.domain.tax.EmployeeTaxProfile;

public record EmployeeDetails(String externalReference, UUID userId, String employeeNumber, String fullName,
        String taxId, LocalDate birthDate, LocalDate hiredDate, LocalDate terminatedDate, String department,
        String position, String recipientIban, String bankName, String bankEmployeeReference, UUID cardId,
        UUID storedCardToken, Compensation compensation, EmployeeTaxProfile taxProfile, boolean active) {
    public EmployeeDetails {
        PayrollRules.text(externalReference,128); PayrollRules.text(employeeNumber,64); PayrollRules.text(fullName,140);
        if (taxId == null || !taxId.matches("[0-9]{10}")) throw new PayrollProblem(400,"EMPLOYEE_RNOKPP_REQUIRED");
        PayrollRules.iban(recipientIban); PayrollRules.text(bankName,140);
        if (hiredDate == null || terminatedDate != null && terminatedDate.isBefore(hiredDate)
                || birthDate != null && !birthDate.isBefore(hiredDate) || compensation == null || taxProfile == null)
            throw new PayrollProblem(400,"INVALID_EMPLOYEE_DETAILS");
        if (department != null) PayrollRules.text(department,128);
        if (position != null) PayrollRules.text(position,128);
        if (bankEmployeeReference != null) PayrollRules.text(bankEmployeeReference,128);
    }
    @Override public String toString() { return "EmployeeDetails[personalData=REDACTED]"; }
    public EmployeeDetails withCompensation(Compensation value) {
        return new EmployeeDetails(externalReference,userId,employeeNumber,fullName,taxId,birthDate,hiredDate,terminatedDate,
                department,position,recipientIban,bankName,bankEmployeeReference,cardId,storedCardToken,value,taxProfile,active);
    }

}
