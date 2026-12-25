---
layout: default
title: 第 3 个任务为什么不加线程：一次 execute 走完线程池的四道判断
description: core=2、max=8、队列 3，连着提交 12 个堵住的任务，线程数到第 11 个才涨满；队列换成无界，max 从头到尾没被问过。一次 execute 的四行代码，配上本机读数。
date: 2026-12-25
tags: [java, concurrency, threadpool]
---

先做个实验，答案别急着看。

线程池四个参数定死：`corePoolSize = 2`、`maximumPoolSize = 8`、队列容量 3，拒绝策略用默认的。然后连着提交 12 个任务，每个任务都堵在一道门上不结束。

猜一下：线程数会在第几个任务时涨到 8？

本机的实测输出，`poolSize` 是提交完那一刻池子里的线程数，`queued` 是队里排着的：

```
no    poolSize  active   queued  largest verdict   ran by
#1    1         1        0       1       accepted  1@w-1
#2    2         2        0       2       accepted  2@w-2
#3    2         2        1       2       accepted  -
#4    2         2        2       2       accepted  -
#5    2         2        3       2       accepted  -
#6    3         3        3       3       accepted  6@w-3
#7    4         4        3       4       accepted  7@w-4
#8    5         5        3       5       accepted  8@w-5
#9    6         6        3       6       accepted  9@w-6
#10   7         7        3       7       accepted  10@w-7
#11   8         8        3       8       accepted  11@w-8
#12   8         8        3       8       REJECTED  -
```

答案是第 11 个。而且真正难看的是中间那段：第 3、4、5 个任务进来，两个线程明明都在忙，池子却一动不动，让人一个个排进队列，一直到队列塞满。

第 6 个任务才让 `poolSize` 跳到 3。加人的触发条件不是「忙」，是「队列放不下了」。

第二个实验，同一批 12 个任务，只把队列换掉，别的参数一个不动：

```
ArrayBlockingQueue(3)      accepted=11 rejected=1 poolSize=8 largest=8 queue=3
SynchronousQueue           accepted=8  rejected=4 poolSize=8 largest=8 queue=0
LinkedBlockingQueue()      accepted=12 rejected=0 poolSize=2 largest=2 queue=10
```

第三行的 `poolSize=2` 是全程最大值。`maximumPoolSize` 填了 8，一次都没用上——因为队列永远填不满，那道「扩到 max」的判断从来没被问到。

第三个实验小一点，但更怪。一个刚建好的池子，`ctl` 字段读出来是 `-536870912`，一个负数。调用 `shutdown()` 之后：

```
moment                         ctl            state       workers
just constructed               -536870912     RUNNING     0
2 tasks submitted              -536870910     RUNNING     2
after shutdown()               2              SHUTDOWN    2
after workers exit             1610612736     TERMINATED  0
```

同一个字段，从 `-536870910` 变成 `2`。一个负数突然变成正数 2。

这三件事是同一件事的三个面。所以这篇只跟一次 `execute()` 走完全程：`ctl` 那个 int 怎么装下两样东西 → 四道判断怎么依次过 → 队列的容量怎么决定哪道判断作数 → 拒绝策略怎么兜底 → 线程最后怎么退场。

先给框架：

1. **`ctl` 一个 int 装两个数**：高 3 位是运行状态，低 29 位是线程数，一次 CAS 就能原子地改它们。
2. **`execute()` 是四道判断依次过**：核心没满就加人 → 队列能放就排队 → 队列满了再扩到 max → 加不进也排不进才拒绝。
3. **队列的容量决定哪道判断生效**：无界队列让 max 永远不被问，`SynchronousQueue` 让排队这一步直接不存在。

读数全部来自本机：Oracle JDK 1.8.0_171 / Windows，机器是 12 个逻辑核。代码在文末 `code/threadpool-lab`，`javac` 加 `java` 就能复现。换台机器、换个 JDK，下面的数字都要重跑。

