---
layout: default
title: 一句 synchronized 走到底：同一个对象头，被三个线程改了三次
description: A 进门头里写线程指针，出锁一个字节都不改；B 来抢头被拆成 00 指向它的栈；C 一撞门头变成 10，谁持锁搬进了堆外的 monitor。附本机 200 轮争抢与 20/40 撤销账本的读数。
date: 2026-12-26
tags: [java, concurrency, synchronized]
---

先做个实验，答案别急着看。

一个普通的 `Object`，三个线程按顺序碰它：A 先进去再出来，B 接着进去，C 在 B 还没出来的时候来抢。

每一步我都读一下对象头前 8 字节。猜一下：从第几步开始，「谁持有这把锁」这件事，已经不在对象头里了？

本机的输出，`low3` 是头的最低 3 位，`kind` 是程序按这几位判出来的：

```
1. new Object()
   head=0x0000000000000005 low3=101 kind=101/biased
2. A inside synchronized (its first monitorenter)
   head=0x000000001605D805 low3=101 kind=101/biased
3. A left the block (thread still alive)
   head=0x000000001605D805 low3=101 kind=101/biased
4. B inside synchronized (A alive, A not in the block)
   head=0x0000000017CFF208 low3=00 kind=00/lightweight
5. C blocked on the same lock (B still holds it)
   head=0x00000000148336AA low3=10 kind=10/heavyweight
```

第一行 `0x…05`：低 3 位是 `101`，中间 54 位全是 0。这个状态的意思不是「没人锁」，是「允许被锁，但还没人来认领」。

A 进门之后，中间那 54 位变成一截指针 —— 头归 A 了。**A 出门之后，一个字节都没变**，还是 `0x000000001605D805`。

第 4 行才是分水岭：低 2 位掉成 `00`，后半截换成了 B 栈上那块 Lock Record 的地址。到第 5 行，C 撞门，低 2 位变成 `10`，指针指向堆外的 ObjectMonitor。

同一个瞬间，从线程面板上看 C，是这样：

```
C thread state=BLOCKED lockName=java.lang.Object@70dea4e lockOwner=B blockedCount=1
```

第三个读数，是我最想让你看的。200 轮争抢，抢完再读头，落在「轻量级」上的对象是 0 个：

```
rounds=200 heavy=200 light=0 free=0
avg wait when inflated=1259us
```

`light` 记的是「两个线程都走完之后头还停在 `00`」的对象数。0 个，意味着没有哪个线程老老实实待在轻量级上等人。

这三件事其实是一件事：**对象头是这把锁唯一的状态机，而「谁持有锁」在三级里记在三个不同的地方**——头里、抢锁那个线程的栈上、堆外一个 monitor 对象里。

这篇就跟你走一次：一句 `synchronized` 从字节码进虚拟机 → 头被认领 → 被拆掉 → 被搬走，每一步给入口和本机读数。

先给框架：

1. **低 3 位决定走哪条路**：`001` 无锁、`101` 偏向、`00` 轻量级、`10` 重量级，进门前先看这几位。
2. **升级只往一个方向走**：没有竞争就只写一次；有人来抢就拆掉重来；抢起来了就把主人搬进 monitor。卸载那一步（退回轻量级、退回无锁）不存在。
3. **撤销是有账本的**：账记在「类」上，第 20 次换主人，第 40 次整类除名。

读数全部来自本机：Oracle JDK 1.8.0_171 / Windows，12 个逻辑核，偏向锁用 `-XX:BiasedLockingStartupDelay=0` 打开。代码在文末 `code/synchronized-lab`。

## 一、先把一句 synchronized 摊开

一句 `synchronized (o) { }` 在字节码里只有两条指令：

```
3: monitorenter
5: monitorexit
11: monitorexit
```

第 3 条进，第 5 条正常出，第 11 条是异常路径上的出。`javap -c -p -cp . SynchronizedLab` 就能看到这段。

注意：字节码里只有「进」和「出」，没有「升级到哪一级」。**升级不写在字节码里，是虚拟机在 `monitorenter` 执行的那一瞬间决定的。**

HotSpot 那边真正的入口在 `biasedLocking.cpp` 和 `synchronizer.cpp` 里，JDK 发行版自带的 `src.zip` 只有 Java 代码，没有这两份 C++ 文件。所以这篇不给那些行号，改用虚拟机自己打的日志当入口：`-XX:+TraceBiasedLocking`。

副作用是：这些日志只有加上参数才出现。你在业务里看到的只是一句 `synchronized`，看不到三次改写。

## 二、第一道：头允许被认领，A 只写一次

新建出来的对象，在偏向锁打开的情况下是这个样子：

```
1. new Object()
   head=0x0000000000000005 low3=101 kind=101/biased
```

