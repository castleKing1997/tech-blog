---
layout: default
title: JVM 内存和垃圾回收，一条线讲完：从 new 一个对象，到四种 OOM
description: 别背五块区域，也别背算法名字。跟一个对象跑一遍，每一步都有本机读数和 GC 日志原文，JDK 8 上照着敲就能复现。
date: 2026-12-24
tags: [java, jvm, gc]
---

先问你一个问题。

线上报了一句 `OutOfMemoryError: Metaspace`，你的第一反应是不是 `-Xmx`？

如果是，那它救不了你。调到 8g 也没用，因为 Metaspace 压根不在堆里。

这种题背概念是背不出来的。类似的坑还有一堆：

- GC 日志里写着 `PSYoungGen`，另一个项目里写着 `DefNew`，这俩到底谁是谁？
- 你明明写了 `-Xmx64m`，为什么运行起来 max 只有 62,464 KB？少的那一块 Survivor 去哪了？
- 老年代还差三千多 KB 才满，怎么就突然来了一次 Full GC？

这些问题只有一个解法：**看现场**。

所以这篇不铺概念，就干一件事——跟一个对象走完它的一生。它怎么出生、落在哪、什么时候被判死、活下来之后去哪、最后怎么把进程搞崩。每一步我都在自己机器上跑了一遍，读数原样贴出来，你照着敲能复现。

先给框架，后面一条条填：

1. **内存按三个问题切开**，每块区域固定对应一种报错、一个参数。
2. **对象都从 Eden 出生**，活过几轮回收之后进老年代；装不下 Survivor 就直接跳过去。
3. **回收也腾不出空间，就抛 OOM**，抛哪句话取决于它是哪个区域先撑不住。

就这三条。下面开始。

---

## 第 0 步：先摸清这台 JVM 的底细

不摸清楚底细，后面所有读数你都对不上账。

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

盯三个地方。

**第一，收集器是谁。** `PS Scavenge` 和 `PS MarkSweep`，一个管年轻代一个管老年代，`PS` 就是 Parallel Scavenge 的缩写。JDK 8 默认就是它。

**第二，堆怎么切的。** `18,432 + 3,072×2 + 40,960 = 65,536 KB`，正好 64m。注意 `PS Survivor Space` 这一行只报了一块 Survivor，另一块同大小，表里不显示。

**第三，最坑的那个数。** max 写的是 62,464 KB，比 64m 整整少了 3,072 KB——刚好一块 Survivor。

为什么？因为复制算法永远要留一块空的 Survivor 当复制目标，这块内存 JVM 不算进你的可用容量。

记住这个数。以后你看到「堆才用了 95%，怎么就要 OOM 了」，先想起少掉的那一块 Survivor。

---

## 第 1 步：内存到底是怎么切开的

这个概念通常是这样引入的：程序计数器、虚拟机栈、本地方法栈、堆、方法区，五个名字列一遍。

列完你大概还是不知道，为什么要这么切。

答案藏在三个问题里。

**第一个问题：这块数据是跟着线程走，还是所有线程共用一份？**

跟着线程走的数据，方法一返回、线程一结束就没用了，比如栈帧里的局部变量。共用的数据得活到进程结束，比如类元数据。

这两类混在一起，回收时只能按寿命最长的那个整体处理，效率低得离谱。

**第二个问题：它的容量是随业务量涨，还是随类的数量涨？**

堆随对象数量涨——一次请求、一个缓存、一批查询结果，都堆在里面。

方法区随类加载数量涨——正常业务就几千个类，很稳定，但动态代理、热部署、脚本引擎能让类数量失控。

这两件事混在一起，出事了你说不清是谁超的。

**第三个问题：里面的对象是朝生夕死，还是能熬很久？**

新对象多数活不过第一次回收，熬过几轮的很少。这两种东西适合的回收算法完全不同，所以堆内部还得再切一刀。

三个问题问完，这张表就自己出来了：

