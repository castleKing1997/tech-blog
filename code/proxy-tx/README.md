# proxy-tx：@Transactional 到底有没有被碰上

配套文章：`_posts/2027-01-02-transaction-proxy-entry.md`

## 怎么跑

不需要 Maven，jar 直接取本机 `.m2`（Spring 5.3.31 + H2 1.4.200，JDK 1.8.0_171）：

```powershell
cd D:\LLC\MyProject\技术博客\code\proxy-tx
.\run.ps1
```

`run.ps1` 做两件事：用 `javac -encoding UTF-8` 把 `src` 编进 `out`，再用 `java -cp "out;<jar 列表>" lab.Main` 跑。六个 lab 串在同一个 JVM 里，一次输出即完整快照；换 Spring 版本或换 JDK 都要重跑，别拿旧读数。

## 实测快照（2027-01-02，本机一次运行，原样贴）

```
spring=5.3.31 jdk=1.8.0_171

==== L1 this.inner() : annotated, but no proxy on the way ====
[L1] outer entry, txActive=true txName=lab.SelfCallService.outerCatchesSelf
[L1] this == beanInPool ? false isAopProxy(this)=false
[self] inner body, txActive=true txName=lab.SelfCallService.outerCatchesSelf
[L1] outer caught: IllegalStateException boom-self
[L1] outer about to return normally
[rows] L1 after outer returned = 2

==== L2 same body, inner called through the proxy ====
[L2] outer entry, txActive=true txName=lab.SelfCallService.outerCatchesProxy
[proxy] inner body, txActive=true txName=lab.SelfCallService.outerCatchesProxy
[L2] outer caught: IllegalStateException boom-proxy
[L2] outer about to return normally
[L2] outer threw: org.springframework.transaction.UnexpectedRollbackException
[L2] message: Transaction rolled back because it has been marked as rollback-only
[rows] L2 after outer returned = 0

==== L3 what the container hands you ====
[L3] bean(OrderApi).class = com.sun.proxy.$Proxy19
[L3] bean(OrderApi): isAopProxy=true isJdkDynamicProxy=true isCglibProxy=false
[L3] bean(SelfCallService).class = lab.SelfCallService$$EnhancerBySpringCGLIB$$63bc95cd
[L3] bean(SelfCallService): isAopProxy=true isJdkDynamicProxy=false isCglibProxy=true superclass=lab.SelfCallService

==== L4 checked exception, with and without rollbackFor ====
[L4] plainChecked, txActive=true
[L4] plain caught: java.lang.Exception
[rows] L4 plainChecked (no rollbackFor) = 1
[L4] rollbackChecked, txActive=true
[L4] rollbackFor caught: java.lang.Exception
[rows] L4 rollbackChecked (rollbackFor=Exception) = 0

==== L5 protected vs public, same bean, same annotation ====
[L5] bean class = lab.AccessService$$EnhancerBySpringCGLIB$$f55b743f
[L5] protectedTx body, txActive=false txName=null
[L5] protected call threw: IllegalStateException
[rows] L5 protectedTx = 1
[L5] publicTx body, txActive=true txName=lab.AccessService.publicTx
[L5] public call threw: IllegalStateException
[rows] L5 publicTx = 0

==== L6 where the transaction boundary actually is ====
[L6] in tx, sameConnection=true autoCommit=false txName=lab.TxBoundaryService.twoReadsInOneTx
[L6] bean class = lab.TxBoundaryService$$EnhancerBySpringCGLIB$$47341d81
[L6] after tx, sameConnection=false autoCommit=true
[rows] L6 after commit = 1
```

读法：L1 与 L2 是同一段方法体、同一个注解，只换了调用方式，行数从 2 变成 0，还多出 `UnexpectedRollbackException`；L1 里 `this == beanInPool` 是 false，`isAopProxy(this)` 也是 false，说明方法体里那个 `this` 不是容器里那个带拦截器的对象。CGLIB 类名后缀（`$$63bc95cd` 之类）每次运行都不同，比对时只看 `isCglibProxy` 和父类名。

## 踩过的坑

- H2 用 `jdbc:h2:mem:txlab;DB_CLOSE_DELAY=-1`，漏了 `DB_CLOSE_DELAY` 连接一关库就没了，后面查表会报表不存在。
- `DriverManagerDataSource` 不池化，每次 `getConnection` 都是新物理连接，L6 里「跨事务不是同一条连接」才这么稳定；换成池化数据源这条读数要重跑。
- L5 的 `protected` 方法只有和 `AccessService` 同包（`lab`）才调得到，从别的包调不动，别以为是代理拦的。
- `@EnableTransactionManagement` 默认 `proxyTargetClass=false`，有接口就是 JDK 代理；想全用 CGLIB 才加 `proxyTargetClass=true`。
- Spring 启动日志走 JUL，GBK 控制台会乱码，`Main` 一进来先 `LogManager.getLogManager().reset()`。
- H2 的 `truncate table` 会重置自增 id，所以每个 lab 之间的行数计数互不影响，但 id 会从头开始，别用 id 判断跨 lab 的记录。
