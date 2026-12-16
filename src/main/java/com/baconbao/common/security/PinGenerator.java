package com.baconbao.common.security;

import java.security.SecureRandom;
import java.util.Locale;

/**
 * Generates cryptographically random Host IDs and session PINs.
 */
public final class PinGenerator {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int HOST_ID_MIN = 100_000_000;
    private static final int HOST_ID_BOUND = 900_000_000;
    private static final int PIN_BOUND = 1_000_000;

    private PinGenerator() {
    }

    /**
     * Generates a 9-digit Host ID string that never starts with {@code '0'}.
     */
    public static String generateHostId() {
        int id = HOST_ID_MIN + SECURE_RANDOM.nextInt(HOST_ID_BOUND);
        return Integer.toString(id);
    }

    /**
     * Generates a zero-padded 6-digit numeric session PIN string.
     */
    public static String generatePin() {
        int pin = SECURE_RANDOM.nextInt(PIN_BOUND);
        return String.format(Locale.ROOT, "%06d", pin);
    }
}