| 区域 | 私有/共享 | 装什么 | 满了报什么 | 谁管 |
|---|---|---|---|---|
| 程序计数器 | 私有 | 当前执行到哪条字节码 | 不会 OOM | — |
| 虚拟机栈 | 私有 | 栈帧：局部变量表、操作数栈 | `StackOverflowError` | `-Xss` |
| 本地方法栈 | 私有 | native 方法的栈 | 同上；HotSpot 里和虚拟机栈合并 | `-Xss` |
| 堆 | 共享 | 对象实例 | `Java heap space` | `-Xmx` |
| 方法区 / 元空间 | 共享 | 类元数据、常量、静态变量 | `Metaspace` | `-XX:MaxMetaspaceSize` |
| 直接内存 | 规范之外 | NIO / Netty 的堆外缓冲 | `Direct buffer memory` | `-XX:MaxDirectMemorySize` |

<figure>
  <img src="{{ '/assets/img/jvm-memory-areas.svg' | relative_url }}" alt="JVM 五个运行时数据区：左边每个线程一份，右边全进程共用，并标注各自的报错与参数">
  <figcaption>左边三块跟着线程走，右边三块全进程共用；红色小字是这块满了会报什么错。</figcaption>
</figure>

这张表每一行都要记两样东西：**满了报什么错**、**谁管它的大小**。

这两样对上，报错信息在你眼里就不是噪音了，是一句话告诉你「我这儿满了，去调这个参数」。

有两个地方特别容易错。

程序计数器是唯一不会 OOM 的区域。它只记「当前执行到哪条字节码」，一个线程一条，没有装满这回事。

栈撑不住的时候，报的是 `StackOverflowError`，不是 `OutOfMemoryError`。这俩是 `Error` 下面并列的两个类，不是父子关系。所以「栈溢出」和「内存溢出」别混着说。

---

## 第 2 步：new 一个对象，它落在哪

区域分清楚了，看第一个动作。

```
java -cp out JvmLab probe
```

```
=== before allocation ===
    PS Eden Space         HEAP           5,263 KB    131,584 KB  2,744,320 KB
    PS Old Gen            HEAP               0 KB    349,696 KB  5,574,656 KB

=== after 8,192 KB array, no GC yet ===
    PS Eden Space         HEAP          13,455 KB    131,584 KB  2,744,320 KB
    PS Old Gen            HEAP               0 KB    349,696 KB  5,574,656 KB

=== after nulling it and System.gc() ===
    PS Eden Space         HEAP           2,631 KB    131,584 KB  2,744,320 KB
    PS Old Gen            HEAP             742 KB    349,696 KB  5,574,656 KB
```

（这次特意没加堆参数，用的是默认堆，max 约 7 GB。表里只留了 Eden 和老年代两行。）

分配一个 8 MB 的数组，Eden 从 `5,263` 涨到 `13,455`，正好多 8,192。老年代一动不动。

你可能要问：8 MB 也不算小了，不该直接扔进老年代吗？

不会。控制这个的参数是 `-XX:PretenureSizeThreshold`，默认值是 0，也就是关着。阈值关着的时候，8 MB 跟 8 字节待遇一样，都得从 Eden 走。

再看第三段。

`System.gc()` 之后 Eden 掉回 2,631，老年代反而多了 742 KB。这 742 KB 不是刚才那个大数组，大数组已经回收掉了，是老年代本来就有的一些常驻对象。

真正值得记住的是另外两个数：**used 掉回去了，committed 一点没动**——`131,584` 和 `349,696` 全程没变。

说白了，回收只是把内存空出来，没打算还给操作系统。这块内存还在 JVM 手里，等着下次分配。

所以你看到「GC 之后 RSS 没降，内存还是那么高」，很正常。

---

## 第 3 步：JVM 怎么知道一个对象该死

回收的第一步不是回收，是判断谁该死。

JVM 用的是**可达性分析**：从 GC Roots 出发，顺着引用链能不能走到这个对象。走得到就是活的，走不到就是垃圾。

那为什么不用引用计数？这个答案到处都有：解决不了循环引用。

但光背结论没意思，跑一遍更清楚。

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

造两个对象互相引用，外部引用全部置空，再 `System.gc()`。

