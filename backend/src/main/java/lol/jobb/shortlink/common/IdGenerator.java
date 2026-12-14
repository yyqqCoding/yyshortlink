package lol.jobb.shortlink.common;

import java.security.SecureRandom;

public final class IdGenerator {

    private static final char[] C = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();

    private static final SecureRandom R = new SecureRandom();

    private IdGenerator() {
    }

    public static String shortCode() {
        StringBuilder b = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            b.append(C[R.nextInt(C.length)]);
        }
        return b.toString();
    }
}
