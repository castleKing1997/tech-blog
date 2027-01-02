---
layout: default
title: 「在 @PostConstruct 里 getBean(自己)，拿回来的不是 this」
description: 一个 Bean 的十二步里，只有第 4、8 步会把对象交出去再拿回来；一旦有人在它初始化完成之前把早期引用要走，最后进池的就是那个引用。切面在身时，@PostConstruct 里 getBean(自己) 回来的是 CGLIB 代理（sameAsThis=false），摘掉切面就是 true；构造器注入的环抛 BeanCurrentlyInCreationException，销毁顺序严格倒着来，200 个 Bean 让每条 BPP 链过 200 遍。读数全在 spring-context 5.3.31 + JDK 8 上跑出。
date: 2027-01-02 12:20:00 +0800
tags: [spring, bean, lifecycle, circular-dependency, ioc]
---

你觉得 `@PostConstruct` 里的 `this`，就是容器里那个 Bean 吗。

先看两个我在这台机器上刚跑出来的读数，代码在 `code/bean-lifecycle/`，`.\run.ps1` 一条命令复现。

**读数一**：一个被切面命中的 Bean，在它自己的 `@PostConstruct` 里调 `getBean(自己的名字)`，不报错，但拿回来的东西不是 `this`：

```text
[L2] getBean(self) inside @PostConstruct -> sameAsThis=false isProxy=true class=lab.Lab2Self$SelfBean$$EnhancerBySpringCGLIB$$50f03f22
```

把切面摘掉，同一个位置变成 `sameAsThis=true isProxy=false`。

**读数二**：给 `A` 和 `B` 加一个属性注入的环，再给 `A` 加切面。`B` 填属性时拿到的 `A` 是代理，`A` 自己 `@PostConstruct` 里看到的自己是原对象，最后池里那个又是代理：

```text
[L4] B populated with A: isProxy=true class=lab.Lab4TwoIdentities$A$$EnhancerBySpringCGLIB$$b81ebd2f
[L4] @PostConstruct: isAopProxy(this)=false this.class=lab.Lab4TwoIdentities$A
[L4] after startup: aInB == pooledA ? true
```

**一个 Bean 在容器里可以同时是两个对象：别人注入到的是代理，它在自己初始化方法里看到的自己是原身，最后进池的是代理。**

这篇就把这三个身份怎么来的量出来。

## 一、先把三条同类现象摆出来

同一个容器里，还有三件事跟直觉反着：

- 属性注入的环能起来（`b.getA() == ctx.getBean(a)` 是 `true`），只把注入方式换成构造器，立刻抛 `BeanCurrentlyInCreationException`。
- 销毁顺序跟创建顺序严格相反：先建 `first`、`second`、`third`，销毁时是 `third`、`second`、`first`。
- 200 个 Bean、容器里 7 个 `BeanPostProcessor`：我自己的那个在前置、后置各被调了 200 次。

三条都是同一套机制的不同切面 —— 对象什么时候被交出去、交给谁、回来的是不是同一个。

## 二、三句话框架

第一句：**十二步里只有第 4 步和第 8 步是「把对象交出去、再拿回来」，其余十步都是容器叫对象自己的方法。** 能改「容器手里是谁」的，只有这两个环。

第二句：**三级缓存存的不是三个对象，是「成品 / 早期引用 / 造早期引用的工厂」；工厂只在有人来要的时候执行一次，执行完搬进二级、自己删掉。**

第三句：**谁在你初始化完成之前把早期引用要走了，最后进池的就是那个引用，不是你手里这个原对象。**

下面按这三句，一步一步把读数跑出来。

## 三、一条命令，五个实验

整个实验是一个普通 Java 工程，不依赖 Boot，只要 `spring-context`、`spring-aop`、`aspectjweaver` 和 `jakarta.annotation-api` 这几个 jar：

```text
[ENV] java.version=1.8.0_171 spring-context=5.3.31 os=Windows 10
```

