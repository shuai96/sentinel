package cn.shuai.learn.ratelimiter.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规则 Bean 注册器的名称冲突校验测试。
 * <p>
 * 重点验证配置对象自身的 Bean 名：组件以全限定类名注册唯一一份配置，一旦宿主
 * 额外开启 {@code @EnableConfigurationProperties} / {@code @ConfigurationPropertiesScan}，
 * Spring Boot 会再注册一个标准命名的配置 Bean，容器里出现两个同类型实例，
 * 按类型注入会直接失败。这里把运行期歧义提前成启动期明确报错。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
class RateLimiterBeanRegistrarTest {

    private static MockEnvironment validEnvironment() {

        return new MockEnvironment()
                .withProperty("user-rate-limiter.type", "LOCAL")
                .withProperty("user-rate-limiter.redis.subject-key.algorithm", "HMAC_SHA256")
                .withProperty("user-rate-limiter.redis.subject-key.secret",
                        "test-only-secret-change-me-0123456789abcdef")
                .withProperty("user-rate-limiter.rules.sms-rule.max-requests-count", "10")
                .withProperty("user-rate-limiter.rules.sms-rule.window-size-seconds", "600")
                .withProperty("user-rate-limiter.rules.sms-rule.lock-size-seconds", "1800")
                .withProperty("user-rate-limiter.rules.sms-rule.idle-timeout-seconds", "3600");
    }

    private static void runRegistrar(DefaultListableBeanFactory registry) {

        RateLimiterBeanRegistrar registrar = new RateLimiterBeanRegistrar();
        registrar.setEnvironment(validEnvironment());
        registrar.setBeanFactory(registry);
        registrar.postProcessBeanDefinitionRegistry(registry);
    }

    /**
     * 宿主开启了 @ConfigurationPropertiesScan 之类的能力时，Spring Boot 会以
     * {@code <prefix>-<全限定类名>} 注册同名类型的配置 Bean。
     */
    @Test
    void rejectsWhenStandardConfigurationPropertiesBeanNameIsInUse() {

        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();

        registry.registerBeanDefinition(
                RateLimiterBeanRegistrar.CONFIG_PREFIX + "-" + RateLimiterProperties.class.getName(),
                new RootBeanDefinition(RateLimiterProperties.class)
        );

        RateLimiterConfigurationException error = assertThrows(
                RateLimiterConfigurationException.class,
                () -> runRegistrar(registry)
        );

        assertTrue(error.getMessage().contains("Bean 名已被占用"));
    }

    @Test
    void rejectsWhenCanonicalPropertiesBeanNameIsInUse() {

        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();

        registry.registerBeanDefinition(
                RateLimiterBeanRegistrar.PROPERTIES_BEAN_NAME,
                new RootBeanDefinition(RateLimiterProperties.class)
        );

        assertThrows(RateLimiterConfigurationException.class, () -> runRegistrar(registry));
    }

    /**
     * 规则 ID 与已有别名冲突时也必须报错，不能静默覆盖。
     */
    @Test
    void rejectsRuleNameCollidingWithExistingBean() {

        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        registry.registerBeanDefinition("sms-rule", new RootBeanDefinition(Object.class));

        RateLimiterConfigurationException error = assertThrows(
                RateLimiterConfigurationException.class,
                () -> runRegistrar(registry)
        );

        assertTrue(error.getMessage().contains("规则 ID 与已有 Spring Bean 名称冲突"));
    }

    /**
     * 无故占用的正常场景必须能完成注册，避免校验本身变成误报来源。
     */
    @Test
    void registersPropertiesAndRuleBeansWhenNoConflict() {

        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();

        runRegistrar(registry);

        assertTrue(registry.containsBeanDefinition(RateLimiterBeanRegistrar.PROPERTIES_BEAN_NAME));
        assertTrue(registry.containsBeanDefinition("sms-rule"));
    }
}