## 一、ctl：一个 int，两个数

打开 `java.util.concurrent.ThreadPoolExecutor`，第 382 行：

```java
private static final int COUNT_BITS = Integer.SIZE - 3;
private static final int CAPACITY   = (1 << COUNT_BITS) - 1;
```

`Integer.SIZE` 是 32，减 3 得 29。所以一个 int 被切成两段：高 3 位放状态，低 29 位放线程数。

拆的时候更直接，第 394 行：

```java
private static int workerCountOf(int c)  { return c & CAPACITY; }
private static int ctlOf(int rs, int wc) { return rs | wc; }
```

`workerCountOf` 就是按位与一个低 29 位全 1 的掩码，`ctlOf` 就是把两段拼起来。没有对象、没有锁，就一个 `volatile int`。

为什么要这么抠？因为「池子现在是什么状态」和「池子里有几个线程」这两件事必须一起变。分开存两个字段，你改完状态还没改线程数的那一刻，别的线程读到中间态，判断就全乱了。挤进一个 int，一次 CAS 同时改两个，不存在中间态。

状态有五个，值都在高 3 位：

```
RUNNING     -536870912   0xE0000000
SHUTDOWN             0   0x00000000
STOP         536870912   0x20000000
TIDYING     1073741824   0x40000000
TERMINATED  1610612736   0x60000000
```

注意 `RUNNING` 是 `-1 << 29`，高 3 位全 1。也就是最高位是 1——这是个负数。

**这就是上面那个负数变正数的原因。** 池子活着的时候，高 3 位全 1，整个 int 是个负数。`shutdown()` 只做一件事：把高 3 位换成 `0`。低 29 位那两个线程还在，没动，所以拼出来就是 `0 | 2 = 2`。

源码第 1393 行，`shutdown()` 的本体只有四行有用的：

```java
checkShutdownAccess();
advanceRunState(SHUTDOWN);
interruptIdleWorkers();
onShutdown();
```

第二行就是改那 3 位。第三行去叫醒闲着等任务的线程。任务队列一个字没碰——所以 `shutdown()` 之后，队列里排着的任务还会被执行完。

`shutdownNow()` 是另一回事，第 1424 行：

```java
advanceRunState(STOP);
interruptWorkers();
tasks = drainQueue();
```

状态直接跳到 `STOP`，中断所有线程，队列整个抽干，抽出来的任务作为返回值给你。刚才的表里，`shutdownNow()` 之后 `ctl` 是 `1610612736`、`workerCount` 是 0，就是走到了 `TERMINATED`。

一个 int 的位运算，把「状态机」「计数器」「原子性」三件事一起解决了。这是整个类的地基。

## 二、execute 的四行

`execute()` 在 1342 行。前 20 行是注释，讲的就是「三步」：核心没满加人、能排队就排队、排不进再加人、加不进就拒绝。

代码本体就这些：

```java
int c = ctl.get();
if (workerCountOf(c) < corePoolSize) {
    if (addWorker(command, true))
        return;
    c = ctl.get();
}
if (isRunning(c) && workQueue.offer(command)) {
    int recheck = ctl.get();
    if (! isRunning(recheck) && remove(command))
        reject(command);
    else if (workerCountOf(recheck) == 0)
        addWorker(null, false);
}
else if (!addWorker(command, false))
    reject(command);
```

对着上面那张表，一行一行读。

**第一道：`workerCountOf(c) < corePoolSize`。**

线程数还没到 2，就用 `addWorker(command, true)` 开一个新线程，把任务直接交给它，然后 `return`。表里 #1 和 #2 走的就是这条——任务根本没进队列，`queued` 是 0，`ran by` 直接是 `1@w-1`、`2@w-2`。

**第二道：`workQueue.offer(command)`。**

线程数够 2 了，往下走，试着把任务塞进队列。塞成功就往下再做一次复查（`recheck`），复查是为了挡两种情况：刚塞进去池子被 `shutdown` 了（那就把任务捞回来、拒绝），或者线程数不知什么时候掉到 0 了（那就补一个线程）。

