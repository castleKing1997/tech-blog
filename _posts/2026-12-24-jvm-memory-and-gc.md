---
layout: default
title: 一个对象走完 JVM：落 Eden、过 Minor GC、晋升老年代，最后以四种 OOM 收场
description: 跟一个对象从 new 走到 Full GC，再走到四种异常，每一步给本机读数和 GC 日志原文，JDK 8 上原样可复现。
date: 2026-12-24
tags: [java, jvm, gc]
---

内存和回收是同一件事的两端：内存怎么划分，决定了对象落在哪个区域；什么时候回收、回收后搬去哪，又取决于它落在哪个区域。拆开看，两个现象都不好解释——一句 `OutOfMemoryError: Metaspace` 摆在面前，看不出是哪块内存撑不住；一行 `PSYoungGen` 摆在面前，看不出是哪个收集器打的。

这篇按一条线走：**跟一个对象从 `new` 开始**。看它分配在哪个区域、什么时候被判死、活下来之后去了哪、老年代撑不住时发生什么，最后看它怎么以一个 `OutOfMemoryError` 收场。

读数全部来自本机：Oracle JDK 1.8.0_171 / Windows，默认 Parallel 收集器，堆参数 `-Xmx64m -Xmn24m`（四种 OOM 各用各的参数）。代码在文末 `code/jvm-lab`，一个程序十一个模式，`javac` 加 `java` 就能复现。

先给全景，后面一节一节走：

| 阶段 | 在哪块内存 | 谁管大小 | 本机读数 |
|---|---|---|---|
| 0 开局 | 堆（按参数划分） | `-Xmx` `-Xmn` | Eden 18,432 / Survivor 3,072×2 / Old 40,960 KB |
| 1 `new` | 堆 · Eden | `-Xmx` | 8,192 KB 的数组全进 Eden，老年代一点没动 |
| 2 判死 | — | — | 互相引用的两个对象，`System.gc()` 后弱引用双双清空 |
| 3 第一次回收 | 堆 · 新生代 | `-Xmn` | Eden 满触发 Minor GC，四种收集器四种日志格式 |
| 4 活下来 | 堆 · Survivor → 老年代 | `-XX:SurvivorRatio` | 每轮活 3,072 KB，Survivor 里只有九百多 KB，直接晋升 |
| 5 老年代压不住 | 堆 · 老年代 | `-Xmx` | 30,772 KB 触发 `Full GC (Ergonomics)`，回落到 19,172 KB |
| 6 收不动 | 堆 / 栈 / 元空间 / 堆外 | 四个参数 | 28,672 KB / 3,993 层 / 4,673 类 / 32,768 KB |

---

## 第 0 步：先看这台 JVM 把堆切成了什么样

```
java -Xmx64m -Xmn24m -cp out JvmLab env
```

```
collectors reported by the JVM:
  PS Scavenge              count=0  time=0 ms
  PS MarkSweep             count=0  time=0 ms

  PS Eden Space          used=    1,843 KB  committed=   18,432 KB  max=   18,432 KB
  PS Survivor Space      used=        0 KB  committed=    3,072 KB  max=    3,072 KB
  PS Old Gen             used=        0 KB  committed=   40,960 KB  max=   40,960 KB
  [heap total]           used=    1,843 KB  committed=   62,464 KB  max=   62,464 KB
```

三个数字先说清：

- `18,432 + 3,072×2 + 40,960 = 65,536 KB = 64m`，就是 `-Xmx64m -Xmn24m` 切出来的样子。`PS Survivor Space` 这一行只报一块，另一块同大小，不在表里出现。
- `PS Scavenge` 和 `PS MarkSweep` 是 Parallel 收集器在 MXBean 里的两个名字，一个管新生代一个管老年代。**`PS` 前缀就是 Parallel Scavenge**，看到它就知道默认收集器没被换掉。
- 但 `[heap total]` 的 max 是 62,464 KB，比 64m 少了 3,072 KB——正好一块 Survivor。复制算法永远要留一块空的当复制目标，JVM 不把它算进可用容量。以后遇到「堆显示用了 95%，但 `-Xmx` 明明还有富余」，先想起这 3%。