如果用引用计数，它俩的计数都还是 1，一个都收不掉。

实际结果：两个弱引用全被清空了。

**从 GC Roots 走不到，互相指着也照样死。**

GC Roots 记四类就够：栈里的局部变量、静态属性、常量、JNI 引用（被同步锁持有的对象也算）。

这条反过来推，就是线上最常见的内存泄漏：

```java
static Map<String, Object> CACHE = new HashMap<>();
```

往里面塞满对象，它就永远收不掉——不是因为谁引用了它，是它自己够得着根。

老年代使用率缓慢单边上涨，十有八九是这件事。调参治不了，只能去查代码。

---

## 第 4 步：怎么收，三种算法各自怕什么

判死之后要腾地方，三种做法。

别记名字，记它们各自怕什么，这样才不会记混：

| 算法 | 动作 | 怕什么 | 用在哪 |
|---|---|---|---|
| 标记-清除 | 标出活的，直接清掉死的 | 碎片：大对象可能找不到连续空间 | CMS 的老年代 |
| 复制 | 把活的复制到另一半，整块清空 | 浪费：得留一半当备胎 | 年轻代 |
| 标记-整理 | 标出活的，往一端挪，清掉边界外 | 移动：要改所有引用，更慢 | 老年代 |

**标记-清除怕碎片，复制怕浪费空间，标记-整理怕移动成本。**

三种算法其实在回答同一个问题：把活的挑出来之后，剩下的空位是什么形状。

年轻代选复制，理由很实在：里面 98% 的对象第一次回收就死了，要搬的本来就没几个。宁可留一块 Survivor 当备胎，也比一个个清理划算。

老年代反过来，里面全是熬过来的老家伙，存活率高。复制它们，成本高得离谱，所以就地整理。

到这里逻辑就顺了：不是「随便选一个算法」，是**按存活率选算法**，所以堆必须先按寿命切开。

---

## 第 5 步：Eden 满了会发生什么

Eden 满了，触发一次年轻代回收。同一段代码，只换收集器：

```
java -Xmx64m -Xmn24m -XX:+UseSerialGC        -Xloggc:logs/gc-serial.log   -XX:+PrintGCDetails -cp out JvmLab minor
java -Xmx64m -Xmn24m -XX:+UseParallelGC      -Xloggc:logs/gc-parallel.log -XX:+PrintGCDetails -cp out JvmLab minor
java -Xmx64m -Xmn24m -XX:+UseConcMarkSweepGC -Xloggc:logs/gc-cms.log      -XX:+PrintGCDetails -cp out JvmLab minor
java -Xmx64m -Xmn24m -XX:+UseG1GC            -Xloggc:logs/gc-g1.log       -XX:+PrintGCDetails -cp out JvmLab minor
```

四条日志的第一行，原文照抄：

```
Serial   0.101: [GC (Allocation Failure) 0.102: [DefNew: 19686K->536K(22144K), 0.0012682 secs] 19686K->536K(63104K), 0.0018847 secs]
Parallel 0.087: [GC (Allocation Failure) [PSYoungGen: 18377K->872K(21504K)] 18377K->880K(62464K), 0.0010774 secs]
CMS      0.086: [GC (Allocation Failure) 0.086: [ParNew: 19686K->643K(22144K), 0.0010163 secs] 19686K->643K(63104K), 0.0012251 secs]
G1       0.096: [GC pause (G1 Evacuation Pause) (young), 0.0014617 secs]
```

看到了吗？**四个收集器，年轻代的名字全都不一样。**

`DefNew` 是 Serial，`PSYoungGen` 是 Parallel，`ParNew` 是 CMS 的年轻代，`G1 Evacuation Pause` 是 G1。

说白了，日志里年轻代的名字就是收集器的签名。拿到一段 GC 日志，第一眼就能认出跑的是谁，不用去翻启动参数。

同一段代码还暴露出四件事：

**第一，触发原因是 `Allocation Failure`。** 不是堆满了，是 Eden 满了。堆还有富余，这次回收只动年轻代。

