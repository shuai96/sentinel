# 通用用户限流组件（User Rate Limiter）

一个基于 Spring Boot 4.2 的用户级限流 Starter：单 JVM 用 LOCAL（滑动日志），多实例用 REDIS（Lua + ZSET），
业务侧只面向统一入口 `RateLimitExecutor`，不感知底层实现。Redis 故障时支持三级降级，并内置 Micrometer 指标。

> 说明：工程目录名沿用 `sentinel`，但本项目是**自研限流组件**，与 Alibaba Sentinel 无依赖关系。

## 项目信息

| 项 | 内容 |
| --- | --- |
| 版本 | **1.0** |
| 作者 | shuai96 |
| 邮箱 | shuai96@126.com |
| 更新日期 | 2026-12-13 |
| Maven 坐标 | `cn.shuai.learn.sentinel:rate-limiter-spring-boot-starter:1.0` |

## 特性

- **双实现，配置切换**：`type=LOCAL` / `type=REDIS`，启动后固定，业务代码零改动。
- **滑动日志精确计数**：按主体记录请求时间戳，窗口 `[now-window, now]` 含左边界，无固定窗口的边界突刺问题。
- **超限锁定**：触发阈值后可额外锁定一段时间，锁定期间直接拒绝并给出 `retryAfterMillis`。
- **Redis 原子性**：判断、清理、计数、锁定、记录全部在单个 Lua 脚本内完成，无竞态。
- **故障降级**：仅对确认的基础设施故障（连接失败、超时）降级，程序缺陷异常不会被掩盖。
- **隐私保护的主体摘要**：Redis Key 用 HMAC-SHA256 摘要，手机号 / IP / 用户 ID 不落库、不入日志。
- **低基数监控**：Micrometer 计数器 + 耗时 Timer，标签严格限制为低基数字段（不含 userId、手机号、IP）。
- **规则即 Bean**：规则 ID 就是 Spring Bean 名，业务用 `@Resource(name = "规则ID")` 注入。

## 技术栈

| 项 | 版本 |
| --- | --- |
| Spring Boot | 4.2.0 |
| JDK | 21（运行验证于 23） |
| Redis 客户端 | Lettuce（Spring Data Redis） |
| 指标 | Micrometer（宿主提供 MeterRegistry） |
| 校验 | Jakarta Bean Validation |
| 构建 | Maven |

## 快速开始

### 1. 引入依赖

本项目是纯组件库，不包含 Web 层、可执行应用和 Actuator。宿主应用引入本 Starter：

```xml
<dependency>
    <groupId>cn.shuai.learn.sentinel</groupId>
    <artifactId>rate-limiter-spring-boot-starter</artifactId>
    <version>1.0</version>
</dependency>
```

组件的编译期强依赖只有三项，会随 Starter 一起传导，宿主无需重复引入：
`spring-boot-starter-validation`（配置校验）、`spring-boot-starter-data-redis`（Redis 限流）、
`micrometer-core`（内置监听器编译所需）。其中 `StringRedisTemplate` 与 `MeterRegistry`
的类型出现在自动装配方法签名里，因此这两类必须在 classpath 中。

指标后端由宿主提供，例如引入 Actuator 以获得 `MeterRegistry` Bean，内置监听器才会生效：

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
```

> 若需要"LOCAL 模式完全不依赖 Redis"，需把 Redis 自动装配拆成独立配置类并用
> `@ConditionalOnClass(StringRedisTemplate.class)` 隔离，当前版本未做此拆分。

自动装配入口通过 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 注册，
打成 jar 后引入即生效。内置 Micrometer 监听器只在宿主提供 `MeterRegistry` Bean 且
`monitoring.enabled=true` 时注册；业务自定义 Listener 不受该开关影响。

### 2. 配置规则

在 `application.yaml` 定义规则，规则 ID 同时是 Bean 名：

```yaml
user-rate-limiter:
  type: LOCAL                       # LOCAL 或 REDIS
  monitoring:
    enabled: true
  rules:
    login-rule:                     # Bean 名 = login-rule
      max-requests-count: 5         # 窗口内最多 5 次
      window-size-seconds: 60       # 窗口 60 秒
      lock-size-seconds: 900        # 超限后锁定 15 分钟
      idle-timeout-seconds: 1800    # 本地窗口空闲回收时间