---

## 第 1 步：五个运行时数据区，各自报什么错、谁管大小

JVM 启动时向操作系统申请到的是一整块地址空间，这些区域的名字是 HotSpot 自己划的。划分的依据只有三条：

1. **生命周期是否与线程一致**：线程私有的数据随方法返回、线程结束就失效，共享的数据要活到进程结束。两类混在一起，回收时只能按最长寿命整体处理。
2. **容量是否随业务增长**：堆随对象数量增长，方法区随类加载数量增长。混为一谈就说不清是哪一个超了。
3. **对象存活时间的长短**：新创建、很快失效的对象和熬过多轮回收的对象，适合的回收算法不同。

因此每个区域都要交代两件事：**撑不住时报什么错**，以及**哪个参数控制它的大小**。讲 JVM 内存结构，要交代的就是这张对应表：

| 区域 | 私有/共享 | 装什么 | 满了报什么 | 谁管 |
|---|---|---|---|---|
| 程序计数器 | 私有 | 当前执行到哪条字节码 | 不会 OOM | — |
| 虚拟机栈 | 私有 | 栈帧：局部变量表、操作数栈 | `StackOverflowError`（撞深度） | `-Xss` |
| 本地方法栈 | 私有 | native 方法的栈 | 同上；HotSpot 里和虚拟机栈合并 | `-Xss` |
| 堆 | 共享 | 对象实例，GC 主战场 | `Java heap space` | `-Xmx` |
| 方法区 / 元空间 | 共享 | 类元数据、常量、静态变量 | `Metaspace` | `-XX:MaxMetaspaceSize` |
| 直接内存 | 规范之外 | NIO / Netty 的堆外缓冲 | `Direct buffer memory` | `-XX:MaxDirectMemorySize` |

两个容易答错的地方：

- 程序计数器是**唯一不会 OOM** 的区域；栈撞的是深度上限，报的是 `StackOverflowError`，它和 `OutOfMemoryError` 是 `Error` 下面并列的两个类，不是父子。
- 「只有堆和方法区会 OOM」这句要说成「**最常见的是堆和元空间**」——栈理论上也能 OOM（申请不到栈内存），只是实现上通常先撞深度。

---

## 第 2 步：`new` 一个对象，它落在 Eden

区域分清楚了，看第一个动作。分配一个 8,192 KB 的数组，前后各拍一张内存池快照：

```
java -cp out JvmLab probe
```

```
=== before allocation ===
    PS Eden Space         HEAP           5,263 KB    131,584 KB  2,744,320 KB
    PS Survivor Space     HEAP               0 KB     21,504 KB     21,504 KB
    PS Old Gen            HEAP               0 KB    349,696 KB  5,574,656 KB

=== after 8,192 KB array, no GC yet ===
    PS Eden Space         HEAP          13,455 KB    131,584 KB  2,744,320 KB
    PS Survivor Space     HEAP               0 KB     21,504 KB     21,504 KB
    PS Old Gen            HEAP               0 KB    349,696 KB  5,574,656 KB

=== after nulling it and System.gc() ===
    PS Eden Space         HEAP           2,631 KB    131,584 KB  2,744,320 KB
    PS Survivor Space     HEAP               0 KB     21,504 KB     21,504 KB
    PS Old Gen            HEAP             742 KB    349,696 KB  5,574,656 KB
```

（这次没加堆参数，所以是默认堆，max 约 7 GB；表里只留了堆内三行。）

三段读三件事：

- `5,263 → 13,455`，正好多出 8,192，**全落在 Eden**，老年代一个字没动。默认 `-XX:PretenureSizeThreshold` 是 0（也就是关着），8 MB 也算普通对象，不会直接进老年代。
- `System.gc()` 之后 Eden 掉到 2,631，老年代反而多了 742 KB——那 742 KB 不是大数组，是另外一些活着的对象被搬过去的。**回收之后 used 掉回去了，但 committed 一直没动**（131,584 / 349,696 全程不变）：回收不等于把内存还给操作系统，这块内存还在 JVM 手里，等着下次分配。
- 同一个快照里的非堆三行，`-Xmx` 完全管不着：`Code Cache` 上限 245,760 KB、`Compressed Class Space` 上限 1,048,576 KB、`Metaspace` 上限显示 `n/a`（默认不设）。这就是为什么堆参数调到头，元空间照样会溢出。

