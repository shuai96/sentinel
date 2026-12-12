package cn.shuai.learn.ratelimiter.registry;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 规则与 Executor 的注册表。
 * <p>
 * 与 Spring Bean 引用同一个 Executor 实例，不重复创建。规则停用只做逻辑停用，
 * 不支持物理删除 Bean。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterRegistry {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterRegistry.class);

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
     * 顺序必须是"先置停用、后移除映射"：{@code disabled} 是 volatile 字段，
     * 先写它，任何后续 {@code acquire()} 都能看到停用状态。若先移除映射再置位，
     * 已经持有 Executor Bean 引用的线程会有一个短暂窗口仍能成功放行。
     * <p>
     * 已经通过停用检查、正在执行中的请求不会被中断，这是正常的并发语义；
     * 若需要等待在途请求结束，需要额外的生命周期管理，本版本不提供。
     * <p>
     * 重复停用是幂等的。
     */
    public void disable(String ruleName) {

        RateLimitExecutor executor = executors.get(ruleName);
        if (executor == null) {
            log.warn("未找到可停用的限流规则: {}（可能已停用或规则 ID 不存在）", ruleName);
            return;
        }

        // 1. 先写 volatile 停用标记。
        executor.disable();

        // 2. 再条件移除注册映射：仅当映射仍指向该实例时才移除，
        //    避免误删并发重新注册的同名 Executor。
        executors.remove(ruleName, executor);
    }

    public boolean contains(String ruleName) {
        return executors.containsKey(ruleName);
    }
}