`run.ps1` 干三件事：清掉 `out`、用 `javac -encoding UTF-8` 编 `src/lab/*.java`、用 `java` 跑 `lab.Main`。五个实验在同一个 JVM 里依次执行，所以下面贴的每一行都来自同一次运行 —— 换机器、换 Spring 版本、换 JDK 都要重跑，别抄数字。

主类只做一件事：按顺序调五个 lab，单个 lab 抛异常不影响后面的：

```java
public static void main(String[] args) {
    // Spring logs through JUL by default; drop the handlers so the console keeps only this run's lines.
    java.util.logging.LogManager.getLogManager().reset();
    Lab.env();
    step("Lab1Order", () -> Lab1Order.run());
    step("Lab1Scale", () -> Lab1Scale.run());
    step("Lab3Cycle", () -> Lab3Cycle.run());
    step("Lab2Self", () -> Lab2Self.run());
    step("Lab4TwoIdentities", () -> Lab4TwoIdentities.run());
    step("Lab5Destroy", () -> Lab5Destroy.run());
}
```

那个 `reset()` 是给 Windows 控制台用的：Spring 的启动日志走 `java.util.logging`，它的日期格式是本地化的，在 GBK 控制台里会变成乱码，把 handler 摘掉只剩我自己打的英文行，日志才好往文章里贴。

## 四、十二步的真实顺序

先让一个 Bean 把所有回调都实现一遍：`BeanNameAware`、`BeanFactoryAware`、`ApplicationContextAware`、`@PostConstruct`、`InitializingBean`、`init-method`、`@PreDestroy`、`DisposableBean`、`destroy-method`，中间再挂一个自己的 `BeanPostProcessor`。

跑出来的顺序就是下面这样，一行不多一行不少：

```text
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
```

关掉容器，后半段接着来：

```text
[L1] 10 @PreDestroy
[L1] 11 DisposableBean.destroy
[L1] 12 destroy-method
```

第 9 步「使用」不在这个日志里，因为它压根不在造 Bean 的方法里 —— 造完就返回了，等别人 `getBean` 来拿。