---

## 第 3 步：怎么判死——不是引用计数

对象活着的时候没人问它死活，要回收了才问。判断依据是**可达性分析**：从 GC Roots 出发顺着引用链走，走不到的就是垃圾。

「为什么不用引用计数」这题最有力的答案是跑一遍：造两个对象互相引用，外部引用全部置空，如果用引用计数，它俩的计数都还是 1，永远收不掉。

```
java -Xmx64m -Xmn24m -cp out JvmLab cycle
```

```
=== before ===
    PS Eden Space         HEAP           1,474 KB     18,432 KB     18,432 KB
    PS Old Gen            HEAP               0 KB     40,960 KB     40,960 KB
  weak ref to a cleared = true
  weak ref to b cleared = true
=== after ===
    PS Eden Space         HEAP             368 KB     18,432 KB     18,432 KB
    PS Old Gen            HEAP             742 KB     40,960 KB     40,960 KB
```

两个弱引用都被清空了：**从 GC Roots 走不到，互相指着也照样判死**。

GC Roots 记四类就够：栈里的局部变量、静态属性、常量、JNI 引用（被同步锁持有的对象也算）。反过来推，`static Map<String, Object> CACHE` 里塞满对象就永远收不掉——它不是被谁引用了，是它自己够得着根。线上「老年代缓慢单边上涨」十有八九是这件事，跟调参无关。

---

## 第 4 步：怎么收——三种算法，三种怕

判死之后要腾出空间，三种做法各自怕一样东西：

| 算法 | 动作 | 怕什么 | 用在哪 |
|---|---|---|---|
| 标记-清除 | 标出活的，直接清掉死的 | 碎片：大对象可能没有连续空间 | CMS 的老年代 |
| 复制 | 把活的复制到另一半，整块清空 | 浪费：得留一半当备胎 | 新生代（分 Survivor） |
| 标记-整理 | 标出活的，往一端挪，清边界外 | 移动：要改所有引用，更慢 | 老年代 |

记的时候别记名字，记各自怕什么：**标记-清除怕碎片，复制怕浪费空间，标记-整理怕移动成本**。

三种算法回答的其实是同一个问题：把「活」的留下来之后，「空」出来的部分是什么形状。新生代里 98% 的对象第一次 GC 就死，要搬的本来就没几个，所以宁可留一块 Survivor 当备胎也用复制——搬得少，比一个个清理快得多。

---

## 第 5 步：Eden 满 → Minor GC，顺便学会看日志认收集器

Eden 满了就触发一次新生代回收。跑同一段代码——每轮分配 300 个 100 KB 的短命数组，合计 30,000 KB——只换收集器：

```
java -Xmx64m -Xmn24m -XX:+UseSerialGC        -Xloggc:logs/gc-serial.log   -XX:+PrintGCDetails -cp out JvmLab minor
java -Xmx64m -Xmn24m -XX:+UseParallelGC      -Xloggc:logs/gc-parallel.log -XX:+PrintGCDetails -cp out JvmLab minor
java -Xmx64m -Xmn24m -XX:+UseConcMarkSweepGC -Xloggc:logs/gc-cms.log      -XX:+PrintGCDetails -cp out JvmLab minor
java -Xmx64m -Xmn24m -XX:+UseG1GC            -Xloggc:logs/gc-g1.log       -XX:+PrintGCDetails -cp out JvmLab minor
```

四条日志原文（各自第一行）：

