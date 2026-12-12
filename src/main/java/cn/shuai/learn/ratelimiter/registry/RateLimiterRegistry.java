package cn.shuai.learn.ratelimiter.registry;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 规则与 Executor 的注册表。
 * <p>
 * 与 Spring Bean 引用同一个 Executor 实例，不重复创建。规则停用只做逻辑停用，
 * 不支持物理删除 Bean。
 */
@Slf4j
public class RateLimiterRegistry {

    private final ConcurrentHashMap<String, RateLimitExecutor> executors = new ConcurrentHashMap<>();

    public RateLimiterRegistry(Map<String, RateLimitExecutor> executors) {
        this.executors.putAll(executors);
    }

    /**
     * 按规则 ID 查询 Executor。
     */
    public RateLimitExecutor get(String ruleName) {
        return executors.get(ruleName);
    }

    /**
     * 逻辑停用规则：标记 Executor 停用并移除注册映射，Spring Bean 保留到重启。
     * <p>
     * 重复停用是幂等的。
     */
    public void disable(String ruleName) {

        RateLimitExecutor executor = executors.remove(ruleName);
        if (executor == null) {
            log.warn("未找到可停用的限流规则: {}", ruleName);
            return;
        }

        executor.disable();
    }

    public boolean contains(String ruleName) {
        return executors.containsKey(ruleName);
    }
}
