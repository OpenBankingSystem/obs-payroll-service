package ua.obs.payroll.application.port;
public interface PayrollJson { String write(Object value); <T> T read(String data,Class<T> type); }