表里 #3、#4、#5 走这条。`queued` 从 1 涨到 3，`poolSize` 一直是 2。

**问题来了：** 这两个线程明明都在忙，为什么不再开一个？因为代码的判断条件是「线程数 < corePoolSize」，不是「线程数 < 任务数」，也不是「有没有空闲线程」。忙不忙，`execute()` 压根不看。

第 3 个任务进来的那一刻，代码眼里唯一的事实是「已经有 2 个线程了，`corePoolSize` 也是 2」，条件不成立，往下走。往下只有一条路：队列。队列还有空，就排着。

**第三道：`else if (!addWorker(command, false))`。**

注意这是个 `else`——只有 `workQueue.offer()` 返回 `false`（队列满了）才会进来。这时候才试着加人，参数是 `false`。

表里 #6 就是这一刻：队列 3 个位置满了，第 6 个任务进不来，于是 `addWorker(command, false)` 开了一个新线程，`poolSize` 跳到 3，`ran by` 是 `6@w-3`。之后 #7 到 #11 一个接一个加人，一直到 8。

**第四道：`reject(command)`。**

`addWorker` 也失败，才拒绝。表里 #12，`poolSize` 已经是 8，队列还是满的 3，两个都到顶了，`AbortPolicy` 抛 `RejectedExecutionException`。

**数字对得上：** 2 个核心线程 + 3 个队列位置 + 6 个非核心线程 = 11 个任务能接住，第 12 个必被拒。`end: taskCount=11` 这行就是这个意思。

说白了，`maximumPoolSize` 在这条路径上不是「池子最多多大」的常驻容量，是**队列满了之后的应急扩张上限**。它平时是关着的。

<figure>
  <img src="{{ '/assets/img/threadpool-execute.svg' | relative_url }}" alt="一次 execute() 的四道判断，以及 12 个任务各自的去向">
  <figcaption>四道判断是串联的：前一道返回 false 才轮到后一道。右边 12 个方块就是本机那次提交的结果，#1 #2 绿、#3–#5 黄、#6–#11 蓝、#12 红。</figcaption>
</figure>

## 三、addWorker 的两个上限

为什么 `addWorker(command, true)` 加到 2 就停，`addWorker(command, false)` 能加到 8？看 901 行，`addWorker` 里有个 `core` 参数，一路带到这个判断：

```java
int wc = workerCountOf(c);
if (wc >= CAPACITY ||
    wc >= (core ? corePoolSize : maximumPoolSize))
    return false;
```

`core` 是 `true` 就比 `corePoolSize`，是 `false` 就比 `maximumPoolSize`。同一个方法，一个布尔参数换了天花板。

这也是为什么第 3 个任务不会走「加人」这条路——`execute()` 第一道判断用的是 `corePoolSize`，它已经满了；第二道判断直接把它送进队列，根本轮不到 `addWorker(command, false)`。

想让它在第 3 个任务时就加人，只有一个办法：让队列拒绝它。往下看。

## 四、同一个池，换一副队列

回到第二个实验。三个池子，`core=2`、`max=8` 完全一样，只有队列不同，喂同样 12 个堵住的任务：

| 队列 | 接住 | 拒掉 | poolSize | 队列里 |
|---|---|---|---|---|
| `ArrayBlockingQueue(3)` | 11 | 1 | 8 | 3 |
| `SynchronousQueue` | 8 | 4 | 8 | 0 |
| `LinkedBlockingQueue()` | 12 | 0 | 2 | 10 |

**第一行**是刚才那个池子：排 3 个，扩 6 个，拒 1 个。

**第二行** `SynchronousQueue` 容量是 0——`offer()` 只有在正好有线程伸手来接的那一瞬间才返回 `true`，否则永远返回 `false`。所以第二道判断对每个任务都失败，一律走第三道：加人。`poolSize` 从 2 一路涨到 8，然后 #9 到 #12 全被拒（`accepted=8 rejected=4`，队列里始终是 0）。

