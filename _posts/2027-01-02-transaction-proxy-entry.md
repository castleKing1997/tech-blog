---
layout: default
title: 「同一个 @Transactional 方法，this 调用提交了两行，走代理一行没留」
description: 同一段方法体、同一个注解，只把 this.inner() 换成从容器里拿代理再调，表里的行数从 2 变成 0，还多抛一个 UnexpectedRollbackException；protected 上加注解进去时 txActive=false，受检异常默认不回滚。六个实验在 Spring 5.3.31 + H2 + JDK 8 上一次跑完，读数原样贴。
date: 2027-01-02 13:10:00 +0800
tags: [spring, transaction, aop, proxy, cglib]
---

你有没有遇到过这种情况：`@Transactional` 明明写着，`try-catch` 也明明接住了异常，数据库里就是多出几行改不掉。

先看两个我在这台机器上刚跑出来的读数。代码在 `code/proxy-tx/`，`.\run.ps1` 一条命令复现，Spring 5.3.31 + H2 1.4.200 + JDK 1.8.0_171。

**读数一**：外层方法标了 `@Transactional`，先插一行，再 `this.inner()` 调自己另一个标了 `@Transactional` 的方法，内层插一行后抛 `IllegalStateException`，外层 `catch` 住。表里最后是 **2 行**：

```text
[L1] outer entry, txActive=true txName=lab.SelfCallService.outerCatchesSelf
[L1] this == beanInPool ? false isAopProxy(this)=false
[self] inner body, txActive=true txName=lab.SelfCallService.outerCatchesSelf
[L1] outer caught: IllegalStateException boom-self
[L1] outer about to return normally
[rows] L1 after outer returned = 2
```

**读数二**：方法体一个字没改，只把调用换成 `ctx.getBean(SelfCallService.class).inner("proxy")`。表里 **0 行**，而且外层「正常返回」之后抛了异常：

```text
[proxy] inner body, txActive=true txName=lab.SelfCallService.outerCatchesProxy
[L2] outer caught: IllegalStateException boom-proxy
[L2] outer about to return normally
[L2] outer threw: org.springframework.transaction.UnexpectedRollbackException
[L2] message: Transaction rolled back because it has been marked as rollback-only
[rows] L2 after outer returned = 0
```

**注解生效与否，不看注解写在哪，看这一次调用有没有先撞上那层壳。** 这篇就把这层壳量出来。

## 一、先把三条同类现象摆出来

同一个容器里，还有三件事跟直觉反着：

- 同一个 Bean、同一个 `@Transactional`，方法写成 `protected`，进去时 `txActive=false`、`txName=null`，异常抛出去也没人回滚，行留着。
- 同一个受检异常，默认配置下提交（1 行），加上 `rollbackFor = Exception.class` 才回滚（0 行）。
- 事务里两次 `DataSourceUtils.getConnection` 拿到的是同一个连接、`autoCommit=false`；方法返回后再拿就是另一条连接、`autoCommit=true`。

三条都是同一件事的不同面：事务是挂在「进入方法的那条路」上的，不是挂在方法体里的。

## 二、三句话框架

第一句：**事务不在你的方法体里，在调用方和你之间那层壳里。** 壳在进方法前开事务、出方法后提交或回滚，方法体里只负责写 SQL。

第二句：**这层壳只在「别人调你」时存在。** 你调自己，走的是普通方法调用，你自己那个 `this` 根本不是容器里带壳的对象。

第三句：**同一个注解能给出两种完全相反的结局，因为决定结局的是「这次调用有没有穿壳」，不是注解本身。**

下面按这三句，一步一步把读数跑出来。

## 三、一条命令，六个实验

一个普通 Java 工程，不依赖 Boot，只要 `spring-context`、`spring-aop`、`spring-jdbc`、`spring-tx` 和 H2 这五个 jar：

```text
spring=5.3.31 jdk=1.8.0_171
```

配置就是一个 `@Configuration` 加 `@EnableTransactionManagement`，数据源是 `DriverManagerDataSource` 连 H2 内存库，事务管理器是 `DataSourceTransactionManager`，表只有 `t_order(id, note)`。六个 lab 串在同一个 JVM 里，同一个 `ApplicationContext` 里跑，输出一次成型。

## 四、第 1 步：容器交给你的对象是什么

先确认池子里那个对象跟你写的类是什么关系。一个有接口的 Bean、一个没接口的 Bean，各拿一次：