```
Serial   0.101: [GC (Allocation Failure) 0.102: [DefNew: 19686K->536K(22144K), 0.0012682 secs] 19686K->536K(63104K), 0.0018847 secs]
Parallel 0.087: [GC (Allocation Failure) [PSYoungGen: 18377K->872K(21504K)] 18377K->880K(62464K), 0.0010774 secs]
CMS      0.086: [GC (Allocation Failure) 0.086: [ParNew: 19686K->643K(22144K), 0.0010163 secs] 19686K->643K(63104K), 0.0012251 secs]
G1       0.096: [GC pause (G1 Evacuation Pause) (young), 0.0014617 secs]
```

**四个年轻代的名字全不一样**：`DefNew`（Serial）、`PSYoungGen`（Parallel）、`ParNew`（CMS 的年轻代）、`G1 Evacuation Pause`（G1）。线上拿到一段 GC 日志，第一眼就能认出跑的是哪个收集器，不用去翻启动参数。

同一段代码，四个额外发现：

- **触发原因是 `Allocation Failure`**：Eden 满了，不是堆满了。堆还有的是空间，这次回收只动新生代。
- **Serial 的 Eden 固定 19,712 KB**，四轮跑完一点不变；**Parallel 的 Eden 会长大**：18,432 → 19,968 → 21,504 KB。Parallel 按吞吐目标自适应新生代大小，同一份代码在它手下每次的 Eden 容量都可能不同。
- **CMS 启动时会自己追加两个参数**，日志头部的 `CommandLine flags` 里能看见：`-XX:MaxTenuringThreshold=6`（晋升年龄从 15 降到 6）和 `-XX:+UseParNewGC`。你只写了 `-XX:+UseConcMarkSweepGC` 一个，另外两个是它加的。
- Parallel 的老年代这几轮只涨了 8 → 16 → 24 KB：垃圾全死在新生代，**回收的效果在这里，不在后面。**

顺带补上「Minor GC 怎么知道老年代有没有指向新生代」这个必问题：老年代按 512 字节切成卡页，某张卡里有对象引用了新生代就把这张卡标脏（写屏障在每次引用赋值时顺手标），Minor GC 只扫新生代加脏卡，不扫整个老年代。**「Minor GC 完全不看老年代」是错的，它看的是脏卡。** 这一层 G1 做得更细，每个 Region 各存一份 RSet。

---

## 第 6 步：活下来的去哪——Survivor 装不下就提前晋升

改一下实验：每轮先留一个 3,072 KB 的活对象，再制造 20,000 KB 垃圾把 Eden 撑满，跑六轮。

```
java -Xmx64m -Xmn24m -cp out JvmLab promote
```

| 轮 | 活对象累计 | Eden used / max | Survivor used / max | Old used |
|---|---|---|---|---|
| 1 | 3,072 KB | 6,884 / 18,432 | 856 / 3,072 | 6,152 |
| 2 | 6,144 KB | 11,464 / 18,432 | 960 / 3,072 | 12,304 |
| 3 | 9,216 KB | 16,266 / 18,432 | 1,008 / 3,072 | 18,456 |
| 4 | 12,288 KB | 4,863 / 20,480 | 920 / 3,072 | 24,608 |
| 5 | 15,360 KB | 9,797 / 18,944 | 1,000 / 1,024 | 30,772 |
| 6 | 18,432 KB | 2,581 / 14,336 | 128 / 5,120 | 19,172 |

盯两列：

- **老年代一节一节往上涨**：6,152 → 12,304 → 18,456 → 24,608 → 30,772，每轮多出来的都接近 6,152 KB。而每轮真正的活对象只有 3,072 KB——也就是说每轮晋升的不止新加的那一个数组。
- **Survivor 里始终只有九百多 KB**，跟 3,072 KB 的活对象差一个数量级。它们根本没在 Survivor 里待过，是**直接晋升**进的老年代。更狠的是 Survivor 自己的 max 还在缩：3,072 → 1,024 → 5,120。上限越小，下一轮越装不下，越容易提前晋升，越容易把老年代顶满——这就是「过早晋升」，Full GC 最常见的来源。

第 6 轮开始前，老年代在 30,772 KB 时触发了一次整堆回收，之后回落到 19,172 KB（留下的基本就是 18,432 KB 活对象加残留）。同一份日志里的原文：