低 3 位 `101`，中间 54 位全 0。这两个信息合起来说的是：这个对象可以被某个线程「认领」，但还没人来认领。

A 进来的时候，虚拟机做的事是把 A 自己的线程指针写进那 54 位：

```
2. A inside synchronized (its first monitorenter)
   head=0x000000001605D805 low3=101 kind=101/biased
```

这一次写是一次 CAS。从此 A 再进这个块，只要比一下「中间那 54 位是不是我自己」，是就直接进，不用再 CAS。

然后是最容易被忽略的一格：

```
3. A left the block (thread still alive)
   head=0x000000001605D805 low3=101 kind=101/biased
```

**A 出去之后，头里的值一个字节都没改。**

普通锁退出要写回一次，偏向锁退出什么都不做。省的就是这一次写。代价也很清楚：一旦别人要来，得先把这 54 位拆掉。

**注意一个前提**：`0x…05` 这个「允许被认领」的状态，是要等虚拟机启动几秒后才有的。JDK 8 默认等 4 秒（`BiasedLockingStartupDelay`），赶在这之前 `new` 出来的对象，头是 `0x…01`，压根没这个资格。

我这次加了 `-XX:BiasedLockingStartupDelay=0`，所以第 1 行就是 `0x…05`。你要是照抄代码不加参数，第一行会变成 `0x…01`，后面几步全对不上。

## 三、第二道：A 还在，B 来抢，头被拆成 00

接着 B 进来。这时候 A 还活着，只是不在临界区里。

```
4. B inside synchronized (A alive, A not in the block)
   head=0x0000000017CFF208 low3=00 kind=00/lightweight
```

低 2 位 `00`，高 62 位是 B 栈上一块 Lock Record 的地址。这一步有个名字叫「偏向撤销」，做的事比看起来重：

- 停到安全点，确认线程 A 此刻真的不在这个临界区里；
- 翻 A 的栈帧，找到它那块 Lock Record；
- 把头改成 `001` 加一截标记（撤销的时候不再保留偏向资格）。

然后 B 从 `001` 上拿轻量级锁，把头写成 `00` + 自己的栈地址。

**这一步的代价，只有「A 还活着」的时候才付**。如果 A 已经退出，虚拟机只需要停一次安全点，不用翻栈 —— 但头该拆还是要拆，代码路径是一样的。

加 `-XX:+TraceBiasedLocking` 跑一遍，虚拟机自己会说：

```
Revoked bias of currently-unlocked object
```

这句我这一轮打了 38 次。`currently-unlocked` 说的正是本实验这个姿势：主人活着，但不在临界区里。

顺带说一句，撤销之后那个头是**还原不回去的**。B 出去的时候，写回的是「撤销后那个 `001`」，而不是原来那个 `…05`。所以从这一刻起，这个对象再也没有偏向资格。

## 四、第三道：C 撞门，谁持锁搬进 monitor

C 进来的时候，B 还在里面。这一下不再是一次 CAS 能解决的事：

```
5. C blocked on the same lock (B still holds it)
   head=0x00000000148336AA low3=10 kind=10/heavyweight
```

低 2 位 `10`，指针指向堆外的 ObjectMonitor。**从这一格开始，谁持有这把锁跟对象头没关系了**，得去 monitor 里问。

线程面板上同时能看到：

```
C thread state=BLOCKED lockName=java.lang.Object@70dea4e lockOwner=B blockedCount=1
```

`lockOwner=B` 这句话，在头里已经找不到了 —— 头里只剩一个指向 monitor 的指针。`blockedCount=1` 是 C 被挂起过一次。

这一格也解释了一个常见的误解：看到 `10` 就以为「在抢」，其实它只说明**有人撞门并且撞上了**。B 一个人在里面、C 还没来的时候，头是 `00`，不是 `10`。

<figure>
  <img src="{{ '/assets/img/synchronized-enter.svg' | relative_url }}" alt="同一把锁被三个线程碰过之后，对象头四次的读数与谁持锁记在哪">
  <figcaption>四格是同一个对象。低 3 位一路从 101 掉到 00 再到 10，而「主人」从对象头里搬到 B 的栈帧、再搬到堆外的 monitor。</figcaption>
</figure>

## 五、200 轮读数：「轻量级上先自旋一轮」这一档在不在

有个说法流传很广：轻量级锁抢不到，会先自旋等一会儿，还不行才膨胀。这个说法对不对，跑个数就知道。

做法：一轮一个全新对象，A 进临界区持锁 500 微秒，B（这里是主线程）立刻来抢；**两个线程都结束之后**再读头。

