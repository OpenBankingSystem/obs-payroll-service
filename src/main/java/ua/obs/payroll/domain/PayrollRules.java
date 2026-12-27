package ua.obs.payroll.domain;

import java.time.Instant;
import java.util.UUID;
import java.security.SecureRandom;

public final class PayrollRules {
    private static final SecureRandom RANDOM = new SecureRandom();
    private PayrollRules() { }
    public static UUID nextId(Instant now) {
        return new UUID(((now.toEpochMilli() & 0xffffffffffffL) << 16) | 0x7000L | RANDOM.nextInt(4096),
                (RANDOM.nextLong() & 0x3fffffffffffffffL) | 0x8000000000000000L);
    }
    public static String text(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max || value.codePoints().anyMatch(Character::isISOControl))
            throw new PayrollProblem(400, "INVALID_TEXT");
        return value;
    }
    public static String iban(String value) {
        if (value == null || !value.matches("UA[0-9]{27}")) throw new PayrollProblem(400, "INVALID_UKRAINIAN_IBAN");
        String digits = value.substring(4) + "3010" + value.substring(2,4);
        int remainder = 0;
        for (int position=0;position<digits.length();position++) remainder = (remainder*10+digits.charAt(position)-'0')%97;
        if (remainder != 1) throw new PayrollProblem(400, "INVALID_UKRAINIAN_IBAN");
        return value;
    }
    public static String taxId(String value) {
        if (value == null || !value.matches("[0-9]{8}|[0-9]{10}")) throw new PayrollProblem(400, "INVALID_TAX_IDENTIFIER");
        return value;
    }
    public static void revision(long actual, long expected) {
        if (expected < 0) throw new PayrollProblem(400, "INVALID_REVISION");
        if (actual != expected) throw new PayrollProblem(409, "REVISION_CONFLICT");
    }
}