```text
[L3] bean(OrderApi).class = com.sun.proxy.$Proxy19
[L3] bean(OrderApi): isAopProxy=true isJdkDynamicProxy=true isCglibProxy=false
[L3] bean(SelfCallService).class = lab.SelfCallService$$EnhancerBySpringCGLIB$$63bc95cd
[L3] bean(SelfCallService): isAopProxy=true isJdkDynamicProxy=false isCglibProxy=true superclass=lab.SelfCallService
```

两个都是代理，但不是同一种。有接口走 JDK 动态代理，类名是 `com.sun.proxy.$Proxy19`，你的类名一个字母都不在里面；没接口走 CGLIB，类名是你类名加 `$$EnhancerBySpringCGLIB$$` 后缀，父类正是 `lab.SelfCallService`。

所以「没接口时 `instanceof` 还是真的」这件事不用怀疑，它本来就是个子类。

**注意，从容器里 `getBean` 拿到的永远是壳，不是你的对象。** 你写的那个对象在壳里面，壳通过一个拦截器链把调用转给它。

至于用哪种代理，取决于 `@EnableTransactionManagement` 的 `proxyTargetClass`：默认 `false`，有接口就 JDK 代理；设成 `true` 才全部走 CGLIB。这一条今天没做对照，是配置属性的语义，读数只证明当前配置下确实是「有接口 JDK、没接口 CGLIB」。

## 五、第 2 步：方法体里的 `this` 是谁

这一步是整件事的根。在 `@Transactional` 的方法体里，打一行身份比对 —— 把 `this` 和容器里那个 Bean 比：

```text
[L1] this == beanInPool ? false isAopProxy(this)=false
```

两个都是 false。**方法体里的 `this` 不是池子里那个带壳的对象，它也没有被代理。** 壳是壳，你是你，壳把调用转发给你，你在自己的方法体里再调自己，就是从「你」出发的普通 Java 调用，壳根本不在路上。

这就解释了一个常见的困惑：为什么内层方法里 `txActive=true`？

```text
[self] inner body, txActive=true txName=lab.SelfCallService.outerCatchesSelf
```

因为外层已经开过事务了，事务是绑在线程上的，线程里任何代码去问「现在有事务吗」，答案都是 true。**`txActive=true` 不能证明内层注解生效，只能证明「这个线程上确实有事务」。** 真正能区分的是 `txName` —— 它还是外层方法的名字，说明内层压根没开新事务，它是蹭着外层那条连接在跑。

## 六、第 3 步：同一段方法体，两条路

把两条路画出来，就是下面这张图：