<figure>
<svg viewBox="0 0 900 560" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="Bean 十二步：只有第 4、8 步能替换对象">
  <style>
    .t{font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
    .h{font-size:17px;font-weight:600;fill:#1a1a1a}
    .s{font-size:13px;fill:#4a4a4a}
    .n{font-size:12px;fill:#6b6b6b}
    .b{fill:#f5f2ea;stroke:#c9c4b6}
    .b2{fill:#fdf3f2;stroke:#b3261e}
    .g{fill:#eef6f0;stroke:#1d6f42}
  </style>
  <text class="t h" x="30" y="34">十二步：只有第 4、8 步会把对象交出去再拿回来</text>
  <text class="t n" x="30" y="58">其余十步都是容器叫对象自己的方法；三级缓存的工厂挂在第 1 步和第 2 步之间</text>

  <rect class="b" x="30" y="88" width="390" height="48"/>
  <text class="t s" x="46" y="109">1　实例化 createBeanInstance</text>
  <text class="t n" x="46" y="127">构造器返回一个空壳，属性全是 null</text>

  <rect class="b" x="30" y="148" width="390" height="48"/>
  <text class="t s" x="46" y="169">2　属性填充 populateBean</text>
  <text class="t n" x="46" y="187">@Autowired 的 setter / 字段在这一步被赋值</text>

  <rect class="b" x="30" y="208" width="390" height="48"/>
  <text class="t s" x="46" y="229">3　Aware 三个接口</text>
  <text class="t n" x="46" y="247">BeanName / BeanFactory / ApplicationContext</text>

  <rect class="b2" x="30" y="268" width="390" height="48"/>
  <text class="t s" x="46" y="289">4　BPP 前置 ★</text>
  <text class="t n" x="46" y="307">postProcessBeforeInitialization，返回值往下传</text>

  <rect class="b" x="30" y="328" width="390" height="48"/>
  <text class="t s" x="46" y="349">5　@PostConstruct</text>
  <text class="t n" x="46" y="367">不是容器直接调：由 CommonAnnotationBeanPostProcessor 触发</text>

  <rect class="b" x="30" y="388" width="390" height="48"/>
  <text class="t s" x="46" y="409">6　afterPropertiesSet</text>
  <text class="t n" x="46" y="427">InitializingBean，和 @PostConstruct 先后挨着</text>

  <rect class="b" x="470" y="88" width="400" height="48"/>
  <text class="t s" x="486" y="109">7　init-method</text>
  <text class="t n" x="486" y="127">@Bean(initMethod = ...) 配的那个方法</text>

  <rect class="b2" x="470" y="148" width="400" height="48"/>
  <text class="t s" x="486" y="169">8　BPP 后置 ★</text>
  <text class="t n" x="486" y="187">postProcessAfterInitialization：代理就是这里进池的</text>

  <rect class="b" x="470" y="208" width="400" height="48"/>
  <text class="t s" x="486" y="229">9　使用</text>
  <text class="t n" x="486" y="247">不在 doCreateBean 里，等别人 getBean</text>

  <rect class="b" x="470" y="268" width="400" height="48"/>
  <text class="t s" x="486" y="289">10　@PreDestroy</text>
  <text class="t n" x="486" y="307">从这一步起全在销毁阶段，容器 close 时跑</text>

  <rect class="b" x="470" y="328" width="400" height="48"/>
  <text class="t s" x="486" y="349">11　DisposableBean.destroy</text>
  <text class="t n" x="486" y="367">先于你配的 destroy-method</text>

  <rect class="b" x="470" y="388" width="400" height="48"/>
  <text class="t s" x="486" y="409">12　destroy-method</text>
  <text class="t n" x="486" y="427">@Bean(destroyMethod = ...) 配的那个方法</text>

  <rect class="g" x="30" y="452" width="840" height="62"/>
  <text class="t s" x="46" y="474">第 1 步造完空壳、还没填属性，容器就把「怎么造早期引用」挂进三级缓存 singletonFactories</text>
  <text class="t n" x="46" y="498">第 2 步填属性时如果有人反过来要这个 Bean，工厂被执行 —— 这就是属性注入的环能过、构造器的环过不去的原因</text>

  <text class="t n" x="30" y="542">★ 这两步的返回值会被替换：第 8 步换成 BPP 返回的对象；有早期引用时，最后换成二级缓存里那个</text>
</svg>
</figure>

图里那两条 ★ 是整篇的支点：只有它们能把「容器手里的对象」换掉，其余十步改的都是对象自己的状态。

## 五、七个 BPP，等于每个 Bean 被过七遍

一个干净的小容器里，`BeanPostProcessor` 有七个。把清单打出来，你就知道每个 Bean 命中几次：

```text
[L1] BPP_COUNT=7
[L1]   bpp -> org.springframework.context.support.ApplicationContextAwareProcessor
[L1]   bpp -> org.springframework.context.annotation.ConfigurationClassPostProcessor$ImportAwareBeanPostProcessor
[L1]   bpp -> org.springframework.context.support.PostProcessorRegistrationDelegate$BeanPostProcessorChecker
[L1]   bpp -> lab.Lab1Order$TraceBpp
[L1]   bpp -> org.springframework.context.annotation.CommonAnnotationBeanPostProcessor
[L1]   bpp -> org.springframework.beans.factory.annotation.AutowiredAnnotationBeanPostProcessor
[L1]   bpp -> org.springframework.context.support.ApplicationListenerDetector
```

清单里那个 `CommonAnnotationBeanPostProcessor` 就是第 5 步的出处 —— `@PostConstruct` 是它在「前置」这个环里顺手调的，所以十二步里 `@PostConstruct` 排在 04 和 06 之间，不是容器另开一站去调。

注意这份清单也解释了 `ApplicationContextAware` 为什么会走两步：`ApplicationContextAwareProcessor` 本身是个 BPP，Aware 三个接口它是提前在第 3 步用回调塞进去的，`@PostConstruct` 又归另一个 BPP 管。

七个 BPP 就是七次「交出去再拿回来」。Bean 一多，这个数是乘的。我把 Bean 数量从 1 拉到 200，同一份代码跑三遍：

```text
[SCALE] beans=1 bpp=7 bppCallsSeenByMyOwnBpp=1/1 refreshMs=2
[SCALE] beans=200 bpp=7 bppCallsSeenByMyOwnBpp=200/200 refreshMs=20
[SCALE] beans=200 bpp=7 bppCallsSeenByMyOwnBpp=200/200 refreshMs=15
```

`bppCallsSeenByMyOwnBpp` 是只有我自己那一个 BPP 的计数：1 个 Bean 时前后各 1 次，200 个 Bean 时前后各 200 次。乘以容器里的 7 个 BPP，一条链被过 7 × 200 = 1400 次 —— 这个 1400 是拿「每个 BPP 对每个 Bean 调一次」算出来的，我实测到的是自己那一个的 200 次。

启动时间上，1 个 Bean 2 毫秒，200 个 20 毫秒和 15 毫秒（两次）。摊到每个 Bean 不到 0.1 毫秒，这就是「BPP 是乘法」在时间上的可见代价 —— 数字随机器走，量级不会变。

## 六、@PostConstruct 里 getBean(自己)

`Lab2Self` 里那个 Bean 在 `@PostConstruct` 里干一件很朴素的事：`ctx.getBean("selfBean")`。它要的就是自己。

先给这个 Bean 加一个切面，让 `work()` 被 `@Around` 拦住。在 `getBean` 之前和之后各拍一次三级缓存的快照：

```text
[L2-before] caches for 'selfBean' -> level1(singletonObjects)=false level2(earlySingletonObjects)=false level3(singletonFactories)=true | sizes=14/0/1
[L2] getBean(self) inside @PostConstruct -> sameAsThis=false isProxy=true class=lab.Lab2Self$SelfBean$$EnhancerBySpringCGLIB$$50f03f22
[L2-after] caches for 'selfBean' -> level1(singletonObjects)=false level2(earlySingletonObjects)=true level3(singletonFactories)=false | sizes=14/1/0
```

三件事同时发生了：

- 一级缓存里没有 `selfBean`（还在造），三级里有工厂 —— 这说明在 `@PostConstruct` 之前，工厂早就挂好了。
- `getBean` 没抛异常，工厂被执行，返回的是 CGLIB 代理，跟 `this` 不是同一个对象。
- 调用完，二级缓存多了 `selfBean`，三级缓存里那条工厂没了 —— 工厂是一次性的，用完就搬。

把切面摘掉再跑一遍，工厂照样被执行，只是这次工厂返回的就是原对象：

```text
[L2-before] caches for 'selfBean' -> ... level3(singletonFactories)=true | sizes=13/0/1
[L2] getBean(self) inside @PostConstruct -> sameAsThis=true isProxy=false class=lab.Lab2Self$SelfBean
[L2-after] caches for 'selfBean' -> ... level2(earlySingletonObjects)=true level3(singletonFactories)=false | sizes=13/1/0
```

**所以「在初始化方法里拿自己」不是拿不到，是拿到的东西可能已经不是你了。** 有没有切面，决定工厂吐出来的是原身还是代理。

从这里能读出一件容易被忽略的事：**挂上工厂不等于执行工厂。** `@PostConstruct` 之前那次快照里，三级缓存有 1 条、二级 0 条，说明工厂只是挂在那儿，谁也没碰过它；`getBean` 一调，二级立刻从 0 变 1、三级从 1 变 0。没人要，它就一直挂着，`@PostConstruct` 照样往下走。

那为什么不干脆两级 —— 挂的时候就把早期引用造好放二级？因为「要不要提前给代理」这件事，挂工厂的那一刻还没有答案：那时属性还没填，如果每个 Bean 都在这一刻先造一个代理，绝大多数根本没环、没人提前要的 Bean 就白造了一次。三级存的是「怎么造」，把这个问题推到「真有人来要」的那一秒才回答。

上面这段里，能拿读数证实的是「挂上 ≠ 执行」；「两级会多造代理」是这套结构的推论，今天没做两级版本的对照实验。

顺带说一句：这里不报错，是因为属性注入的环靠的就是这条路；而构造器注入的环报的却是 `BeanCurrentlyInCreationException` —— 就差在工厂挂上的时机（第八节有原文）。

## 七、一个 Bean 两个身份

`Lab4TwoIdentities` 把两件事叠在一起：`A` 和 `B` 互相属性注入，同时 `A` 被切面命中。

`B` 填属性时先拿到 `A`，「谁造的」这件事就定了：

```text
[L4] B populated with A: isProxy=true class=lab.Lab4TwoIdentities$A$$EnhancerBySpringCGLIB$$b81ebd2f
```

接着轮到 `A` 自己的 `@PostConstruct`，它看到的是原身：

```text
[L4] @PostConstruct: isAopProxy(this)=false this.class=lab.Lab4TwoIdentities$A
[L4] @PostConstruct: ctx.getBean("a") == this ? false | its class=lab.Lab4TwoIdentities$A$$EnhancerBySpringCGLIB$$b81ebd2f
[L4-in-init] caches for 'a' -> ... level2(earlySingletonObjects)=true level3(singletonFactories)=false | sizes=15/1/0
```

注意这一刻的缓存：一级空、二级有、三级空。说明早期引用已经被 `B` 要走并升级到了二级，工厂也被删了 —— `B` 拿代理这件事，发生在 `A` 的 `@PostConstruct` 之前。

启动完成后，池里放的是代理，`B` 里那个也是它：

```text
[L4] after startup: pooledA isProxy=true class=lab.Lab4TwoIdentities$A$$EnhancerBySpringCGLIB$$b81ebd2f
[L4] after startup: aInB == pooledA ? true
[L4-after] caches for 'a' -> ... level1(singletonObjects)=true level2(earlySingletonObjects)=false level3(singletonFactories)=false | sizes=18/0/0
```

<figure>
<svg viewBox="0 0 900 520" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="一个 Bean 两个身份：B 比 A 的 PostConstruct 更早拿到 A 的代理">
  <style>
    .t{font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
    .h{font-size:17px;font-weight:600;fill:#1a1a1a}
    .s{font-size:14px;fill:#1a1a1a}
    .n{font-size:12px;fill:#5a5a5a}
    .b{fill:#f5f2ea;stroke:#c9c4b6}
    .b2{fill:#fdf3f2;stroke:#b3261e}
    .g{fill:#eef6f0;stroke:#1d6f42}
  </style>
  <text class="t h" x="30" y="34">一个 Bean 两个身份：B 比 A 的 @PostConstruct 更早拿到 A</text>
  <text class="t n" x="30" y="58">米色是原身，红色是代理，绿色是缓存里的动作；读数来自 Lab4 那次运行</text>

  <rect class="b" x="30" y="80" width="260" height="112"/>
  <text class="t s" x="46" y="106">① A 造出空壳</text>
  <text class="t n" x="46" y="132">createBeanInstance 返回原对象</text>
  <text class="t n" x="46" y="154">属性还是 null，一级缓存没有它</text>

  <rect class="g" x="320" y="80" width="260" height="112"/>
  <text class="t s" x="336" y="106">② 挂上工厂</text>
  <text class="t n" x="336" y="132">singletonFactories 存「怎么造早期引用」</text>
  <text class="t n" x="336" y="154">一级、二级都还是空</text>

  <rect class="b2" x="610" y="80" width="260" height="112"/>
  <text class="t s" x="626" y="106">③ B 来要 A</text>
  <text class="t n" x="626" y="132">工厂被执行，包成 CGLIB 代理</text>
  <text class="t n" x="626" y="154">递给 B 的就是这个代理</text>

  <rect class="g" x="30" y="232" width="260" height="112"/>
  <text class="t s" x="46" y="258">④ 代理升级到二级</text>
  <text class="t n" x="46" y="284">earlySingletonObjects 拿到它</text>
  <text class="t n" x="46" y="306">三级那条工厂删掉，只此一次</text>

  <rect class="b" x="320" y="232" width="260" height="112"/>
  <text class="t s" x="336" y="258">⑤ A 的 @PostConstruct</text>
  <text class="t n" x="336" y="284">this 是原身，isAopProxy = false</text>
  <text class="t n" x="336" y="306">getBean(a) 拿回的是代理</text>

  <rect class="b2" x="610" y="232" width="260" height="112"/>
  <text class="t s" x="626" y="258">⑥ 第 8 步之后进池</text>
  <text class="t n" x="626" y="284">池里放的是二级那个代理</text>
  <text class="t n" x="626" y="306">aInB == pooledA → true</text>

  <rect class="g" x="30" y="378" width="840" height="76"/>
  <text class="t s" x="46" y="402">A 的 @PostConstruct 里那次快照：一级 0 / 二级 1 / 三级 0（总 15 / 1 / 0）</text>
  <text class="t n" x="46" y="426">启动完成后：一级 1 / 二级 0 / 三级 0（总 18 / 0 / 0）—— 二级被搬进一级，二级清空，池里只剩代理</text>

  <text class="t n" x="30" y="490">同一份 A 类，内存里同时存在原身和代理；谁被注入、谁进池，由「B 有没有先把早期引用要走」决定</text>
</svg>
</figure>

这里要分清两件事：代理是**第 8 步**做出来的，但「B 拿到的也是代理」靠的是三级缓存那次「提前做」。没有环、没人提前要，代理照样在第 8 步生成，只是没人提前见过它。

## 八、构造器注入的环：差在顺序

同一组 `A`、`B`，只把注入方式从 setter 换成构造器参数。属性注入那版先跑，两个 `true`：

```text
[L3] b.getA() == ctx.getBean(a) ? true
[L3] a.getB() == ctx.getBean(b) ? true
```

构造器那版换成同一张图，起不来：

```text
[L3] rootCause=org.springframework.beans.factory.BeanCurrentlyInCreationException
[L3] message=Error creating bean with name 'ctorA': Requested bean is currently in creation: Is there an unresolvable circular reference?
```

差别只有一个：工厂挂上的时机在第 1 步之后。构造器的参数必须在新对象出来之前就齐，`ctorA` 找 `ctorB`、`ctorB` 又找 `ctorA` 的时候，`ctorA` 连空壳都还没有，三级缓存里自然什么都没有，只能撞在「这个 Bean 正在创建」的登记表上。

**属性注入能过、构造器过不去，不是因为构造器更严格，是因为构造器要的参数在「挂工厂」这一步之前就得齐。**

## 九、销毁倒着来

三个 Bean，`third` 靠 `@DependsOn` 排到 `first`、`second` 后面。创建顺序、销毁顺序一起打出来：

```text
[L5] created first
[L5] created second
[L5] created third
[L5] destroyed third
[L5] destroyed second
[L5] destroyed first
```

严格倒序。这条我只贴读数、不贴源码：容器关闭时是倒着遍历「登记过销毁方法的 Bean 名单」，所以后建的后死、先建的最后死。你没配销毁方法的 Bean 不进这份名单，也就不参与这个顺序。

顺带说一句，这个倒序对「谁依赖谁」是友好的：依赖方先死、被依赖方后死，不会出现「依赖的对象已经销毁了还在用」。

## 十、一条时间线

把今天这套跑法按时间排一下，你要复现照着走：

1. t=0：`run.ps1` 编译并跑 `lab.Main`，五个实验在同一个 JVM 里依次执行，第一条输出是 `[ENV] java.version=1.8.0_171 spring-context=5.3.31`。
2. t+0：`Lab1Order` 起一个小容器，一个 Bean 走完 01 到 08，打 7 个 BPP 的清单和「关容器前 17 个单例」，`close()` 后补 10 到 12。
3. t+1：`Lab1Scale` 分别造 1 个、200 个、200 个 Bean，各记一次 `refreshMs`（2 / 20 / 15）。
4. t+2：`Lab3Cycle` 先跑属性注入的环（两个 `true`），再跑构造器版本的同一张图（`BeanCurrentlyInCreationException` 原文）。
5. t+3：`Lab2Self` 先带切面跑一轮（`sameAsThis=false`，缓存 14/0/1 → 14/1/0），再摘掉切面跑一轮（`sameAsThis=true`）。
6. t+4：`Lab4TwoIdentities` 跑带环 + 带切面那版，在 `@PostConstruct` 里拍缓存（15/1/0），启动完再拍（18/0/0），比对 `aInB == pooledA`。
7. t+5：`Lab5Destroy` 建三个 Bean、`close()`，看销毁顺序。
8. 收尾：`out/` 是编译产物，删掉重跑一遍就是干净的一套读数。

全部代码在 `code/bean-lifecycle/`，`run.ps1` 一条命令跑完。想自己推演「不同组合下 `@PostConstruct` 里拿到的到底是谁」，可以玩这个[身份账本]({{ '/demo/bean-lifecycle/' | relative_url }})。

## 三句话收尾

第一句：**十二步里只有 4 和 8 能把对象换掉。** 第 8 步是代理进池的正常路径，第 4 步是「有人提前要」的例外路径。

第二句：**三级缓存的工厂是一次性的。** 谁先来要，工厂就为谁执行一次，结果进二级、工厂删除；后面再来人要，拿的是二级里那个现成的。

第三句：**「容器里的 Bean」和「你自己 `this`」可以是两个对象。** 有切面、又有人提前要过，`@PostConstruct` 里的 `this` 是原身，注入到别人身上和池里的是代理。

## 配套代码

- `src/lab/Lab.java`：日志输出与三级缓存反射探针（读 `singletonObjects` / `earlySingletonObjects` / `singletonFactories`）。
- `src/lab/Lab1Order.java`：一个 Bean 十二步全实现 + 一个自定义 BPP，打顺序与 7 个 BPP 清单。
- `src/lab/Lab1Scale.java`：1 个 / 200 个 / 200 个 Bean 的启动耗时与 BPP 调用次数。
- `src/lab/Lab2Self.java`：`@PostConstruct` 里 `getBean(自己)`，带切面与不带切面各一轮，各拍两次缓存快照。
- `src/lab/Lab3Cycle.java`：属性注入的环与构造器注入的环，只改注入方式。
- `src/lab/Lab4TwoIdentities.java`：`A` ↔ `B` 带环 + `A` 带切面，打「一个 Bean 两个身份」。
- `src/lab/Lab5Destroy.java`：三个 Bean 的创建顺序与销毁顺序。
- `run.ps1`：编译 + 运行一条命令；`out/` 是编译产物，可随时删。

## 边界

- 所有读数来自本机 Windows 10 + Oracle JDK **1.8.0_171** + `spring-context` **5.3.31**（与 Boot 2.7.18 同一条版本线），不依赖 Boot。换 Spring 大版本、换 JDK 都要重跑；6.x 的销毁流程和 5.x 不一样，别拿这篇的数字套。
- CGLIB 代理类名里的 `$$50f03f22` 这种后缀每次运行都不一样，属正常；比对时看 `isProxy` 和「是不是同一个引用」，别看类名。
- 三级缓存的三个 Map 名（`singletonObjects` / `earlySingletonObjects` / `singletonFactories`）是 `DefaultSingletonBeanRegistry` 的私有字段，我是用反射读的；字段名在别的版本上可能变，换版本要先确认还能读到。
- `singletons in context before close=17`、缓存总数 14/15/18 这几个数包含容器自己的基础设施单例，跟 Bean 数量不是一一对应，只能同版本内横向比。
- 「1400 次调用」是 7 个 BPP × 200 个 Bean 算出来的；我实测到的是自己那一个 BPP 的前后各 200 次。`refreshMs` 只有两三次采样，看量级别当基准。
- 第 8 步「代理在这里进池」这句，靠的是 `Lab4` 的读数（池里 `isProxy=true`、`aInB == pooledA`）加 `AbstractAutoProxyCreator#postProcessAfterInitialization` 的行为；这次没有把方法体逐行贴出来。
- 销毁倒序是读数；成因（倒着遍历登记过销毁方法的 Bean）来自源码阅读，今天没做对照实验。
- 这套实验没有开 Boot，所以不带 `spring-boot-starter` 那层自动配置；Boot 2.6 起默认禁止循环依赖这条是版本行为，跟本文量的机制不冲突。
