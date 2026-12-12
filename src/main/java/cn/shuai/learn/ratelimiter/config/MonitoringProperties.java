package cn.shuai.learn.ratelimiter.config;

/**
 * 可观测性配置。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class MonitoringProperties {

    /**
     * 是否注册内置 Micrometer 监听器；业务自定义监听器不受影响。
     */
    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
