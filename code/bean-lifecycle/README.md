# bean-lifecycle：一个 Bean 的十二步、三级缓存与两个身份

配套文章：`_posts/2027-01-02-bean-lifecycle-twelve-steps.md`。

## 怎么跑

```powershell
# 需要 JDK 8，以及本地 Maven 仓库里的 spring-context 5.3.31 这条线（脚本里写的是绝对路径）
cd D:\LLC\MyProject\技术博客\code\bean-lifecycle
.\run.ps1 *>&1 | Tee-Object -FilePath C:\temp\bean\run.log
```

`run.ps1` 会删掉 `out/`、用 `javac -encoding UTF-8` 编译 `src/lab/*.java`、再用 `java` 跑 `lab.Main`。五个实验在同一个 JVM 里依次执行，所以日志是一次的。

依赖（都在 `%USERPROFILE%\.m2\repository`，版本与 Boot 2.7.18 同一条线）：

- `org/springframework/spring-{core,jcl,beans,context,aop,expression}/5.3.31`
- `jakarta/annotation/jakarta.annotation-api/1.3.5`（提供 `javax.annotation.PostConstruct`）
- `org/aspectj/aspectjweaver/1.9.7`（`@Aspect`、`ProceedingJoinPoint`）

换机器、换 Spring 版本、换 JDK 都要重跑，不要照抄下面的数字。

## 实测快照（2027-01-02，Windows 10 / JDK 1.8.0_171 / spring-context 5.3.31）

```text
[ENV] java.version=1.8.0_171 spring-context=5.3.31 os=Windows 10

[L1] 01 createBeanInstance (constructor)
[L1] 02 populateBean (@Autowired setter)
[L1] 03 Aware: BeanNameAware
[L1] 03 Aware: BeanFactoryAware
[L1] 03 Aware: ApplicationContextAware
[L1] 04 BPP.postProcessBeforeInitialization
[L1] 05 @PostConstruct
[L1] 06 afterPropertiesSet
[L1] 07 init-method
[L1] 08 BPP.postProcessAfterInitialization
[L1] BPP_COUNT=7
[L1] singletons in context before close=17
[L1] 10 @PreDestroy
[L1] 11 DisposableBean.destroy
[L1] 12 destroy-method

[SCALE] beans=1 bpp=7 bppCallsSeenByMyOwnBpp=1/1 refreshMs=2
[SCALE] beans=200 bpp=7 bppCallsSeenByMyOwnBpp=200/200 refreshMs=20
[SCALE] beans=200 bpp=7 bppCallsSeenByMyOwnBpp=200/200 refreshMs=15

[L3] b.getA() == ctx.getBean(a) ? true
[L3] rootCause=org.springframework.beans.factory.BeanCurrentlyInCreationException
[L3] message=Error creating bean with name 'ctorA': Requested bean is currently in creation: Is there an unresolvable circular reference?

[L2-before] caches for 'selfBean' -> level1=false level2=false level3=true | sizes=14/0/1
[L2] getBean(self) inside @PostConstruct -> sameAsThis=false isProxy=true class=...$$EnhancerBySpringCGLIB$$50f03f22
[L2-after] caches for 'selfBean' -> level1=false level2=true level3=false | sizes=14/1/0

[L4] B populated with A: isProxy=true class=...$$EnhancerBySpringCGLIB$$b81ebd2f
[L4] @PostConstruct: isAopProxy(this)=false this.class=lab.Lab4TwoIdentities$A
[L4-in-init] caches for 'a' -> level1=false level2=true level3=false | sizes=15/1/0
[L4] after startup: aInB == pooledA ? true
[L4-after] caches for 'a' -> level1=true level2=false level3=false | sizes=18/0/0

[L5] created first / second / third
[L5] destroyed third / second / first
```

三条读数值得记住：

- 三级缓存里 `level3=true` 只代表「工厂挂着」，不代表执行过；调用一次 `getBean` 之后才变成 `level2=true level3=false`。
- 有环 + 有切面时，`A` 的 `@PostConstruct` 那一刻二级缓存**已经有货**（15/1/0），因为 `B` 填属性时先要走了 `A`。
- 构造器注入能过不能过，只看工厂挂上的时机：工厂在实例化之后挂，构造器参数要在实例化之前齐。

## 坑

1. `ApplicationContext` 没有 `getBeanFactory()`，`ConfigurableListableBeanFactory` 也没有 `getBeanPostProcessors()` —— 两个都要强转：`(ConfigurableApplicationContext) ctx` 和 `(AbstractBeanFactory) beanFactory`，否则编译期报「找不到符号」。
2. 读三级缓存要用反射读 `DefaultSingletonBeanRegistry` 的私有字段 `singletonObjects` / `earlySingletonObjects` / `singletonFactories`；字段名换版本可能变。
3. CGLIB 代理类名的后缀（`$$50f03f22`）每次运行都不同，比对时看 `isProxy` 和「是不是同一个引用」，别比类名。
4. Spring 的启动日志走 `java.util.logging`，日期格式本地化后在 GBK 控制台是乱码；`Main` 里先 `LogManager.getLogManager().reset()` 摘掉 handler，日志只剩自己打的英文行。
5. `refreshMs` 采样只有两三次，只看量级；容器里的基础设施单例（本次 17 个）会跟着算进缓存总数，别当业务 Bean 数。