**第二，Serial 的 Eden 是固定的**，一直是 19,712 KB，四轮跑完一点没变。

**Parallel 的 Eden 会长大**：18,432 → 19,968 → 21,504 KB。它会按吞吐目标自己调年轻代大小，所以同一份代码，每次跑出来的容量都可能不一样。做对比实验的时候，这一点很要命。

**第三，CMS 会偷偷帮你加参数。** 你只写了 `-XX:+UseConcMarkSweepGC` 一个，日志头部的 `CommandLine flags` 里却多了两个：`-XX:MaxTenuringThreshold=6`（晋升年龄从 15 降到 6）和 `-XX:+UseParNewGC`。

**第四，老年代几乎没动**，这几轮只涨了 8 → 16 → 24 KB。垃圾全死在年轻代。

顺带说个常被问到的点：Minor GC 只扫年轻代，那它怎么知道老年代有没有对象指向年轻代？

笨办法是把老年代整个扫一遍，那分代就白分了。

实际做法是：老年代按 512 字节切成卡页，某张卡里的对象引用了年轻代，就把这张卡标脏（写屏障在每次引用赋值时顺手标）。Minor GC 只扫年轻代加脏卡。

**所以「Minor GC 完全不看老年代」是错的，它看脏卡。** G1 做得更细，每个 Region 各存一份 RSet。

---

## 第 6 步：活下来的对象去哪

这一节是全文最值钱的，慢慢看。

改一下实验：每轮先留一个 3,072 KB 的活对象，再制造 20,000 KB 垃圾把 Eden 撑满，跑六轮。

```
java -Xmx64m -Xmn24m -cp out JvmLab promote
```

| 轮 | 活对象累计 | Eden used / max | Survivor used / max | Old used |
|---|---|---|---|---|
| 1 | 3,072 KB | 6,884 / 18,432 | 872 / 3,072 | 6,152 |
| 2 | 6,144 KB | 11,464 / 18,432 | 1,064 / 3,072 | 12,304 |
| 3 | 9,216 KB | 16,266 / 18,432 | 936 / 3,072 | 18,456 |
| 4 | 12,288 KB | 4,863 / 19,968 | 960 / 3,072 | 24,608 |
| 5 | 15,360 KB | 9,627 / 21,504 | 1,080 / 1,536 | 30,760 |
| 6 | 18,432 KB | 11,428 / 21,504 | 0 / 1,536 | 19,164 |

按课本的说法，活下来的对象应该先进 Survivor，熬够年龄（默认 15）才进老年代。

看数据，两处对不上。

**第一处，Survivor 那一列：872、1,064、936、960、1,080。**

活对象已经是 3,072 的整数倍，Survivor 里却始终只有九百多 KB，差一个数量级。

这些对象根本没在 Survivor 里待过，是**直接晋升**进老年代的。

**第二处，老年代涨得太快：6,152 → 12,304 → 18,456 → 24,608 → 30,760。**

每轮活对象只多 3,072 KB，老年代却每轮涨 6,152 KB，整整两倍。

光看内存池读数，你只能看出「涨得快」。想知道怎么回事，得看 GC 日志：

```
0.180: [GC (Allocation Failure) [PSYoungGen: 18348K->872K(21504K)] 18348K->7024K(62464K), 0.0022195 secs]
0.231: [GC (Allocation Failure) [PSYoungGen: 19230K->1064K(21504K)] 25382K->13368K(62464K), 0.0019903 secs]
```

第一次回收，整堆从 18,348 掉到 7,024，年轻代那一份是 872。老年代那 6,152 就是 `7,024 − 872`。

一个 3,072 KB 的数组，一次回收往老年代塞了 6,152 KB。

第二次同样：回收前老年代是 `25,382 − 19,230 = 6,152`，回收后变成 `13,368 − 1,064 = 12,304`，又多了 6,152。

**所以「活对象总量小于老年代就够用」这个估算靠不住**，实际晋升量可能是活对象的两倍。

