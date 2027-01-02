# 技术博客

**站点：https://castleking1997.github.io/tech-blog/**

拆 JDK 源码、跑本机数字，把那些流传很广的「标准答案」逐句对一遍。

## 目录

- `_posts/` — 文章源文件（Markdown），文件名即 URL 的 slug
- `code/` — 每篇文章的配套代码，可独立编译运行
- `demo/` — 浏览器里能直接用的演算器与自测题
- `assets/site.css`、`_layouts/` — 站点样式与布局
- `docs/agents/` — 仓库的 agent 配置（issue 跟踪、标签、文档布局）

推 `main` 触发 GitHub Actions 的 Jekyll 构建并部署 Pages；写作与发布约定见 `AGENTS.md`。

## 配套代码

- `code/hashmap-lab` — 树化阈值 64、扩容保序、扰动函数三组实测
- `code/jvm-lab` — 内存分块、四种收集器日志、提前晋升、四种 OOM 各炸一遍
- `code/instantiation-lab` — 类加载与 `<clinit>` 顺序、`allocateInstance` 只分配不装配、对象头与压缩指针
- `code/threadpool-lab` — 一次 execute 的四道判断、三种队列的分流对比、ctl 拆位、四种拒绝策略
- `code/synchronized-lab` — 一条 monitorenter 时间线、200 轮争抢、同类 40 个对象的撤销计数、hash 与偏向抢同一块位置
- `code/volatile-lab` — 标志位可见性、i++ 丢更新、volatile 数组元素与 AtomicIntegerArray、读写的 ns/op、五个方法的汇编
- `code/aqs-lab` — 一次 unlock 只醒一个的队列 dump、unpark 许可证上限、1/2/4/8 线程的 CAS 重试次数、ABA、LongAdder 与那段 lock cmpxchg
- `code/chm-tl` — 桶结构与锁桶头时 get/同桶 put/异桶 put 的耗时、构造器传参与实际表长、计数摊格子、扩容滞后、ThreadLocal 槽位与线程池串值
- `code/mysql-index` — 200 万行的索引页数账、回表与覆盖索引的耗时、深分页四种写法、key_len 算术、估算与实际的差
- `code/mysql-tx-lock` — 2 万行表的锁条数（RR 20039 对 RC 21）、主键与唯一索引点查的 1 条/2 条、空档锁挡住不存在的 id、等锁与死锁日志、supremum 锁按叶子页数铺开（39 页 38 条 / 573 页 572 条）
- `code/bean-lifecycle` — 一个 Bean 十二步的真实顺序、7 个 BeanPostProcessor 的乘法、`@PostConstruct` 里 `getBean(自己)` 拿回代理（sameAsThis=false）、构造器环报 BeanCurrentlyInCreationException、销毁严格倒序
- `code/proxy-tx` — 自调用绕过代理壳（2 行提交）与走代理（0 行 + UnexpectedRollbackException）、JDK 与 CGLIB 两种代理类名、受检异常默认不回滚、`protected` 上注解静默失效、事务边界是「同一连接 + autoCommit=false」

## 演示页

- `demo/hashmap-bucket` — 落桶演算器与自测题
- `demo/jvm-board` — GC 日志 / OOM 报错读牌器与自测题
- `demo/class-birth` — 对象字节演算器（字段偏移与总大小）与自测题
- `demo/threadpool` — 线程池演算器（每个任务进线程、进队列、扩容还是被拒）与自测题
- `demo/synchronized` — 对象头推演器（进几个线程、这个类撤销过几次，看头落在哪一级）与自测题
- `demo/volatile` — volatile 判定器（字段 × 动作，看可见性、原子性、有没有那条 lock）与自测题
- `demo/aqs` — AQS 队列推演器（几个人排队、unlock 一次谁醒、被 interrupt 的人怎么跳过）与自测题
- `demo/chm-tl` — 选路推演器（需求 × 线程来源，该共享还是各存一份、会踩什么坑）与自测题
- `demo/mysql-index` — 读法账本（过滤走哪棵树 × 要哪些列，读多少索引项、回几次表）与自测题
- `demo/mysql-lock` — 锁范围账本（WHERE 形态 × 隔离级别，留几条锁、锁不锁空档、别人能不能插）与自测题
- `demo/bean-lifecycle` — 身份账本（注入方式 × 有没有切面 × 有没有环，`@PostConstruct` 里的 this 是谁、池里放的是谁）与自测题
- `demo/proxy-tx` — 事务判官（谁在调 × 注解写在哪 × 异常怎么处理，进方法时有没有事务、事务名是谁、表里留几行）与自测题


