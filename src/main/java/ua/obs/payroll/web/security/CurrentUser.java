package ua.obs.payroll.web.security;

import static java.lang.annotation.ElementType.PARAMETER;
import static java.lang.annotation.RetentionPolicy.RUNTIME;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

@Documented
@Target(PARAMETER)
@Retention(RUNTIME)
@AuthenticationPrincipal
public @interface CurrentUser {
}