<figure>
  <img src="{{ '/assets/img/jvm-promote-level.svg' | relative_url }}" alt="六轮实验里老年代已用量与活对象总量的对比折线：老年代每轮涨 6,152 KB，一直是活对象的两倍，第六轮 Full GC 后回落到 19,164 KB">
  <figcaption>红线和灰线一直平行：老年代水位约等于活对象的两倍，直到第六轮那次整堆回收才被压回真实的存活量。</figcaption>
</figure>

至于 Survivor 为什么装不住，看它自己的 max：3,072 → 1,536，一路在缩。

上限越小，下一轮越装不住；越装不住，越容易直接晋升；老年代顶得越快。

恶性循环。这就是「过早晋升」。

<figure>
  <img src="{{ '/assets/img/jvm-promotion.svg' | relative_url }}" alt="对象晋升路径：Eden 经 Minor GC 进 Survivor，年龄到 15 或 Survivor 装不下时进老年代，压不住触发 Full GC">
  <figcaption>实线是走 Survivor 的正路，虚线是装不下时绕过去的近路，两条都通向老年代。</figcaption>
</figure>

然后是这一节的高潮。第 6 轮里，老年代到 37,802 KB 的时候，来了一次整堆回收：

```
0.258: [Full GC (Ergonomics) [PSYoungGen: 32K->0K(23040K)] [ParOldGen: 37802K->19164K(40960K)] 37834K->19164K(64000K),
       [Metaspace: 3754K->3754K(1056768K)], 0.0044768 secs]
```

注意括号里那个词：**`Ergonomics`**。

不是 `System.gc()`，没人喊它。也不是「放不下」逼出来的——真放不下，会在 minor GC 里先失败。

这是 Parallel 的自适应策略自己算的：按这个晋升速度继续，撑不住，不如现在就整堆收一次。

这一收还暴露了另一件事：老年代从 37,802 KB 掉到 19,164 KB，一半是没人引用的。

**晋升过去的东西，不都是活对象。**

**这种 Full GC，调 `-Xmx` 治不好。** 它不是在嫌空间小，是在嫌你晋升得太快。要治，从减少晋升量下手。

顺带一句：表里是这一次的数字。同一份代码前一次跑出来是 Eden max 18,944、Survivor max 1,024、老年代 30,772，全都不一样。

Parallel 会自己调这些值，所以这种实验要一次跑完、一次性记，别把两次的读数混着对账。

---

## 第 7 步：大对象走的后门

有些对象天生就不该在 Eden 里进进出出，比如大数组。复制来复制去，纯属浪费。

对应的参数是 `-XX:PretenureSizeThreshold`：

```
java -Xmx64m -Xmn24m -XX:+UseSerialGC -XX:PretenureSizeThreshold=1m -cp out JvmLab bigobj
```

```
=== before ===
    Eden Space            HEAP           1,577 KB     19,712 KB     19,712 KB
    Tenured Gen           HEAP               0 KB     40,960 KB     40,960 KB

=== after one 2,048 KB array ===
    Eden Space            HEAP           1,971 KB     19,712 KB     19,712 KB
    Tenured Gen           HEAP           2,048 KB     40,960 KB     40,960 KB

=== after 3,000 KB of small arrays ===
    Eden Space            HEAP           4,872 KB     19,712 KB     19,712 KB
    Tenured Gen           HEAP           2,048 KB     40,960 KB     40,960 KB
```

阈值设成 1m（1,024 KB），那个 2,048 KB 的数组一步跨进 `Tenured Gen`，Eden 只多了 394 KB——那还是别的对象占的。

后面 3,000 KB 的小数组，老老实实全进 Eden。

这里有个大坑：**`-XX:PretenureSizeThreshold` 只有 Serial 和 ParNew 认。**

JDK 8 默认的 Parallel 根本不读这个参数。

所以「我按文档设了 1 MB 阈值，大对象怎么还是先进 Eden」——先确认你换没换收集器，别怀疑人生。

G1 里管大对象靠的也不是这个参数，是 Humongous Region：超过 Region 一半大小的对象，直接扔进 Humongous 区。

---

## 第 8 步：Full GC，最贵的那一次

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

