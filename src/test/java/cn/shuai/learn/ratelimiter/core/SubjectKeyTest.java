package cn.shuai.learn.ratelimiter.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class SubjectKeyTest {

    @Test
    void userKeyCarriesTypePrefix() {
        assertEquals("USER:10001", SubjectKey.user(10001L).getValue());
    }

    @Test
    void differentSubjectTypesAreNotEqual() {
        assertNotEquals(SubjectKey.user(10001L), SubjectKey.device("10001"));
    }

    @Test
    void rejectsNullUser() {
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.user(null));
    }

    @Test
    void acceptsE164Phone() {
        assertEquals("PHONE:+8613800138000", SubjectKey.phone("+8613800138000").getValue());
    }

    @Test
    void rejectsInvalidPhone() {
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.phone("13800138000"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.phone("+0123456789"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.phone("+86 13800138000"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.phone(null));
    }

    @Test
    void acceptsIpv4AndIpv6() {
        assertEquals("IP:192.168.1.100", SubjectKey.ip("192.168.1.100").getValue());
        assertEquals("IP:::1", SubjectKey.ip("::1").getValue());
        assertEquals("IP:2001:db8::1", SubjectKey.ip("2001:db8::1").getValue());
    }

    @Test
    void rejectsInvalidIp() {
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.ip("192.168.1.256"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.ip("192.168.01.1"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.ip("1.2.3"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.ip("example.com"));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.ip(" "));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.ip(null));
    }

    @Test
    void deviceKeyOnlyTrimsWhitespace() {
        assertEquals("DEVICE:device-001", SubjectKey.device("  device-001  ").getValue());
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.device("   "));
        assertThrows(IllegalArgumentException.class, () -> SubjectKey.device(null));
    }

    @Test
    void toStringDoesNotLeakSubjectValue() {
        assertEquals("SubjectKey{valueLength=20}", SubjectKey.phone("+8613800138000").toString());
    }
}
