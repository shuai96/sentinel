package cn.shuai.learn.ratelimiter.core;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

/**
 * 主体 Key 编码器，仅由 Redis 实现使用。
 * <p>
 * 用 HMAC-SHA256 把主体转换为固定长度的十六进制摘要，Redis Key 中不会出现
 * 原始手机号、IP、用户标识等信息。
 * <p>
 * 约束：
 * <ul>
 *     <li>第一版只支持 HMAC-SHA256；</li>
 *     <li>密钥至少 32 字节，所有实例必须一致；</li>
 *     <li>密钥不能动态刷新，否则 Redis Key 会整体漂移。</li>
 * </ul>
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public final class SubjectKeyEncoder {

    private static final String ALGORITHM = "HmacSHA256";

    private static final int MIN_SECRET_BYTES = 32;

    /**
     * Mac 实例不是线程安全的，按线程缓存；初始化成本高于一次摘要计算。
     */
    private final ThreadLocal<Mac> macHolder;

    public SubjectKeyEncoder(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("HMAC 密钥不能为空");
        }

        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException(
                    "HMAC 密钥至少需要 " + MIN_SECRET_BYTES + " 字节，当前为 " + secretBytes.length + " 字节"
            );
        }

        SecretKeySpec keySpec = new SecretKeySpec(secretBytes, ALGORITHM);

        this.macHolder = ThreadLocal.withInitial(() -> {
            try {
                Mac mac = Mac.getInstance(ALGORITHM);
                mac.init(keySpec);
                return mac;
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("初始化 HMAC-SHA256 失败", e);
            }
        });
    }

    /**
     * 编码主体，输出小写十六进制摘要，只包含 {@code [a-f0-9]}。
     */
    public String encode(SubjectKey subjectKey) {
        if (subjectKey == null) {
            throw new IllegalArgumentException("subjectKey 不能为空");
        }

        byte[] digest = macHolder.get().doFinal(
                subjectKey.getValue().getBytes(StandardCharsets.UTF_8)
        );
        return HexFormat.of().formatHex(digest);
    }
}