5 个活对象被整堆回收挪进了老年代：5,120 KB 加 742 KB 残留，正好 5,862 KB。日志里会出现 `[Full GC (System.gc()) ...]`。

线上当然没人手写 `System.gc()`。但下面这些都会走同一条路：

- **老年代放不下**：年轻代回收前预估的晋升量，超过老年代剩余连续空间，或者晋升时真的失败了。
- **元空间不够**：Metaspace 满了会先试一次 Full GC 卸载没用的类，卸不掉才报 `Metaspace`。
- **有人显式要求**：`System.gc()`，还有 `jmap -histo:live`、`jmap -dump:live` 这类带 `live` 的工具。
- **收集器自己的失败模式**：CMS 的 `promotion failed`、`concurrent mode failure`，G1 的 `to-space exhausted`。

至于怎么减少 Full GC，顺序别搞反：

先查有没有漏——老年代缓慢单边上涨就是有对象被长期持有，调参治不了。

再减少晋升——年轻代给大一点，但 Survivor 不能太小，否则回到第 6 步那个恶性循环。

最后才是换收集器。上来就换，通常只是把问题挪了个地方。

---

## 第 9 步：收不动了，JVM 会怎么告诉你

内存划分和回收流程都走完了，最后是收场。

回收也腾不出空间的时候，JVM 抛的异常能直接告诉你问题在哪：

| 异常信息 | 哪个区域 | 谁管 | 本机读数（各自的参数） |
|---|---|---|---|
| `java.lang.OutOfMemoryError: Java heap space` | 堆 | `-Xmx` | `-Xmx32m`，max 报 31,744 KB，持有到 **28,672 KB** 时抛 |
| `java.lang.StackOverflowError` | 虚拟机栈 | `-Xss` | `-Xss256k`，递归到 **第 3,993 层** 时崩 |
| `java.lang.OutOfMemoryError: Metaspace` | 元空间 | `-XX:MaxMetaspaceSize` | 32m 下定义到 **第 4,673 个类** 时抛 |
| `java.lang.OutOfMemoryError: Direct buffer memory` | 直接内存 | `-XX:MaxDirectMemorySize` | 堆 64m、堆外 32m，申请到 **32,768 KB** 时抛 |

跑出来的样子（各取关键几行）：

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

**记住这四个数：28,672 KB / 3,993 层 / 4,673 类 / 32,768 KB。**

然后说三个容易踩的细节。

**第一个，堆上限不等于能用到上限。**

`-Xmx32m`，`Runtime.maxMemory()` 报的是 31,744 KB，实际持有到 28,672 KB 就抛了。

差的这几 MB 是两部分：第 0 步说的 Survivor 留白，加上「申请新数组时 Eden 放不下、老年代也腾不出连续空间」。

所以别拿 `-Xmx` 的数值去对账，对不上是正常的。

**第二个，栈能压多少层，跟你的栈帧大小有关。**

这台机器 `-Xss256k` 是 3,993 层。换台机器、换个方法体，数字立刻变。

所以「256k 的栈大概四千层就崩」这种话，自己测才有意义，别人报给你的层数不要照抄。

**第三个，元空间那个循环必须每轮换一个新的 `ClassLoader`。**

同一个加载器里定义同名类，抛的是 `LinkageError`，不是 OOM。

这个细节本身就是重点：类元数据跟着类加载器走，加载器活不了，类才能被卸载。这也是元空间能从堆里搬出去的原因。

---

## 第 10 步：出事了，怎么查现场

认出是哪个区域，只是第一步。线上还得看现场。

`hold` 模式挂着不退出，另开一个窗口：

```
java -Xmx64m -Xmn24m -cp out JvmLab hold
pid = 26652, holding 20,480 KB

jstat -gcutil 26652 1000 3
  S0     S1     E      O      M     CCS    YGC     YGCT    FGC    FGCT     GCT
  0.00  91.41  27.14  35.02  55.70  56.46      1    0.003     0    0.000    0.003
```