```
0.165: [Full GC (Ergonomics) [PSYoungGen: 64K->0K(23040K)] [ParOldGen: 37746K->19165K(40960K)] 37810K->19165K(64000K),
       [Metaspace: 3760K->3760K(1056768K)], 0.0048113 secs]
```

括号里是 **`Ergonomics`**，不是 `System.gc()`，也不是老年代真的满了（40,960 KB 只用到 37,746）。这是 Parallel 的自适应策略在判断「按这个晋升速度继续下去撑不住」，主动来一次整堆回收。**这种 Full GC 调 `-Xmx` 基本没用**，要治得从晋升量下手。

---

## 第 7 步：大对象抄近路，绕过 Eden

有些对象一出生就该进老年代——比如大数组，在 Eden 里进进出出纯属浪费复制成本。参数是 `-XX:PretenureSizeThreshold`：

```
java -Xmx64m -Xmn24m -XX:+UseSerialGC -XX:PretenureSizeThreshold=1m -cp out JvmLab bigobj
```

```
=== before ===
    Eden Space            HEAP           1,577 KB     19,712 KB     19,712 KB
    Survivor Space        HEAP               0 KB      2,432 KB      2,432 KB
    Tenured Gen           HEAP               0 KB     40,960 KB     40,960 KB

=== after one 2,048 KB array ===
    Eden Space            HEAP           1,971 KB     19,712 KB     19,712 KB
    Survivor Space        HEAP               0 KB      2,432 KB      2,432 KB
    Tenured Gen           HEAP           2,048 KB     40,960 KB     40,960 KB

=== after 3,000 KB of small arrays ===
    Eden Space            HEAP           4,872 KB     19,712 KB     19,712 KB
    Survivor Space        HEAP               0 KB      2,432 KB      2,432 KB
    Tenured Gen           HEAP           2,048 KB     40,960 KB     40,960 KB
```

阈值设成 1m（1,024 KB），2,048 KB 的数组**一步跨进 `Tenured Gen`**，Eden 只多了 394 KB（那是别的对象），随后 3,000 KB 的小数组老老实实全进 Eden。

这里有个坑：**`-XX:PretenureSizeThreshold` 只有 Serial 和 ParNew 认**，JDK 8 默认的 Parallel 根本不读它。所以「按文档设了 1 MB 阈值，大对象还是先进 Eden」是很常见的事故——先确认你换没换收集器。G1 里管大对象靠的不是这个参数，而是 Humongous Region：超过 Region 一半大小的对象直接进 Humongous 区。

---

## 第 8 步：老年代满 → Full GC，最贵的那一次

留 5 个 1,024 KB 的活对象，然后显式调一次 `System.gc()`：

```
java -Xmx64m -Xmn24m -cp out JvmLab full
```

```
=== before System.gc() ===
    PS Eden Space         HEAP           6,594 KB     18,432 KB     18,432 KB
    PS Old Gen            HEAP               0 KB     40,960 KB     40,960 KB

=== after System.gc() ===
    PS Eden Space         HEAP             368 KB     18,432 KB     18,432 KB
    PS Old Gen            HEAP           5,862 KB     40,960 KB     40,960 KB
```

5 个活对象在整堆回收时被挪进了老年代（5,120 KB + 742 KB 残留 = 5,862 KB），日志里会出现 `[Full GC (System.gc()) ...]`。线上没人手写 `System.gc()`，但下面这些都会走同一条路：

- **老年代放不下**：Minor GC 前预估晋升量大于老年代剩余连续空间，或者晋升时真的失败。
- **元空间不够**：JDK 8 的 Metaspace 满了会先试一次 Full GC 卸载没用的类，卸不掉才报 `Metaspace`。
- **有人显式要求**：`System.gc()`，以及 `jmap -histo:live`、`jmap -dump:live` 这类带 `live` 的工具。
- **收集器自己的失败模式**：CMS 的 `promotion failed` / `concurrent mode failure`，G1 的 `to-space exhausted`。

