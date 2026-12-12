package cn.shuai.learn.ratelimiter.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class SubjectKeyEncoderTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void encodesToStableHexDigest() {

        SubjectKeyEncoder encoder = new SubjectKeyEncoder(SECRET);

        String first = encoder.encode(SubjectKey.user(10001L));
        String second = encoder.encode(SubjectKey.user(10001L));

        assertEquals(first, second);
        assertEquals(64, first.length());
        assertTrue(first.matches("^[a-f0-9]{64}$"));
    }

    @Test
    void differentSecretsProduceDifferentDigests() {
        SubjectKeyEncoder a = new SubjectKeyEncoder(SECRET);
        SubjectKeyEncoder b = new SubjectKeyEncoder(SECRET + "x");

        assertNotEquals(
                a.encode(SubjectKey.user(1L)),
                b.encode(SubjectKey.user(1L))
        );
    }

    @Test
    void differentSubjectsProduceDifferentDigests() {
        SubjectKeyEncoder encoder = new SubjectKeyEncoder(SECRET);

        assertNotEquals(
                encoder.encode(SubjectKey.user(1L)),
                encoder.encode(SubjectKey.user(2L))
        );
    }

    @Test
    void rejectsShortSecret() {
        assertThrows(IllegalArgumentException.class, () -> new SubjectKeyEncoder("too-short"));
        assertThrows(IllegalArgumentException.class, () -> new SubjectKeyEncoder(null));
    }
}
