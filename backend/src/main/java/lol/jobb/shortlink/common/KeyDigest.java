package lol.jobb.shortlink.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class KeyDigest {

    private KeyDigest() {
    }

    public static byte[] hash(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
