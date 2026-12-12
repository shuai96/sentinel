package cn.shuai.learn.ratelimiter.core;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 限流主体。
 * <p>
 * 通过工厂方法明确主体类型，避免 {@code USER:10001} 与 {@code MERCHANT:10001}
 * 被底层误认为同一个主体。
 * <p>
 * 规范化原则：调用方必须按明确格式传入，组件不做“猜测式”修正。
 * IP 的 IPv6 地址需要调用方预先完成标准化。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public final class SubjectKey {

    /**
     * E.164 手机号格式：+ 开头，国家码首位非 0，总长度不超过 15 位。
     */
    private static final Pattern E164_PATTERN = Pattern.compile("^\\+[1-9]\\d{1,14}$");

    private final String value;

    private SubjectKey(String value) {
        this.value = value;
    }

    public static SubjectKey user(Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        return new SubjectKey("USER:" + userId);
    }

    /**
     * 按 E.164 格式构造手机号主体。
     * <p>
     * 只校验格式（{@code +} 开头、国家码首位非 0、总长不超过 15 位），
     * 不校验号码真实性：是否已分配、是否可达、是否属于当前国家码，都属于
     * 业务侧职责，组件不做额外查询或补全。
     */
    public static SubjectKey phone(String e164Phone) {
        if (e164Phone == null || !E164_PATTERN.matcher(e164Phone).matches()) {
            throw new IllegalArgumentException("手机号必须是合法的 E.164 格式");
        }
        return new SubjectKey("PHONE:" + e164Phone);
    }

    public static SubjectKey ip(String normalizedIp) {
        if (normalizedIp == null || normalizedIp.isBlank()) {
            throw new IllegalArgumentException("IP 不能为空");
        }

        String ip = normalizedIp.trim();

        boolean valid = ip.indexOf(':') >= 0 ? isValidIpv6(ip) : isValidIpv4(ip);
        if (!valid) {
            throw new IllegalArgumentException("IP 必须是合法的 IPv4 / IPv6 地址: " + ip);
        }

        return new SubjectKey("IP:" + ip);
    }

    public static SubjectKey device(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId 不能为空");
        }
        return new SubjectKey("DEVICE:" + deviceId.trim());
    }

    /**
     * IPv4 只接受点分十进制，拒绝前导零和越界数值。
     */
    private static boolean isValidIpv4(String ip) {
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }

        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            if (part.length() > 1 && part.charAt(0) == '0') {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            if (Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    /**
     * IPv6 交给 JDK 解析：含冒号的字符串按字面量解析，不会触发 DNS 查询。
     */
    private static boolean isValidIpv6(String ip) {
        try {
            return InetAddress.getByName(ip) instanceof Inet6Address;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    public String getValue() {
        return value;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SubjectKey that)) {
            return false;
        }
        return value.equals(that.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value);
    }

    /**
     * 只输出类型与摘要长度，避免原始手机号、IP 等主体信息进入日志。
     */
    @Override
    public String toString() {
        return "SubjectKey{valueLength=" + value.length() + '}';
    }
}