这就是 `Executors.newCachedThreadPool()` 的脾气：没有队列，来一个任务要么有人立刻接走，要么开新线程，要么拒绝。所以它对突发流量反应最快，也最容易把线程数顶到天上。

**第三行** `LinkedBlockingQueue()` 是默认容量的无界队列，`offer()` 永远返回 `true`。第二道判断次次成功，第三道判断一次都走不到。12 个任务全接住，队列里排了 10 个，`poolSize` 从头到尾就是 2，`largest` 也是 2。

**`maximumPoolSize = 8` 在这行是死代码。** 不是它没生效，是没有任何一条执行路径会走到它面前。

你可能要问：那 `newCachedThreadPool` 的 `max` 是 `Integer.MAX_VALUE`，不就是明摆着要炸吗？——它配的是 `SynchronousQueue`，所以线程数确实会跟着任务数涨。这个组合本来就是「能涨就涨」的设计，代价是线程数不可控。后面第六节会把三个工厂的真参数摊开。

同一个池子，只把队列换掉，同 12 个任务的分流就完全变了：

<figure>
  <img src="{{ '/assets/img/threadpool-queue.svg' | relative_url }}" alt="三种队列下同样 12 个任务的分流对比">
  <figcaption>三行的 core 和 max 完全相同，差别只在队列能不能对 offer 说「不」。C 行 12 个任务全排进队列，最大的线程数是 2。</figcaption>
</figure>

**顺带说一句**，队列选型比线程数选型更要紧。同样的 `core`、`max`，只换队列，线程数的行为能从「永远 2」跳到「一上来就 8」。反过来，你调 `max` 调半天没效果，八成就是队列是无界的，`max` 从来没被问过。

## 五、拒绝：四种策略，只有一种会反压

拒绝是最后一道。参数定死 `core=1`、`max=1`、队列容量 1，提交 3 个堵住的任务：第 1 个占住唯一的线程，第 2 个进队列，第 3 个必定落到拒绝处理器上。

四种策略跑一遍：

```
AbortPolicy (default)      3rd task -> threw RejectedExecutionException    0 ms   caller did: r-1
CallerRunsPolicy           3rd task -> no exception thrown              4009 ms   caller did: r-2,main,r-2
DiscardPolicy              3rd task -> no exception thrown                 0 ms   caller did: r-3
DiscardOldestPolicy        3rd task -> no exception thrown                 0 ms   caller did: r-4
```

`caller did` 这一列记的是「哪些线程真的跑过这个任务」。这是判断策略行为最直接的一列。

**`AbortPolicy`（默认）**：抛 `RejectedExecutionException`，0 毫秒返回。跑过任务的只有 `r-1`——那个占位的线程。第 3 个任务谁都没跑。

**`CallerRunsPolicy`**：不抛异常，但花了 **4009 毫秒**。这一列写着 `r-2,main,r-2`——**`main` 出现在里面**。意思是主线程自己把这个被拒的任务跑完了。任务里的等待是 4 秒，所以 `execute()` 卡了 4 秒才返回。

这是四种里唯一天然带反压的：池子满了，提交方自己变慢。做限流的时候，`CallerRunsPolicy` 比一个静默丢弃的策略安全得多。

写这个实验的时候踩了个坑，顺手记一下。第一版任务里写的是 `gate.await()`，没超时。`CallerRunsPolicy` 把任务退回主线程执行，主线程于是卡在等「自己放行」上——自己等自己，直接死锁。改成 `await(4000, MILLISECONDS)` 才跑出来。**用 `CallerRunsPolicy`，任务里就不能有「只有主线程能放行」的等待。**

**`DiscardPolicy`**：什么都不做，静默丢掉。不抛异常、不打日志、任务凭空消失。0 毫秒。线上出问题最难查的就是这个——提交方以为成功了。

