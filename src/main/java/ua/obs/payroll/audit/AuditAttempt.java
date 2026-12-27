package ua.obs.payroll.audit;

import java.lang.annotation.*;
/** Only attempt/failure capture. Successful events are written explicitly inside mutation transactions. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AuditAttempt {
    String action();
    String operation() default "UPDATE";
    String resourceType();
    int resourceIndex() default -1;
    int clientIndex() default -1;
    int callerIndex() default -1;
    int employeeIndex() default -1;
    String job() default "";
}
