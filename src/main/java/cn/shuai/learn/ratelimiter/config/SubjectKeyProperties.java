package cn.shuai.learn.ratelimiter.config;

import jakarta.validation.constraints.NotBlank;

/**
 * Redis 主体 Key 编码配置。
 * <p>
 * 第一版只支持 HMAC-SHA256，且密钥不支持动态刷新。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class SubjectKeyProperties {

    @NotBlank
    private String algorithm = "HMAC_SHA256";

    /**
     * 密钥内容。生产环境应通过环境变量注入，不要写进配置文件。
     */
    private String secret;

    public String getAlgorithm() {
        return algorithm;
    }

    public void setAlgorithm(String algorithm) {
        this.algorithm = algorithm;
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }
}