- 头是 `10` → 这一轮确实膨胀过（膨胀不回退，所以这是铁证）；
- 头停在 `00` → 有线程老实待在轻量级上等人；
- 头回到 `001` → B 到得太晚，或者这个类已经没有偏向资格了。

关掉偏向锁跑：

```
rounds=200 heavy=200 light=0 free=0
avg wait when inflated=1259us
```

200 个对象全部膨胀，停在轻量级上的 0 个。

开着偏向锁再跑一遍（同一个 mode，只换参数）：

```
rounds=200 heavy=181 light=0 free=19
avg wait when inflated=1235us
```

`heavy=181`，`free=19`，`light` 还是 0。

那 19 个 `free` 不是「没抢到」，是这个类被整类撤销了偏向资格（下一节讲），新建对象直接 `001`，抢完又还原成 `001`。

**两次跑下来，停在 `00` 的都是 0 个。** 所以「轻量级上先自旋一轮」这一档，在我这套机器上没有出现过。

那 B 是在哪儿等的？它在 ObjectMonitor 里等。头已经膨胀成 `10`，B 是被 monitor 唤醒的，不是忙等等到的。1300 微秒左右的等待，主要花在挂起和唤醒上。

数字会抖：`heavy` 的个数在两组参数下不一样（200 和 181），这和线程启动快慢有关。**「停在 `00` = 0」这一条才是不抖的那个。**

## 六、撤销的账本：第 20 次换主人，第 40 次整类除名

前面说了，撤销一次，这个对象就再也偏不了向。那如果一批对象都被撤呢？虚拟机不是一个个撤，它记账。

做法：同一个类 `H` 的 40 个对象，两个长期存活的线程轮流来锁。读头只在临界区里读（出锁后读到的已经是还原值）。

```
#1  atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked
#19 atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked
#20 atBirth=101/biased inside1=101/biased inside2=101/biased      afterRelease=101/biased
#21 atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked
#40 atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked

rounds=40 afterReleaseBiased=1 afterReleaseTornDown=39
a fresh H() now: head=0x0000000000000001 kind=001/unlocked
```

`inside2` 是「第二个主人进门那一刻」的头。

前 19 个都是 `00`：拆掉、重来。第 20 个不一样 —— **`inside2` 还是 `101`，主人已经换成第二个线程，头只被写了一次**。这叫批量重偏向。

第 21 个又回到 `00`。到第 40 个，触发整类撤销，之后 `new H()` 直接是 `0x…01`，这个类从此没有偏向资格。

虚拟机自己的说法更直白，加 `-XX:+TraceBiasedLocking` 跑同一段：

```
* Beginning bulk revocation (kind == rebias) because of object 0x… , type SynchronizedLab$H
Rebiased object toward thread 0x…
* Beginning bulk revocation (kind == revoke) because of object 0x… , type SynchronizedLab$H
```

一次 `rebias`（第 20 个对象），一次 `revoke`（第 40 个对象）。中间那 38 条 `Revoked bias of currently-unlocked object` 就是一个个拆掉的。

**关键判断：账是按「类」记的，不是按对象。** 所以这件事只影响同一批用同一个类的对象。

这也解释了一个很常见的现象：拿 `new Object()` 反复做撤销实验，做到第 41 个，怎么跑都只有 `00` 和 `001`，再看不到 `101`。不是代码坏了，是 `java.lang.Object` 这个类已经被除名了。要重跑，换一个自定义类，或者重开一个 JVM。

<figure>
  <img src="{{ '/assets/img/synchronized-ledger.svg' | relative_url }}" alt="40 个同类对象的撤销账本，第 20 个重偏向、第 40 个整类撤销">
  <figcaption>同一个类 40 个对象：39 个被拆掉，第 20 个当场换主人，第 40 个把这个类的偏向资格一起带走。下面那两条是 200 轮争抢的统计。</figcaption>
</figure>

## 七、收场：怎么写回，以及一处我拿不准的读数

三种情况退出时做的事完全不同：

1. **偏向退出**：什么都不写。头里还是第一个主人的线程指针。
2. **轻量级退出**：CAS 把栈上 Lock Record 里存的原头写回去。所以 B 出去之后，头要么回到 `101`（重偏向那种情况），要么停在 `001`（撤销过的那种情况）。
3. **重量级退出**：头交还给 monitor。monitor 里面记着 owner 和原头，换人不换头。

顺带说个跟收场有关的：算过 `identityHashCode` 的对象，头里那 54 位就被 hash 占了，从此偏不了向。今天的读数是这样：

```
1. new Object()                 head=0x0000000000000005 low3=101 kind=101/biased
2. identityHashCode=6d06d69c    head=0x0000006D06D69C01 low3=001 kind=001/unlocked
3. 加锁                          head=0x000000000324F058 low3=00  kind=00/lightweight
4. 出锁                          head=0x0000006D06D69C01 low3=001 kind=001/unlocked
```