```

### 3. 业务调用

```java
@Service
public class LoginService {

    @Resource(name = "login-rule")
    private RateLimitExecutor rateLimiter;

    public RateLimitResult login(String phone) {
        RateLimitResult result = rateLimiter.acquire(SubjectKey.phone(phone));
        if (!result.isAllowed()) {
            // result.getRejectReason() 区分限流 / Redis 故障
            // result.getRetryAfterMillis() 可写入 Retry-After 响应头
        }
        return result;
    }
}
```

`SubjectKey` 提供四类工厂方法，避免不同主体类型被误认为同一主体：

| 方法 | 说明 |
| --- | --- |
| `SubjectKey.user(Long)` | 用户维度 |
| `SubjectKey.phone(String)` | 手机号，必须是 E.164 格式（如 `+8613800138000`） |
| `SubjectKey.ip(String)` | 标准化 IPv4 / IPv6 |
| `SubjectKey.device(String)` | 设备 ID |

### 4. 构建与测试

```bash
mvn test
```

测试使用 `src/test/resources/application.yaml` 中的 LOCAL 配置，覆盖本地窗口边界与并发、锁定与回收、
三种降级策略、Executor 事件隔离、Micrometer 指标、配置校验以及按规则名注入的 Spring 集成；
REDIS 装配测试只验证对象创建，不连接 Redis。

## 配置参考

### 全局配置

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `user-rate-limiter.type` | 无（必填） | `LOCAL` / `REDIS`，启动后固定 |
| `user-rate-limiter.monitoring.enabled` | `true` | 是否注册内置 Micrometer 监听器，不影响业务自定义 Listener |
| `user-rate-limiter.redis.key-prefix` | `app:rate-limit` | Redis Key 前缀 |
| `user-rate-limiter.redis.timeout-millis` | `100` | Redis 命令超时，同步到 Lettuce 客户端 |
| `user-rate-limiter.redis.fallback-strategy` | `LOCAL_FALLBACK` | `FAIL_OPEN` / `FAIL_CLOSED` / `LOCAL_FALLBACK` |
| `user-rate-limiter.redis.subject-key.algorithm` | `HMAC_SHA256` | 第一版仅支持此项 |
| `user-rate-limiter.redis.subject-key.secret` | 无 | HMAC 密钥，至少 32 字节，**生产必须注入** |

### 单条规则

| 配置项 | 约束 | 说明 |
| --- | --- | --- |
| `max-requests-count` | ≥ 1 | 窗口内最大请求数 |
| `window-size-seconds` | ≥ 1，≤ 7 天 | 滑动窗口长度 |
| `lock-size-seconds` | ≥ 0，≤ 7 天 | 超限后锁定时长，`0` 表示不额外锁定 |
| `idle-timeout-seconds` | ≥ 1 | 本地窗口对象空闲回收时间（仅 LOCAL 使用） |

规则 ID 必须匹配 `^[a-zA-Z][a-zA-Z0-9_-]{0,63}$`，且不能与已有 Spring Bean 同名。
配置在启动阶段完成字段校验、跨字段校验与 Bean 名冲突校验，失败即快速启动失败。

## 设计要点

### 限流算法

- **LOCAL**：每个主体一个滑动日志队列，用 `ConcurrentHashMap` + 窗口对象级 `synchronized` 实现
  不同主体并行、同一主体串行。空闲窗口由请求线程惰性回收，多轮 CAS 保证同一时刻只有一个线程做全量扫描。
- **REDIS**：ZSET 记录请求（score 为 Redis `TIME` 的微秒时间戳，member 为 UUID），
  锁定状态用独立带 TTL 的 Key。请求 Key 与锁定 Key 共享 `{subject:digest}` Hash Tag，
  在 Redis Cluster 中落到同一 Slot，保证单脚本原子操作。

### 降级策略

仅 `RateLimitInfrastructureException`（连接失败、命令超时等）触发降级：

| 策略 | 行为 | 适用场景 |
| --- | --- | --- |
| `FAIL_OPEN` | 放行并标记 `degraded` | 可用性优先 |
| `FAIL_CLOSED` | 拒绝并标记 `degraded` | 安全保护优先 |
| `LOCAL_FALLBACK` | 用本地限流器兜底并标记 `degraded` | 尽力保护，额度与 Redis 不完全一致 |

### 监控指标

| 指标 | 类型 | 标签 |
| --- | --- | --- |
| `rate_limiter_requests_total` | Counter | `rule`, `type`, `result`, `degraded`, `reason`, `degradation_error` |
| `rate_limiter_execution_duration` | Timer | `rule`, `type` |
| `rate_limiter_errors_total` | Counter | `rule`, `type`, `error` |

`degradation_error` 标签记录降级时的基础设施异常类型，便于区分连接失败与超时。

`rate_limiter_errors_total` 的 `error` 标签不是异常类名，而是收敛后的固定分类，避免自定义异常导致指标基数膨胀：

| 标签值 | 含义 |
| --- | --- |
| `infrastructure` | Redis 连接失败、命令超时等基础设施异常 |
| `illegal_argument` | 参数非法（如空主体、非法 IP） |
| `illegal_state` | 状态异常（如脚本返回值无法解析） |
| `null_pointer` | 空指针 |
| `other` | 其余未分类异常 |

`rate_limiter_execution_duration` 同时统计正常结果与异常请求的耗时。故障期间（如 Redis 超时）的延迟会直接反映在 P99 上，不会因为只统计成功请求而失真。

指标 Meter 按标签组合缓存，避免每次请求重复构造 Tag 与查找注册表。

## 测试

```bash
mvn test
```

覆盖：窗口边界、锁定与到期、并发精确放行、规则隔离、窗口惰性回收（阈值触发、锁定期保护、回收后重建）、
规则停用语义、事件分发与异常隔离、三种降级策略、Lua 返回协议解析（4 种结果码 + 异常分支）、
配置校验、Spring 自动装配与按名注入、监控指标输出与异常分类。

REDIS 模式另有装配测试（不连接真实 Redis）。**真实 Lua 行为尚未验证**：脚本原子性、ZSET 窗口边界、
Key TTL、Cluster 同 Slot 均需真实 Redis，补齐需引入 Testcontainers 与 Docker 环境。

## 生产环境建议

- **必须注入随机 HMAC 密钥**：配置 `RATE_LIMIT_HMAC_SECRET` 环境变量（≥ 32 字节随机值）。
  仓库内测试配置使用的 `test-only-secret-...` 仅用于单元测试，绝不可用于生产。
- **多实例部署用 REDIS**：LOCAL 是单 JVM 状态，多实例下各算各的，实际阈值会被放大 N 倍。
- **超时保持一致**：`redis.timeout-millis` 与 `spring.data.redis.timeout` 建议同值，
  前者会修改共享的 Lettuce 客户端超时，会影响应用内其他 Redis 操作。
- **关注降级告警**：对 `rate_limiter_requests_total{degraded="true"}` 设置告警，及时发现 Redis 故障。
- **规则停用**：`RateLimiterRegistry.disable()` 会移除注册映射，但已注入的 Bean 仍保留，
  后续调用抛 `RateLimiterRuleDisabledException`。调用方应通过 Registry 动态查询，不要长期缓存 Bean 引用。

## 已知限制

- `type` 启动后固定，不支持运行时在 LOCAL / REDIS 间切换（涉及限流状态迁移）。
- 规则停用是逻辑停用，不物理删除 Spring Bean，需重启才彻底移除。停用后仍持有 Executor 引用的调用方会收到 `RateLimiterRuleDisabledException`。
- LOCAL 模式下窗口数长期低于 128（`CLEAN_MIN_SIZE`）时不会触发全量回收，属性能与内存的权衡。
- REDIS 模式下各规则共用一份 HMAC 密钥，密钥不可动态刷新，否则 Redis Key 整体漂移。
- REDIS 的真实集成测试缺失：当前只覆盖 Lua 返回协议解析与降级装饰器，尚未在真实 Redis 上验证脚本原子性、窗口边界、Key TTL 与 Cluster 同 Slot。补齐需要 Docker 环境（Testcontainers）。
- `idleTimeoutSeconds` 上限为 365 天（`RateLimiterConstants.MAX_TIME_SECONDS`），超出会在配置校验阶段直接失败；它只受换算上限约束，没有更严格的业务上限。
- `SubjectKey.ip()` 不负责 IPv6 文本标准化，`SubjectKey.phone()` 只校验 E.164 格式、不验证号码真实性，均需调用方保证。
