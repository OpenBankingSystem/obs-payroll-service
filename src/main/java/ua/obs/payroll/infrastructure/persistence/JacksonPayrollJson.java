package ua.obs.payroll.infrastructure.persistence;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.payroll.application.port.PayrollJson;
import ua.obs.payroll.domain.PayrollProblem;

@Component
public class JacksonPayrollJson implements PayrollJson {
    private final JsonMapper mapper;
    public JacksonPayrollJson(JsonMapper mapper) { this.mapper=mapper; }
    public String write(Object value) { return mapper.writeValueAsString(value); }
    public <T> T read(String value,Class<T> type) {
        try { return mapper.readValue(value,type); }
        catch (RuntimeException exception) { throw new PayrollProblem(500,"INVALID_STORED_PAYROLL_DATA"); }
    }
}