第 2 行之后，`101` 再也没出现过。

第 3 种退出之后头长什么样，我这次没测出稳定结果。同一段程序我跑了八次：七次头回到 `0x…01`，一次停在 `10`。

```
七次: head=0x000000070DEA4E01 low3=001
一次: head=0x00000000148336AA low3=10
```

两组读数的差别，我只有一半证据：`0x…01` 中间那一串 `70DEA4E` 是 identityHashCode，是因为我在上一步调了线程面板的 `getLockName()`，顺带把 hash 算进去了 —— hash 和偏向标记抢同一块位置，这点前面提过。至于那一次的 `10`，我没有拿到能解释它的日志。

所以这一格我不下结论：**「大家都走了之后头会不会还原」取决于退出时序，别拿它当判据**。要判断「撤销还是重偏向」，只在临界区里读头。

## 八、时间线、三句话

编号时间线，一句 `synchronized` 走完的样子：

0. 字节码里只有 `monitorenter` / `monitorexit`，升级不写在字节码里。
1. 新建对象：头 `0x…05`，允许被认领（要 `BiasedLockingStartupDelay=0` 才赶得上）。
2. 第一个线程进门：一次 CAS 写进线程指针，`101`；出门不写回。
3. 第二个线程来抢（第一个还活着）：撤销，翻栈 + 安全点，头改成 `001`，再拿轻量级锁写成 `00` + 栈地址。
4. 第三个线程撞门（第二个还在里面）：膨胀，头变 `10` + monitor 地址，来人 `BLOCKED`，`lockOwner` 只能从 monitor 里读。
5. 抢完：200 轮里 200 个全部膨胀，停在轻量级上的 0 个 —— 轻量级上没有「先自旋一轮」这一档。
6. 账本：同一个类第 20 次撤销批量重偏向（当场换主人），第 40 次整类撤销（此后新建对象 `0x…01`）。

不想开 JDK 的话，[对象头推演器与自测题]({{ '/demo/synchronized/' | relative_url }})在浏览器里就能试：选进来几个线程、这个类已经被撤销过几次，看每次进门头落在 `101`、`00`、`10` 哪一级、谁持锁记在哪儿，附五道可以直接对答案的选择题。

三句话收口：

- **低 3 位是这把锁的状态机，进门前先看它。**
- **升级只往一个方向走；每一级「谁持有」记在不同地方：头里、抢锁线程的栈上、堆外的 monitor。**
- **撤销按类记账，20 换主人、40 除名；拿同一个类反复测，测到第 41 次就什么都看不到了。**

## 配套代码

`code/synchronized-lab`，`javac` 加 `java` 就能跑，四个 mode 对应正文的几组读数：

| 文件 / mode | 跑什么 |
| --- | --- |
| `SynchronizedLab walk` | 三个线程依次碰一把锁，每步读头 + 线程状态 |
| `SynchronizedLab inflate` | 200 轮争抢，抢完读头归类，验「停在轻量级」的个数 |
| `SynchronizedLab bulk` | 同类 40 个对象，第 20 / 40 次撤销的头长什么样 |
| `SynchronizedLab hash` | 算过 `identityHashCode` 之后还能不能偏向 |
| `demo/synchronized` | 选线程数和参数，推演这个对象头会落在哪一级 |

跑法：

```
javac -encoding UTF-8 -d . SynchronizedLab.java
java -Xmx256m -XX:BiasedLockingStartupDelay=0 -cp . SynchronizedLab walk
java -Xmx256m -XX:-UseBiasedLocking        -cp . SynchronizedLab inflate
```

## 边界说明

- 读数来自 Oracle JDK 1.8.0_171 / Windows / 12 逻辑核。换 JDK 版本（尤其 JDK 15 之后默认去掉偏向锁）这套读数会对不上，必须重跑。
- 十六进制的尾数每次运行都不一样：偏向态中间是线程指针，轻量级是栈地址，重量级是 monitor 地址。**只看低 3 位，以及「指针有没有出现」**。
- 同一份表格和日志是同一次运行产出的。`walk` 我一共跑了八次，前五行八次完全一致，第六行有一次不一样，已在正文写明。
- `inflate` 里 `heavy` 的个数会抖（181 与 200 两组参数下的差别来自线程启动快慢与整类撤销）；`light=0` 这一条我两次都拿到了，换机器先看这一条还在不在。
- `bulk` 只能用自定义类跑。拿 `Object` 跑，第一个 JVM 到第 41 个对象就把这个类除名了。
- 读 `ThreadInfo.getLockName()` 会算 identityHashCode，头里从此带一串 hash。要「干净」的头，就别在读头之前调线程面板。

