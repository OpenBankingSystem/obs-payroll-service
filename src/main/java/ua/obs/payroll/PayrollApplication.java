package ua.obs.payroll;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import ua.obs.tls.HybridTls;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class PayrollApplication {
    public static void main(String[] arguments) {
        HybridTls.require();
        SpringApplication.run(PayrollApplication.class, arguments);
    }
    @Bean Clock clock() { return Clock.systemUTC(); }
}
