package ua.obs.payroll.application.port;
import java.util.UUID;
public interface ProjectScope { void requireProject(UUID clientId, UUID projectId); }