怎么减少，按性价比排，别倒着来：先查是不是漏了（老年代缓慢单边上涨 = 有对象被长期持有，调参治不了）→ 再减少晋升（新生代给大点，但 Survivor 别太小，否则回到第 6 步）→ 最后才是换收集器。

---

## 第 9 步：收不动了——四种 OOM 各报哪句话

到这里内存划分和回收流程都走完了，剩下的问题是：回收也腾不出空间的时候，JVM 给出的异常能告诉你多少信息。

| 异常信息 | 哪个区域 | 谁管 | 本机读数（各自的参数） |
|---|---|---|---|
| `java.lang.OutOfMemoryError: Java heap space` | 堆 | `-Xmx` | `-Xmx32m`，max 报 31,744 KB，持有到 **28,672 KB** 时抛 |
| `java.lang.StackOverflowError` | 虚拟机栈 | `-Xss` | `-Xss256k`，递归到 **第 3,993 层** 时崩 |
| `java.lang.OutOfMemoryError: Metaspace` | 元空间 | `-XX:MaxMetaspaceSize` | 32m 下定义到 **第 4,673 个类** 时抛 |
| `java.lang.OutOfMemoryError: Direct buffer memory` | 直接内存 | `-XX:MaxDirectMemorySize` | 堆 64m、堆外 32m，申请到 **32,768 KB** 时抛 |

跑出来长这样（各取关键几行）：

```
$ java -Xmx32m -cp out JvmLab oomheap
holding 25,600 KB / max 31,744 KB
[error] java.lang.OutOfMemoryError: Java heap space
[owner] heap, capped by -Xmx
[held ] 28,672 KB still reachable, GC cannot free it

$ java -Xss256k -cp out JvmLab oomstack
[error] java.lang.StackOverflowError
[owner] VM stack, capped per thread by -Xss
[depth] 3993

$ java -XX:MaxMetaspaceSize=32m -cp out JvmLab oommeta
class file used for repeated definition: 306 bytes
[error] java.lang.OutOfMemoryError: Metaspace
[owner] Metaspace, capped by -XX:MaxMetaspaceSize
[count] 4673 classes defined, each in its own ClassLoader

$ java -Xmx64m -XX:MaxDirectMemorySize=32m -cp out JvmLab oomdirect
direct memory held 32,768 KB
[error] java.lang.OutOfMemoryError: Direct buffer memory
[owner] direct memory, off-heap, capped by -XX:MaxDirectMemorySize (defaults to -Xmx)
[held ] 32,768 KB
```

四个数字记下来：**28,672 KB / 3,993 层 / 4,673 类 / 32,768 KB**。

三个必须说清的细节：

- **堆上限 `-Xmx32m`，报出来是 31,744 KB，持有到 28,672 KB 就抛了**。差的那几 MB 是第 0 步说的 Survivor 留白，加上「申请新数组时 Eden 已经放不下、而老年代也腾不出连续空间」。别拿 `-Xmx` 的数值去对账。
- **栈的层数跟你自己的栈帧大小有关**。这台机器 `-Xss256k` 是 3,993 层，换台机器、换个方法体，数字就变。所以「我机器上 256k 的栈大概四千层就崩」比背「递归太深会栈溢出」有用，但**别人报给你的层数不要照抄**。
- **元空间那个循环必须每轮换一个新的 `ClassLoader`**：同一个加载器里定义同名类会抛 `LinkageError`，不是 OOM。这个细节本身就是考点——类元数据跟着类加载器走，加载器活不了类才能被卸载，这也是元空间能从堆里搬出去的原因。

---

## 第 10 步：出现异常之后，现场怎么确认

认出是哪个区域只是第一步，线上还要看现场。`hold` 模式挂着不退出，另开一个窗口：

```
java -Xmx64m -Xmn24m -cp out JvmLab hold
pid = 26652, holding 20,480 KB

jstat -gcutil 26652 1000 3
  S0     S1     E      O      M     CCS    YGC     YGCT    FGC    FGCT     GCT
  0.00  91.41  27.14  35.02  55.70  56.46      1    0.003     0    0.000    0.003
```