`E` / `O` / `M` 是**百分比**，不是 KB。Eden 用了 27%，老年代 35%，元空间 55.7%。

`YGC=1`、`FGC=0`，说明只发生过一次年轻代回收，整堆回收一次都没来。

20 MB 活对象塞进去了，老年代还没被压满——这时候堆是安全的。

判断「是不是快撑不住了」，就看两个地方：**`O` 一直贴着 100%，同时 `FGC` 疯涨**。到这一步，堆真的要塌了。

再看是谁占着不放：

```
jmap -histo:live 26652
 num     #instances         #bytes  class name
----------------------------------------------
   1:            38       20997104  [B
   2:          3831         408512  [C
   3:          3492          83808  java.lang.String
```

第一行 `[B` 就是 `byte[]`，38 个实例、20,997,104 字节，差不多 20 MB——正是 `hold` 里那 20 个 1 MB 的数组。

加 `:live` 会先做一次整堆回收，所以看到的是「活下来还有这么多」。这个数才有意义。

**排查内存问题，第一步永远是看这张表的头几行，不是先去调 `-Xmx`。**

---

## 最后，把这条线收一下

一个对象从出生到把进程搞崩，全程就六步：

1. `new` 分配，对象落在 **Eden**（大对象按 `PretenureSizeThreshold` 直接进老年代）
2. Eden 满 → **Minor GC**，日志里是 `Allocation Failure`；只扫年轻代加脏卡
3. 活着的对象复制到 Survivor，年龄 +1；**Survivor 装不下就直接进老年代**
4. 年龄到 `MaxTenuringThreshold`（默认 15，CMS 自动降到 6）也进老年代
5. 老年代压不住 → **Full GC**：整堆扫，可能是放不下、元空间不够、有人显式要求，或者收集器自己判断撑不住
6. 整堆回收也腾不出空间 → 抛异常，堆、栈、元空间、堆外，各自由不同参数管

最后压成三句话：

- **每个区域记两件事**：撑不住时报什么错、哪个参数管它的大小。
- **Minor GC 扫年轻代加脏卡**，不是完全不看老年代；它快是因为只扫脏卡。
- **先认出是哪个区域**：`Java heap space` 调 `-Xmx` 有用；`Metaspace`、`Direct buffer memory` 调 `-Xmx` 一点用没有。

---

## 配套代码

一个程序，在 `code/jvm-lab`，十一个模式，编译运行方式见那里的 README：

| 模式 | 跟的是哪一段 |
|---|---|
| `env` | 这台 JVM 的收集器是谁、年轻代老年代各切多大 |
| `probe` | `new` 落在 Eden，非堆的三个区域与 `-Xmx` 无关，回收不等于还内存 |
| `cycle` | 互相引用的对象为什么照样能被回收 |
| `minor` | Eden 满触发 Minor GC，换四种收集器看四种日志格式 |
| `promote` | 活对象比 Survivor 大时的提前晋升，以及那一次 `Full GC (Ergonomics)` |
| `bigobj` | 大对象绕过 Eden，`PretenureSizeThreshold` 的适用范围 |
| `full` | `System.gc()` 触发整堆回收时活对象被挪进老年代 |
| `oomheap` / `oomstack` / `oommeta` / `oomdirect` | 四种 OOM 各跑一遍 |
| `hold` | 挂着不退出，供另一个窗口 `jstat` / `jmap` 观察 |

不想装 JDK 的话，[JVM 读牌器与自测题]({{ '/demo/jvm-board/' | relative_url }})在浏览器里就能用：粘一行 GC 日志或一句异常信息，它标出收集器、对应的区域和参数，后面附八道可以直接对答案的选择题。

**边界说明**：实测环境 Oracle JDK 1.8.0_171 / Windows，默认 Parallel 收集器。文中所有 KB 读数和日志原文都来自本机这一次运行；栈层数、Eden 自适应后的容量、元空间能装多少个类，都跟机器和方法体有关，换环境必须重跑。JDK 9 之后 G1 成了默认，日志格式和默认参数都变了，第 5 步那四个日志名在那边只剩三个还能照原样看到。