**`DiscardOldestPolicy`**：把队列里最老的那个踢掉，把新的塞进去。同样 0 毫秒、不抛异常。它换来的是「新的任务能跑」，代价是「旧的任务没了，而且你也不知道」。

四个策略，只有第一个会把失败告诉你，只有第二个会让提交方变慢，另外两个都是静默的。选策略其实是在选「出问题时你要哪一种代价」。

## 六、Executors 三个工厂的真参数

`Executors` 那几个静态方法名字很直白，但它们传给构造器的参数不一定是你想的：

```
newFixedThreadPool(2)      core=2  max=2            keepAlive=0   queue=LinkedBlockingQueue  cap=unbounded
newSingleThreadExecutor()  core=1  max=1            keepAlive=0   queue=LinkedBlockingQueue  cap=unbounded
newCachedThreadPool()      core=0  max=2147483647   keepAlive=60  queue=SynchronousQueue     cap=0
```

（`newSingleThreadExecutor()` 返回的是包了一层的 `FinalizableDelegatedExecutorService`，这几个数是反射扒掉外壳之后读的。）

**`newFixedThreadPool(2)` 的 `max` 也是 2，不是「不限制」。** 名字叫 fixed，就是 core 和 max 一起钉死。

它的队列是无界的。所以拿它跑那 12 个堵住的任务：

```
accepted=12 poolSize=2 largest=2 queueSize=10 (queue type=LinkedBlockingQueue)
```

12 个全接住，线程数 2，10 个在队列里躺着。这跟第三节那张表的第三行是同一件事——`max=2` 在这里反而无所谓，因为队列不会满，第三道判断压根走不到。

**真正的风险在这儿：** 无界队列 + 任务堆积 = 队列吃内存。`newFixedThreadPool` 不会拒绝你，它会让你的任务一直排队，直到堆被撑爆。线上的表现往往不是 `RejectedExecutionException`，是 `OutOfMemoryError`。所以生产上更常见的做法是自己 `new ThreadPoolExecutor(...)`，给队列一个明确的容量。

**`newCachedThreadPool()` 的 `core=0`、`max=2147483647`。** 没有常驻线程，来任务就开线程，闲 60 秒回收。队列是 `SynchronousQueue`，容量 0。这个组合的逻辑是一致的：既然队列不能存，那就只能加线程。便宜是便宜（空闲时线程数为 0），风险是线程数没有上限。

## 七、线程怎么退场

线程开出去，得能收回来。回到 `steps` 那张表的最后两行：

```
after release: poolSize=2 completed=11
after shutdown: terminated=true
```

任务一放行，`completed=11`，然后 `poolSize` 从 8 掉回 2。掉的这 6 个正是第三节扩出来的非核心线程，它们闲了 2 秒（构造时 `keepAliveTime=2`）就走了。核心那 2 个没走，一直留着等下一个任务。

判断在 1046 行的 `getTask()`：

```java
boolean timed = allowCoreThreadTimeOut || wc > corePoolSize;
```

`timed` 为 `true`，线程取任务就用 `poll(keepAliveTime)`——等超时就放弃、退出；为 `false`，就用 `take()`——死等，等到天荒地老。

```java
Runnable r = timed ?
    workQueue.poll(keepAliveTime, TimeUnit.NANOSECONDS) :
    workQueue.take();
```

`wc > corePoolSize` 就是「这个线程是非核心的那部分」。所以默认配置下，非核心线程是带超时的临时工，核心线程是终身的。

`allowCoreThreadTimeOut` 那个开关就是给你改这个的：打开它，核心线程也变成临时工，`timed` 恒为 `true`，池子闲下来能缩到 0。代价是每次有任务来都得重新开线程。

这里有个容易忽略的细节：`timed` 是每个线程在自己循环里算的，不是池子级别的配置。同一个池子里，8 个线程可能在算两种不同的 `timed` 值——核心那两个算 `false`，其余 6 个算 `true`。所以一次放行之后，恰好掉到 2，不会掉到 0。