<svg viewBox="0 0 960 430" width="100%" role="img" aria-label="两条调用入口：经代理壳进入会开事务，this 直连绕过壳">
  <style>
    .pt-l { fill: #333; font-family: -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif; font-size: 14px; }
    .pt-t { fill: #111; font-family: -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif; font-size: 17px; font-weight: 600; }
    .pt-box { fill: #fff; stroke: #bbb; stroke-width: 1.5; rx: 8; }
    .pt-shell { fill: #eef4ff; stroke: #4a7fd4; stroke-width: 2; }
    .pt-body { fill: #f7f7f7; stroke: #999; stroke-width: 1.5; }
    .pt-skip { fill: #fff6f0; stroke: #d97b3f; stroke-width: 2; stroke-dasharray: 7 5; }
    .pt-n { fill: #4a7fd4; font-family: -apple-system, "Segoe UI", sans-serif; font-size: 15px; font-weight: 700; }
    .pt-s { stroke: #666; stroke-width: 1.8; fill: none; marker-end: url(#pt-a); }
    .pt-sd { stroke: #d97b3f; stroke-width: 2; fill: none; stroke-dasharray: 7 5; marker-end: url(#pt-b); }
  </style>
  <defs>
    <marker id="pt-a" markerWidth="10" markerHeight="10" refX="8" refY="3" orient="auto"><path d="M0,0 L8,3 L0,6 z" fill="#666"/></marker>
    <marker id="pt-b" markerWidth="10" markerHeight="10" refX="8" refY="3" orient="auto"><path d="M0,0 L8,3 L0,6 z" fill="#d97b3f"/></marker>
  </defs>

  <text class="pt-t" x="40" y="34">路径 A：别人调你（走壳）</text>
  <text class="pt-t" x="520" y="34">路径 B：你调自己（this，跳过壳）</text>

  <rect class="pt-box" x="40" y="56" width="120" height="40"/>
  <text class="pt-l" x="58" y="81">调用方（外部）</text>

  <rect class="pt-shell" x="205" y="46" width="170" height="60"/>
  <text class="pt-l" x="220" y="70">① 代理壳 / 拦截器</text>
  <text class="pt-l" x="220" y="92">开事务 · 提交或回滚</text>

  <rect class="pt-body" x="205" y="170" width="170" height="60"/>
  <text class="pt-l" x="220" y="196">② outer 方法体</text>
  <text class="pt-l" x="220" y="216">（this 就是原身）</text>

  <path class="pt-s" d="M160,76 L200,76"/>
  <path class="pt-s" d="M290,106 L290,166"/>

  <rect class="pt-box" x="520" y="56" width="150" height="40"/>
  <text class="pt-l" x="536" y="81">outer 方法体里</text>

  <rect class="pt-skip" x="690" y="46" width="210" height="64"/>
  <text class="pt-l" x="704" y="72">③ 代理壳不在路上</text>
  <text class="pt-l" x="704" y="94">不拦截 · 不开新事务</text>

  <rect class="pt-body" x="520" y="170" width="150" height="60"/>
  <text class="pt-l" x="536" y="196">④ inner 方法体</text>
  <text class="pt-l" x="536" y="216">（注解没人看）</text>

  <path class="pt-sd" d="M595,96 L595,166"/>

  <rect x="40" y="270" width="880" height="120" class="pt-box" style="fill:#fafafa"/>
  <text class="pt-l" x="60" y="298">两条路的差别只有一处：<tspan font-weight="600">进方法体的那一步有没有先经过拦截器</tspan>。</text>
  <text class="pt-l" x="60" y="326">走 A：拦截器先开事务、把连接绑到线程上，方法体里写 SQL 就用那条连接，出方法时按规则提交或回滚。</text>
  <text class="pt-l" x="60" y="354">走 B：拦截器完全没参与，方法体直接开跑。这时线程上如果已经有事务（外层开的），SQL 就蹭那条连接；</text>
  <text class="pt-l" x="60" y="378">  如果外层也没事务，就是每条语句自己提交 —— 内层那个注解从头到尾没人读过。</text>
</svg>

图上是两条路，代码里就是两种写法。先看路径 B，也就是 `this.inner()`：

```text
[L1] outer entry, txActive=true txName=lab.SelfCallService.outerCatchesSelf
[L1] this == beanInPool ? false isAopProxy(this)=false
[self] inner body, txActive=true txName=lab.SelfCallService.outerCatchesSelf
[L1] outer caught: IllegalStateException boom-self
[L1] outer about to return normally
[rows] L1 after outer returned = 2
```

内层插的 `inner-self` 和外层插的 `outer-self` 都在，因为两行跑的是同一条连接、同一个事务，内层抛的异常被外层 `catch` 掉了，外层正常返回，事务正常提交。

这里有件事容易被忽略：**内层那个 `@Transactional` 按设计应该是「加入外层事务」，所以即使它生效了，异常抛出时也会把整个事务标成 rollback-only。** 而这次没标，才导致「捕获后提交成功」。换句话说，2 行这个结果本身就是「内层注解没生效」的证据。

再看路径 A，只改调用那一行：

```text
[L2] outer entry, txActive=true txName=lab.SelfCallService.outerCatchesProxy
[proxy] inner body, txActive=true txName=lab.SelfCallService.outerCatchesProxy
[L2] outer caught: IllegalStateException boom-proxy
[L2] outer about to return normally
[L2] outer threw: org.springframework.transaction.UnexpectedRollbackException
[L2] message: Transaction rolled back because it has been marked as rollback-only
[rows] L2 after outer returned = 0
```

同一个 bean、同一个方法体、同样 `catch` 住异常，结局是 0 行。差别只有一处：这次 `inner` 是从代理上进去的，拦截器参与了。

## 七、第 4 步：为什么「正常返回」也会失败

看 L2 那两行的顺序：外层在自己的方法体里正常走到了结尾，打印了 `outer about to return normally`，然后才抛 `UnexpectedRollbackException`。

抛出点不在你的代码里，在拦截器的提交阶段。

拦截器退出时要做的事是「提交」，而提交前它会看一眼这个事务有没有被标记成 rollback-only。内层那次失败已经把它标上了，于是提交这条路走不通，换成抛 `UnexpectedRollbackException`，消息原文就是 `Transaction rolled back because it has been marked as rollback-only`。

**一个事务被标成 rollback-only 之后，没有任何办法把它「救回来」。** 你在外层再怎么 `catch`、再怎么补数据，最后提交那一下都会失败，而且失败发生在方法体之外，`catch` 抓不到 —— 除非你把 `try-catch` 包在调用方的外层。

顺带说一句，这条也解释了生产里最烦的一种日志：业务方法里一切正常，接口却报 500，堆栈里只有一行 `UnexpectedRollbackException`，看不出是哪次内层调用把事务搞坏的。要查的是「这次请求里，有没有一个内层事务失败后被上层吞掉了异常」。

## 八、第 5 步：受检异常默认不回滚

第二组现象。一个方法插一行，然后抛 `java.lang.Exception`；另一个方法体一样，注解加了 `rollbackFor`：

```text
[L4] plainChecked, txActive=true
[L4] plain caught: java.lang.Exception
[rows] L4 plainChecked (no rollbackFor) = 1
[L4] rollbackChecked, txActive=true
[L4] rollbackFor caught: java.lang.Exception
[rows] L4 rollbackChecked (rollbackFor=Exception) = 0
```

同样是受检异常，一个是 1 行、一个是 0 行。默认的 `@Transactional` 只在 `RuntimeException` 和 `Error` 上回滚，`Exception` 这一支不算；`rollbackFor = Exception.class` 才把它算进去。

注意这两行 `txActive=true` —— 事务都开了，区别只在出方法时拦截器判定「这个异常要不要回滚」。所以「事务没生效」和「事务生效了但没回滚」是两件完全不同的事，只看 `txActive` 分不出来，得看行数。

## 九、第 6 步：`protected` 上加注解，静默失效

第三个现象，同一个 Bean 里两个方法，注解一模一样，只有修饰符不同：

```text
[L5] bean class = lab.AccessService$$EnhancerBySpringCGLIB$$f55b743f
[L5] protectedTx body, txActive=false txName=null
[L5] protected call threw: IllegalStateException
[rows] L5 protectedTx = 1
[L5] publicTx body, txActive=true txName=lab.AccessService.publicTx
[L5] public call threw: IllegalStateException
[rows] L5 publicTx = 0
```

Bean 是被代理了的（类名带 `$$EnhancerBySpringCGLIB$$`），但 `protected` 那个方法进去时 `txActive=false`、`txName=null`：壳在，壳对这个方法不做事。结果就是行留着、异常照抛、不报错、不警告。

`public` 那个才对上：`txActive=true`、`txName=lab.AccessService.publicTx`、行数 0。

**这是最容易踩的一脚：不生效、不报错、不改行数。** 你只能靠「事务里打一行 `txActive`」这种笨办法发现它。

至于为什么，源码里能查到一个开关：注解驱动的事务属性解析默认只看 `public` 方法，非 `public` 的方法拿不到事务属性，自然也就不被拦截。这一条我今天没做对照实验（没去把那个开关翻过来再跑一遍），读数只能证明「这个 `protected` 方法进去时没有事务」，成因那半句当参考就好。

## 十、第 7 步：事务边界到底在哪

最后量一下边界本身，不靠猜。在一个 `@Transactional` 方法里连拿两次连接，方法返回之后再拿一次：

```text
[L6] in tx, sameConnection=true autoCommit=false txName=lab.TxBoundaryService.twoReadsInOneTx
[L6] bean class = lab.TxBoundaryService$$EnhancerBySpringCGLIB$$47341d81
[L6] after tx, sameConnection=false autoCommit=true
[rows] L6 after commit = 1
```

方法体里两次拿的是同一个连接，`autoCommit` 被关掉了；方法返回之后拿到的是另一条连接，`autoCommit` 回到 `true`。

**事务边界就是「同一个连接 + `autoCommit=false`」这一对的存活区间，而这对是拦截器在方法调用前后负责开和关的。** 方法体里所有 SQL 能凑成一个事务，靠的是数据库连接被提前绑到线程上、大家共用一条；不是靠注解本身有什么魔法。

`sameConnection=false` 这条读数之所以这么干净，是因为这里用的是不池化的 `DriverManagerDataSource`：提交时直接把物理连接关掉，下次拿必然是新的。换成连接池，同一个物理连接可能被复用到，这条读数就得重跑。

## 十一、一条时间线

把今天这套跑法按时间排一下，你要复现照着走：

1. t=0：`run.ps1` 编译并跑 `lab.Main`，六个实验在同一个 JVM 里依次执行，第一条输出是 `spring=5.3.31 jdk=1.8.0_171`。
2. t+0：L1 清表 → `outerCatchesSelf()` → 打印身份、内外层 `txName` → 数行数（2）。
3. t+1：L2 清表 → `outerCatchesProxy()` → 内层从代理进 → 外层提交失败 → 打异常类名与消息 → 数行数（0）。
4. t+2：L3 从容器各拿一个有接口的 Bean 和一个没接口的 Bean，打类名与三种 `isXxxProxy` 判定。
5. t+3：L4 受检异常两轮，各清表、各数一次（1 / 0）。
6. t+4：L5 同一个 Bean 的 `protected` 与 `public` 各跑一轮，各数一次（1 / 0）。
7. t+5：L6 事务里两次拿连接、方法外再拿一次，比对引用与 `autoCommit`。
8. 收尾：`out/` 是编译产物，删掉重跑一遍就是干净的一套读数。

全部代码在 `code/proxy-tx/`，`run.ps1` 一条命令跑完。想自己练「这次调用到底走没走壳」，可以玩这个[事务判官]({{ '/demo/proxy-tx/' | relative_url }})。

## 三句话收尾

第一句：**事务是壳开的，不是注解开的。** 注解只是告诉壳「这次要开事务」，壳不在场，注解就是一行注释。

第二句：**`this` 调自己永远绕过壳。** 方法体里的 `this` 不是池子里那个对象，`isAopProxy(this)=false` 就是这件事的读数。

第三句：**「有事务」和「会回滚」是两个独立判断。** `txActive=true` 只说明线程上有事务；回不回滚看异常类型、看有没有被标 rollback-only，最终看行数。

## 配套代码

- `src/lab/TxConfig.java`：`@EnableTransactionManagement` + H2 数据源 + `DataSourceTransactionManager` + `JdbcTemplate`。
- `src/lab/SelfCallService.java`：L1/L2 的主角，`outerCatchesSelf()`、`outerCatchesProxy()`、`inner()` 三段，以及 `this` 身份比对。
- `src/lab/OrderApi.java` / `OrderApiImpl.java`：带接口的事务 Bean，用来验 JDK 动态代理。
- `src/lab/CheckedService.java`：L4，受检异常默认与 `rollbackFor` 各一个。
- `src/lab/AccessService.java`：L5，同 Bean 内 `protected` 与 `public` 各一个。
- `src/lab/TxBoundaryService.java`：L6，事务内两次拿连接、事务外再拿一次。
- `src/lab/Main.java`：六个 lab 的调度与行数统计。
- `run.ps1`：编译 + 运行一条命令；`out/` 是编译产物，可随时删。

## 边界

- 所有读数来自本机 Windows 10 + Oracle JDK **1.8.0_171** + `spring-tx`/`spring-jdbc` **5.3.31** + H2 **1.4.200**，不依赖 Boot。换 Spring 大版本、换 JDK、换数据库都要重跑。
- CGLIB 代理类名里的 `$$63bc95cd`、`$$f55b743f`、`$$47341d81` 每次运行都不同，属正常；比对时看 `isCglibProxy` 和父类名，别看后缀。
- L2 的 `UnexpectedRollbackException` 是「内层加入外层事务、内层失败、外层吞异常后提交」这个组合的结果。如果内层配成 `REQUIRES_NEW`，它会另开事务，失败只回滚自己 —— 这个组合今天没跑，别直接外推。
- `protected` 那条的读数只到「进去时没有事务」。成因（注解解析默认只看 `public` 方法）来自源码阅读，今天没做翻开关的对照实验；要下定论得补一版实验。
- L6 的 `sameConnection=false` 依赖不池化的 `DriverManagerDataSource`；用连接池时同一物理连接会被复用，读数可能变成 `true`，这一条必须按你的数据源重跑。
- 六个 lab 共用一张 `t_order`，每个 lab 之间 `truncate`，所以行数能横向比；`truncate` 会重置自增 id，别拿 id 跨 lab 认记录。
- 全部实验都在单线程里跑，没有并发场景；并发下的事务边界还得看传播行为和锁，这篇不涉及。