`E` / `O` / `M` 都是**百分比**不是 KB：Eden 用了 27%，老年代 35%，元空间 55.7%。`YGC=1`、`FGC=0` 说明只发生过一次新生代回收，整堆回收一次都没来过——20 MB 活对象进去了，老年代还没被压满。线上判断「是不是快撑不住」，看的是 **`O` 一直贴着 100% 且 `FGC` 疯涨**，那才是堆要塌。

`jmap -histo:live` 看谁占得多（加 `:live` 会先做一次整堆回收，看的才是「活下来还这么多」）：

```
jmap -histo:live 26652
 num     #instances         #bytes  class name
----------------------------------------------
   1:            38       20997104  [B
   2:          3831         408512  [C
   3:          3492          83808  java.lang.String
```

第一行 `[B` 是 `byte[]`，38 个实例 20,997,104 字节 ≈ 20 MB——正是 `hold` 里那 20 个 1 MB 数组。**排查内存问题第一步永远是这张表的头几行**，不是去调 `-Xmx`。

---

## 把十一节串成一条时间线

一个对象从出生到把进程撑死：

1. `new` 分配，对象落在 **Eden**（大对象按 `PretenureSizeThreshold` 直接进老年代）
2. Eden 满 → 触发 **Minor GC**，日志里是 `Allocation Failure`；只扫新生代 + 脏卡
3. 活着的对象复制到 Survivor，年龄 +1；**Survivor 装不下就直接进老年代**（提前晋升）
4. 年龄到 `MaxTenuringThreshold`（默认 15，CMS 自动降到 6）也进老年代
5. 老年代压不住 → **Full GC**：整堆扫，可能是老年代放不下、元空间不够、有人显式要求，或收集器自己的自适应策略
6. 整堆回收也腾不出空间 → 抛出异常，按区域不同：堆、栈、元空间、堆外，各自由不同参数控制

压成三句：

- **每个区域记两件事**：撑不住时报什么错、哪个参数管它的大小。
- **Minor GC 扫新生代加脏卡**，不是完全不看老年代；它快是因为只扫脏卡（卡表 / 记忆集，写屏障标脏）。
- **先认出是哪个区域**：`Java heap space` 调 `-Xmx` 有用；`Metaspace`、`Direct buffer memory` 调 `-Xmx` 一点用没有。

---

## 配套代码

一个程序，在 `code/jvm-lab`，十一个模式，编译运行方式见那里的 README：

| 模式 | 跟的是哪一段 |
|---|---|
| `env` | 这台 JVM 的收集器是谁、新生代老年代各切多大 |
| `probe` | `new` 落在 Eden，非堆的三个区域与 `-Xmx` 无关，回收不等于还内存 |
| `cycle` | 互相引用的对象为什么照样能被回收 |
| `minor` | Eden 满触发 Minor GC，换四种收集器看四种日志格式 |
| `promote` | 活对象比 Survivor 大时的提前晋升，以及那一次 `Full GC (Ergonomics)` |
| `bigobj` | 大对象绕过 Eden，`PretenureSizeThreshold` 的适用范围 |
| `full` | `System.gc()` 触发整堆回收时活对象被挪进老年代 |
| `oomheap` / `oomstack` / `oommeta` / `oomdirect` | 四种 OOM 各跑一遍 |
| `hold` | 挂着不退出，供另一个窗口 `jstat` / `jmap` 观察 |

不想装 JDK 的话，[JVM 读牌器与自测题]({{ '/demo/jvm-board/' | relative_url }})在浏览器里就能用：粘一行 GC 日志或一句异常信息，它标出收集器、对应的区域和参数，后面附八道可以直接对答案的选择题。

**边界说明**：实测环境 Oracle JDK 1.8.0_171 / Windows，默认 Parallel 收集器。文中所有 KB 读数、日志原文都来自本机这一次运行；栈层数、Eden 自适应后的容量、元空间能装多少个类，都跟机器和方法体有关，换环境要重跑。JDK 9 之后 G1 成了默认，日志格式和默认参数都变了，第 5 步的四个日志名在那边只剩三个还能照原样看到。
