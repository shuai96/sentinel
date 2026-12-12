package cn.shuai.learn.ratelimiter.config;

import cn.shuai.learn.ratelimiter.core.RateLimitExecutor;
import cn.shuai.learn.ratelimiter.registry.RateLimiterFactory;
import cn.shuai.learn.ratelimiter.validation.RateLimiterPropertiesValidator;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 规则 Bean 注册器。
 * <p>
 * 启动阶段完成：绑定配置、执行 Bean Validation、执行自定义校验、校验 Bean 名冲突、
 * 注册配置对象与规则 Executor。整个容器只使用这一份经过校验的配置对象。
 * <p>
 * 注册器不写 LOCAL / REDIS 的创建细节，具体组装交给 {@link RateLimiterFactory}。
 * Executor 通过实例供应器延迟创建，确保创建时 RedisTemplate、Listener 等 Bean
 * 已经可用。
 * @author shuai96@126.com
 * @version 1.0
 * @since 2026-12-13
 */
public class RateLimiterBeanRegistrar
        implements BeanDefinitionRegistryPostProcessor, EnvironmentAware, BeanFactoryAware {

    public static final String CONFIG_PREFIX = "user-rate-limiter";

    private final RateLimiterPropertiesValidator propertiesValidator = new RateLimiterPropertiesValidator();

    private Environment environment;

    private BeanFactory beanFactory;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {

        RateLimiterProperties properties = bindProperties();

        validateConstraints(properties);
        propertiesValidator.validate(properties);
        validateBeanNames(properties, registry);

        registerPropertiesBean(registry, properties);
        registerRuleBeans(registry, properties);
    }

    @Override
    public void postProcessBeanFactory(org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory) {
        // 无需额外处理
    }

    /**
     * 注册器可能在 @ConfigurationProperties 完成初始化之前运行，因此直接使用
     * Binder 绑定，避免出现两份配置。
     */
    private RateLimiterProperties bindProperties() {

        RateLimiterProperties properties = Binder.get(environment)
                .bind(CONFIG_PREFIX, RateLimiterProperties.class)
                .orElseThrow(() -> new RateLimiterConfigurationException(
                        "缺少 " + CONFIG_PREFIX + " 配置"
                ));

        return properties;
    }

    /**
     * 手动执行 Jakarta Bean Validation：Binder 绑定不会触发 @Validated 校验。
     */
    private void validateConstraints(RateLimiterProperties properties) {

        try (ValidatorFactory validatorFactory = Validation.buildDefaultValidatorFactory()) {

            Set<ConstraintViolation<RateLimiterProperties>> violations =
                    validatorFactory.getValidator().validate(properties);

            if (!violations.isEmpty()) {
                String message = violations.stream()
                        .map(violation -> violation.getPropertyPath() + " " + violation.getMessage())
                        .collect(Collectors.joining("; "));
                throw new RateLimiterConfigurationException("限流配置校验失败: " + message);
            }
        }
    }

    /**
     * 规则 ID 同时作为 Bean 名，必须保证不与容器中已有 Bean 冲突。
     * <p>
     * 使用 {@code isBeanNameInUse} 而非 {@code containsBeanDefinition}：后者只检查
     * BeanDefinition，会漏掉通过 registerAlias 注册的别名和已经存在的单例。
     * 规则名一旦与别名重合，registerBeanDefinition 会静默覆盖，导致难以排查的问题。
     */
    private void validateBeanNames(RateLimiterProperties properties, BeanDefinitionRegistry registry) {

        for (String ruleName : properties.getRules().keySet()) {
            if (registry.isBeanNameInUse(ruleName)) {
                throw new RateLimiterConfigurationException(
                        "规则 ID 与已有 Spring Bean 名称冲突: " + ruleName
                );
            }
        }
    }

    private void registerPropertiesBean(BeanDefinitionRegistry registry, RateLimiterProperties properties) {

        BeanDefinitionBuilder builder = BeanDefinitionBuilder
                .genericBeanDefinition(RateLimiterProperties.class, () -> properties);

        BeanDefinition definition = builder.getBeanDefinition();
        definition.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);

        registry.registerBeanDefinition(RateLimiterProperties.class.getName(), definition);
    }

    private void registerRuleBeans(BeanDefinitionRegistry registry, RateLimiterProperties properties) {

        for (Map.Entry<String, RateLimiterRuleProperties> entry : properties.getRules().entrySet()) {

            String ruleName = entry.getKey();
            RateLimiterRuleProperties rule = entry.getValue();

            BeanDefinitionBuilder builder = BeanDefinitionBuilder.genericBeanDefinition(
                    RateLimitExecutor.class,
                    () -> beanFactory.getBean(RateLimiterFactory.class).createExecutor(ruleName, rule)
            );

            registry.registerBeanDefinition(ruleName, builder.getBeanDefinition());
        }
    }
}