## 时间线

把一次 `execute()` 从头到尾编号：

1. 读 `ctl`，拆出 `workerCount`（394 行）。
2. `workerCount < corePoolSize`？是的话 `addWorker(command, true)`，任务直接交给新线程，返回（1366–1370 行）。
3. 否的话试着 `workQueue.offer(command)`（1371 行）。
4. `offer` 成功，复查一遍状态和线程数，必要时回滚任务或补一个线程（1372–1376 行）。
5. `offer` 失败，`addWorker(command, false)`，天花板换成 `maximumPoolSize`（1378 行、916–918 行）。
6. `addWorker` 也失败，交给拒绝处理器（1379 行）。
7. 线程跑完手头的任务，进 `runWorker` 的循环，回 `getTask()` 取下一个（1127 行、1046 行）。
8. 非核心线程在 `poll(keepAliveTime)` 上超时，减掉计数、退出（1062–1074 行）。
9. 所有线程退出、队列空了，状态推到 `TERMINATED`（1610612736）。

**三句话收尾：**

1. **线程池不按「忙不忙」加人，按「队列满没满」加人。** 核心满了先进队列，队列满了才动 `max`。
2. **`max` 的生死掌握在队列手里。** 队列无界，`max` 永远不被问到；队列容量 0（`SynchronousQueue`），`max` 每个任务都被问到。
3. **`ctl` 一个 int 同时管状态和线程数，是为了消灭中间态。** 一次 CAS 改两样，读的人永远看不到「状态变了但线程数没变」。

## 配套代码

| 文件 | 看什么 |
|---|---|
| `ThreadPoolLab.java` → `steps` | 一次 execute 的四道判断，逐个任务打印 poolSize / 队列 / 谁在跑 |
| `ThreadPoolLab.java` → `queues` | 同 12 个任务，三种队列，线程数从 2 到 8 到 2 |
| `ThreadPoolLab.java` → `ctl` | 一个 int 拆两段，五种状态的数值，shutdown 前后的跳变 |
| `ThreadPoolLab.java` → `reject` | 四种拒绝策略，`caller did` 一列看主线程有没有被拖下水 |
| `ThreadPoolLab.java` → `builtin` | 三个工厂方法的真参数，固定池无界队列下的实际行为 |

不想开 JDK 的话，[线程池演算器与自测题]({{ '/demo/threadpool/' | relative_url }})在浏览器里就能把一批任务塞进池子，看它们各自是进线程、进队列、扩容还是被拒，附五道可以直接对答案的选择题。

```bash
javac -encoding UTF-8 -d . ThreadPoolLab.java
java -cp . ThreadPoolLab steps
java -cp . ThreadPoolLab queues
java -cp . ThreadPoolLab ctl
java -cp . ThreadPoolLab reject
java -cp . ThreadPoolLab builtin
```

## 边界说明

- 读数来自 JDK 1.8.0_171，12 个逻辑核，Windows。`ThreadPoolExecutor` 的构造逻辑在 JDK 9 之后基本没变，但 `ctl` 从 `AtomicInteger` 变成了 `int`，反射读它的写法要改。
- `poolSize`、`queued` 这些快照都带 45–60 毫秒的落定等待，是「提交后稳定下来」的读数，不是提交那一瞬间的读数。真实并发下这些数字会跳。
- `CallerRunsPolicy` 那个 4009 毫秒，就是任务里 `await(4000, MILLISECONDS)` 的时间。它证明主线程确实自己跑了任务，不是「大概会」。
- 队列容量为 0 的 `SynchronousQueue`，`offer()` 会不会成功取决于那一刻有没有线程正好在 `poll`。实测 `accepted=8 rejected=4` 是这台机器上的时序结果，换负载会变。
- 五种状态的数值是算出来的（`ctlOf` 拼出来的常量），和反射读到的实例值对得上，两者不是一回事。
