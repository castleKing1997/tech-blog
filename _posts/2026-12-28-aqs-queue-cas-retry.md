---
layout: default
title: 一次 unlock 只叫醒一个人：AQS 队列里的 waitStatus 与 CAS 重试实测
description: 主线程持锁、四个线程排队，反射 dump AQS 的 head/tail；unlock 一次只醒一个，被叫醒的人还得用一条 lock cmpxchg 抢 state。队列语义、CAS 重试次数与 park 许可证全部本机实测。
date: 2026-12-28 13:00:00 +0800
tags: [java, concurrency, aqs, cas]
---

四个线程都卡在 `lock()` 上，你 `unlock()` 一次，醒几个？

先跑一个能看见队列的程序：主线程先持锁，再起四个线程去抢，等它们都 `park` 住之后，反射把 AQS 的 `head`、`tail` 和每个节点的 `waitStatus` 打出来。本机 Oracle JDK 1.8.0_171 的输出是：

```
-- before main unlock --
  head = Node{thread=null <sentinel>, waitStatus=-1 SIGNAL}
     -> Node{thread=T1, waitStatus=-1 SIGNAL}
     -> Node{thread=T2, waitStatus=-1 SIGNAL}
     -> Node{thread=T3, waitStatus=-1 SIGNAL}
     -> Node{thread=T4, waitStatus=0 fresh}
  tail = Node{thread=T4, waitStatus=0 fresh}
  thread states:  T1=WAITING  T2=WAITING  T3=WAITING  T4=WAITING
```

三个地方值得先盯一眼。

- 持锁的 `head` 标着 `-1`（等待唤醒），睡着的队尾 `T4` 反而标着 `0`（刚建）。
- 四个线程在队列里全是 `WAITING`；`unlock()` 之后 30ms 再采一次，只有一个变成了 `TIMED_WAITING`，另外三个还是 `WAITING`。
- 同一个 CAS 自增，单线程跑出 `attempts/op = 1.00`，8 线程跑出 `2.81`——每次成功自增背后平均有 1.81 次尝试落空。

**说白了，AQS 里真正决定「谁醒」的不是排队顺序，是 `waitStatus` 这条「我对后继的承诺」；而醒过来的人能不能进临界区，靠的是后面那条 `lock cmpxchg`。**

三句话先把框架立起来：

1. `state` 只是一个 `volatile int`，它代表什么由子类的 `tryAcquire` / `tryRelease` 解释，AQS 自己从不解释。
2. 抢不到就排队，`waitStatus = -1` 写在**前驱**身上，意思是「我负责叫醒你」；所以 `release()` 只 `unpark(head.next)` 一个。
3. 抢锁那一下是 CAS，机器码里就是一条 `lock cmpxchg`；有竞争时失败就重读再试，线程越多重试越多，这是 `LongAdder` 存在的理由。

## 一、把队列摆出来：head 是空壳，tail 身后没人

上面那份 dump 是四个线程全部 `addWaiter` + `park` 完之后的状态。`head` 的 `thread` 是 `null`，它不是某个等待者，是上一个持锁者留下的空壳。

注意 `waitStatus`：`head` 是 `-1`，`T1`、`T2`、`T3` 也都是 `-1`，只有队尾 `T4` 是 `0`。

如果 `waitStatus` 记的是「我自己的状态」，这两行就自相矛盾了：持着锁的 `head` 凭什么在「等着被唤醒」，睡着了的 `T4` 凭什么还是「刚建」？

**它不是自己的状态，是对后继的承诺。** `-1`（`SIGNAL`）的意思是「你睡吧，我释放的时候叫你」；`0` 的意思是「我还没答应谁」。

这件事在源码里只有一句，`AbstractQueuedSynchronizer.shouldParkAfterFailedAcquire`：

```java
private static boolean shouldParkAfterFailedAcquire(Node pred, Node node) {
    int ws = pred.waitStatus;
    if (ws == Node.SIGNAL)
        return true;              // 前驱已经答应了，可以放心 park
    if (ws > 0) {
        do {
            node.prev = pred = pred.prev;
        } while (pred.waitStatus > 0);
        pred.next = node;
    } else {
        compareAndSetWaitStatus(pred, ws, Node.SIGNAL);   // 把承诺写到前驱身上
    }
    return false;
}
```

`T4` 是最后一个进队的，它前面 `T3` 的 `-1` 是 `T3` 自己写上去的；`T4` 身后没人，没人给它写 `-1`，它也就停在 `0`。

## 二、unlock 一次，只醒一个：30ms 后采样

主线程 `unlock()` 之后 30ms 再 dump 一次，队列长这样：

```
-- 30ms after main unlock --
  head = Node{thread=null <sentinel>, waitStatus=-1 SIGNAL}
     -> Node{thread=T2, waitStatus=-1 SIGNAL}
     -> Node{thread=T3, waitStatus=-1 SIGNAL}
     -> Node{thread=T4, waitStatus=0 fresh}
  tail = Node{thread=T4, waitStatus=0 fresh}
  thread states:  T1=TIMED_WAITING  T2=WAITING  T3=WAITING  T4=WAITING
```

`head` 前进了一格，新的 `head` 是 `T1` 原来那个节点——`setHead` 把它的 `thread` 清成了 `null`。`T1` 不在队列里了，剩下三个原地不动。

注意新 `head` 的 `waitStatus` 还是 `-1`：`setHead` 只改 `head`、`thread`、`prev` 三个字段，不重置 `waitStatus`。它现在承诺的是叫醒 `T2`。

`T1` 是 `TIMED_WAITING` 不是 `RUNNABLE`，因为它拿到锁之后执行了 `sleep(200)`，采样正好落在它睡觉的那段。三个线程各持锁 200ms，于是拿锁时刻是：

```
T1 got the lock at 54183ms
T2 got the lock at 54395ms
T3 got the lock at 54599ms
T4 got the lock at 54803ms
```

200ms 一个，间隔来自代码里的 `sleep(200)`，不是调度器的公平性。

**一次 `unlock()` 只从队列里摘一个人，另外三个连被碰都没被碰。**

<figure>
  <img src="{{ '/assets/img/aqs-queue.svg' | relative_url }}" alt="AQS 队列在 unlock 前后：head 从哨兵换成 T1 的节点，队列只前进一格">
  <figcaption>同一个队列，unlock 前后各 dump 一次：head 前进一格，只有一个线程离开 WAITING。</figcaption>
</figure>

## 三、释放锁的源码入口：release → unparkSuccessor

`ReentrantLock.unlock()` 调的是 `sync.release(1)`，AQS 里就这一段：

```java
public final boolean release(int arg) {
    if (tryRelease(arg)) {
        Node h = head;
        if (h != null && h.waitStatus != 0)
            unparkSuccessor(h);
        return true;
    }
    return false;
}
```

`tryRelease` 把 `state` 扣回 0，然后 `unparkSuccessor(h)`：

```java
private void unparkSuccessor(Node node) {
    int ws = node.waitStatus;
    if (ws < 0)
        compareAndSetWaitStatus(node, ws, 0);   // 承诺已经兑现，抹掉
    Node s = node.next;
    if (s == null || s.waitStatus > 0) {
        s = null;
        for (Node t = tail; t != null && t != node; t = t.prev)
            if (t.waitStatus <= 0)
                s = t;                          // 从队尾往前找第一个没取消的
    }
    if (s != null)
        LockSupport.unpark(s.thread);           // 只叫一个
}
```

这里有两处细节，正好用上前面那份 dump。

第一处是 `if (h != null && h.waitStatus != 0)`。如果队列里只有一个人，它的 `waitStatus` 还是 `0`（没人在它身后写承诺），`release` 连 `unparkSuccessor` 都不会进。我们这次四个人排队，`head` 是 `-1`，所以进了。

第二处是 `if (s == null || s.waitStatus > 0)` 之后那个从 `tail` 往前走的循环。`head.next` 可能是刚被 `interrupt` 掉、标成 `1`（`CANCELLED`）的节点，这时候要跳过它，叫醒它后面第一个 `waitStatus <= 0` 的人。

顺带说一句，为什么释放锁不 `unpark` 所有人：真叫醒四个，三个抢不到又得 `park` 回去，白白多两次上下文切换。

## 四、醒来的第一件事是 CAS state

被 `unpark` 只说明「轮到你试了」，不代表锁是你的。`ReentrantLock.NonfairSync` 进来第一句就是 CAS：

```java
final void lock() {
    if (compareAndSetState(0, 1))
        setExclusiveOwnerThread(Thread.currentThread());
    else
        acquire(1);
}
```

`acquire` 里失败就走 `tryAcquire` → `addWaiter` → `acquireQueued`：

```java
public final void acquire(int arg) {
    if (!tryAcquire(arg) &&
        acquireQueued(addWaiter(Node.EXCLUSIVE), arg))
        selfInterrupt();
}
```

`acquireQueued` 是一个 `for (;;)`：每次醒来先 `tryAcquire`，成功了 `setHead(node)` 出队；失败了就 `shouldParkAfterFailedAcquire` 再 `park` 回去。

**所以队列里每个人可能被叫醒不止一次，每一次醒来都要重新过一遍 CAS。**

说「醒来还要抢」还不够，直接量一遍：主线程持锁，一个线程 `park` 在队列里，主线程 `unlock()` 之后**立刻**再 `lock()` 一次，200 轮的结果：

```
200 rounds: main holds, a waiter parks, main unlock() then lock() again at once
  re-locked without parking : 200 / 200
  main re-lock took          : avg 637 ns
  waiter waited              : avg 4978 us
```

主线程一次都没 `park` 回去：`state` 刚被扣到 0，它下一句 `lock()` 里的 `compareAndSetState(0, 1)` 直接成功，637ns。被它刚 `unpark` 的那个线程还在等调度，等了约 5ms 才进。

**`unpark` 只负责把人叫醒，不负责把锁交给他。** 非公平锁下，「刚放开锁的那个线程」是最容易插队的那个，因为它紧接着就在跑，`tryAcquire` 又完全不看队列。

## 五、CAS 在机器码里就一条 lock cmpxchg

`AtomicInteger.compareAndSet` 在字节码里只是一个方法调用：

```
public final boolean compareAndSet(int, int);
    invokevirtual  // Method sun/misc/Unsafe.compareAndSwapInt:(Ljava/lang/Object;JII)Z
```

`Unsafe.compareAndSwapInt` 是 `public final native`，声明在 `sun.misc.Unsafe`。native 底下是什么，得看 C2 的产物。让 `casLoop` 跑热，加 `-XX:CompileCommand=print,AqsLab::casLoop` 打出来，核心就五行：

```
0x0000000002a116aa: mov    (%rcx),%eax              ;*invokevirtual getInt
0x0000000002a116ac: mov    %eax,%r8d
0x0000000002a116af: inc    %r8d
0x0000000002a116b2: lock cmpxchg %r8d,(%rcx)        ;*invokevirtual compareAndSwapInt
0x0000000002a116b7: sete   %r9b
```

读一次 → 加一 → 一条带 `lock` 前缀的 `cmpxchg` → `sete` 把成功/失败变成 0/1。

`lock` 前缀干两件事：把这次写做成原子（`cmpxchg` 本身是「比较并交换」，`lock` 保证比较和写之间没人插进来），同时充当全屏障。

问题来了：失败的那条路径跳去哪？汇编里 `je` 的目标是 `0x…7f5`，它连着 `0x…7a3`：

```
0x0000000002a117a3: mov    $0xffffff65,%edx
0x0000000002a117bf: callq  0x00000000029e57a0  ; OopMap{[40]=Oop off=388}
                                                ;   {runtime_call}
0x0000000002a117c4: int3
```

这不是「跳回循环开头重读」，这是一个 uncommon trap——反优化回解释器重执行。原因很直接：这次编译的采样里 CAS 一次都没失败过（单线程、无竞争），C2 干脆没给失败路径生成重试代码。

**所以这份汇编只证明了两件事：CAS 在机器码里是一条 `lock cmpxchg`，而「失败重试」这段在没有失败的采样里根本没被编译进来。** 想看失败路径，得让同一个循环在有竞争的环境下重新编译。

顺带说一句，同一个方法里 `lock cmpxchg` 出现了四次（`0x…6b2`、`0x…70b`、`0x…729`、`0x…763`）。字节码里只有一个调用点——C2 把循环展开成了「主循环一轮、展开后两轮、余数循环一轮」，四份代码分别是这四段。

## 六、一次自增平均试几次

光说「失败就重试」还是抽象的。写一个自旋循环，把每次尝试数出来：每个线程对同一个 `int` 做 20 万次 CAS 自增，`attempts/op = 总尝试数 / 总成功数`。

同一台机器两次连跑：

```
threads |  attempts |   fails | attempts/op | max attempts in one thread | elapsed
      1 |    200000 |       0 |        1.00 |                     200000 |    6 ms   result=200000
      2 |    529800 |  129800 |        1.32 |                     271861 |   10 ms   result=400000
      4 |   1651690 |  851690 |        2.06 |                     464519 |   23 ms   result=800000
      8 |   4496510 | 2896510 |        2.81 |                     604617 |   73 ms   result=1600000
```

同一份代码再跑一次，attempts 是 `200000 / 465143 / 1471397 / 3842614`，对应 `attempts/op` 是 `1.00 / 1.16 / 1.84 / 2.40`。

单线程 `1.00`，每一次 CAS 都一次成功——没有竞争时 CAS 就是「读一次、改一次、成功」。

2 线程涨到 `1.32`，4 线程 `2.06`，8 线程 `2.81`。8 线程那一轮，160 万次成功自增背后是 289 万次落空。

**每一次落空都要重读一次，重读又可能读到别人刚改过的值，于是再落空。** 这就是同一把锁、同一条指令，线程一多就变慢的全部原因。

`max attempts in one thread` 那一列是某一线程这 20 万次里最费劲的一次试了几次（8 线程那轮是 604617 中的某一次）。它是「某一瞬间特别倒霉」的记录，不是平均值。

两轮数字有差（`2.81` 和 `2.40`），同一台 12 核机器、同一份代码。**这类微基准只能看趋势，不能当基准结论。**

<figure>
  <img src="{{ '/assets/img/aqs-cas.svg' | relative_url }}" alt="CAS 重试次数随线程数上升的柱状图，以及 C2 打出来的 lock cmpxchg 五行">
  <figcaption>attempts/op 随线程数上升，旁边是这条指令在本机的机器码。</figcaption>
</figure>

## 七、state 一个 int，四种含义

`state` 是 AQS 唯一的共享变量，但它自己不带语义。同一个 `int`，换一个同步器就换一种读法，本机读数：

```
ReentrantLock  lock() x3       state = 3       holdCount = 3
Semaphore(3)   acquire() x1    state = 2       availablePermits = 2
CountDownLatch(5) countDown()  state = 4       getCount = 4
读写锁 writeLock()             state = 1       (0x1)
读写锁 + readLock()            state = 65537   (0x10001)
读写锁 + readLock() 再一次      state = 131073  (0x20001)
```

`0x10001` 拆开是 `0x1 + 0x10000`：低 16 位是写锁计数，高 16 位是读锁计数。一个 `int` 装两把锁，省掉两个字段和两次 CAS——这是 AQS 最省的一个设计。

**`state` 是什么，取决于子类在 `tryAcquire` 里怎么算它。** 你去 `AbstractQueuedSynchronizer` 里找「重入」两个字，是找不到的。

`Semaphore` 的 `tryAcquireShared` 把 `state` 当剩余许可，`acquire` 就是把它减一；`CountDownLatch` 的 `tryAcquireShared` 只在 `state == 0` 时返回成功，`countDown` 就是把它减一。同一个减法，一个表示「还有几个名额」，一个表示「还差几件事」。

## 八、park/unpark 是许可证，不是信号

队列里的人靠 `LockSupport.park` 睡着，靠 `unpark` 醒来。这两个方法的语义容易记错：`unpark` 不是「发一个信号」，是「发一张许可证」，而且最多存一张。

本机读数：

```
two unpark(), first park() returned in 6600 ns
second park() blocked 101630 us   (waker fires at +100ms)
three unpark() then park() once, next parkNanos(20ms) waited 30 ms   (timeout, the permit did not stack)
```

`unpark` 两次，第一次 `park()` 立刻返回（6600ns），第二次 `park()` 照样阻塞到别人 100ms 后来叫。再三连 `unpark` 之后 `park()` 一次，下一句 `parkNanos(20ms)` 还是要等到超时（30ms 是 `parkNanos` 的计时粒度）。

**许可证上限是一张，提前 `unpark` 不会丢，也不会叠加。**

这一点在 AQS 里很关键：`acquireQueued` 的循环是先检查 `shouldParkAfterFailedAcquire`（把 `-1` 写到前驱身上），再 `park`。因为许可可以提前发，前驱跑到 `unparkSuccessor` 时，后继可能还没真正 `park`——许可证存着，等他 `park` 时立刻消费，唤醒就不会丢。

`park` 一次往返的开销也测了，1000 次 ping-pong：

```
avg = 23784 ns   min = 12900 ns   max = 119700 ns
```

**这是上下文切换的成本，不是自旋。** 一次 23.8µs，比前面一次 CAS 自增（2ns）贵四个数量级——所以 AQS 的策略是能自旋就先自旋，真抢不到才 `park`。

## 九、ABA 不用并发也能复现

无锁栈上，T1 读到栈顶 `A`、准备 CAS 成 `B`，中间 T2 把 `A`、`B` 都弹了、又把同一个 `A` 对象压回来。本机输出：

```
stack            A -> B -> C
T1 reads         oldTop=A newTop=B, plans CAS(A -> B)
T2 pops A, pops B, pushes the same A object back  ->  stack A -> C
T1 CAS           true, top is now B, stack B -> C
```

CAS 返回 `true` 没错：栈顶确实还是那个 `A`。错的是 T1 拿着一份过期快照去改结构——`B` 已经被 T2 弹掉（业务上等于「已释放」），T1 又把它挂了回去。

给引用配一个版本号就修住了：

```
stack            A, stamp = 0
T1 reads         oldRef=A stamp=0
T2 does the same three steps  ->  top A, stamp = 3
T1 CAS           false, top still A, stamp = 3
```

引用相同、版本号从 0 涨到 3，CAS 必须失败。

**ABA 要成立得同时满足三件事：值会回到原样、中间确实被别人改过、你只用「值相等」判断「没变过」。** 纯计数器三件都不满足，所以计数器不会中招；池化复用的节点栈三件都满足。

## 十、把热点拆开：LongAdder 那 8 毫秒

前面 `attempts/op` 是单个计数器的账。8 线程 × 200 万次，`AtomicLong` 和 `LongAdder` 两轮：

```
-- round 1 --
AtomicLong      183 ms   result = 16000000
LongAdder        17 ms   result = 16000000

-- round 2 --
AtomicLong      182 ms   result = 16000000
LongAdder         8 ms   result = 16000000
```

`AtomicLong` 让 8 个线程抢同一个 CAS 位置，就是前面那张 `2.81` 的表；`LongAdder` 把热点拆成 `Cell` 数组，每个线程打自己那格，`sum()` 最后汇总。

代价是 `sum()` 不是瞬时精确值——并发修改时它只是扫一遍各格加起来。所以 QPS 这种统计用 `LongAdder`，要精确序号的还得 `AtomicLong`。

## 最后，把这一轮按时间顺序串一遍

0. 主线程 `lock()`：`state` 从 0 变 1，`head` 是 `null`（还没人排）。
1. 四个线程 `lock()` 失败：`addWaiter` 建节点，`-1` 写到前驱身上，然后 `park`。dump 出来 `head` 是哨兵 `-1`，队尾 `T4` 是 `0`。
2. 主线程 `unlock()`：`tryRelease` 把 `state` 扣回 0，`release` 看到 `head.waitStatus != 0`，进 `unparkSuccessor`。
3. `unparkSuccessor` 只 `unpark(head.next)`：一个线程收到许可证。
4. 30ms 采样：一个 `TIMED_WAITING`（拿到锁在 `sleep`），三个还是 `WAITING`；`head` 前进一格。
5. 醒来的线程 `compareAndSetState(0, 1)`：机器码里是一条 `lock cmpxchg`；失败就回队列再 `park`。
6. 8 线程抢同一个计数器：`attempts/op` 从 `1.00` 涨到 `2.81`，一半以上的尝试落空。
7. `LongAdder` 把这 8 个线程的热点拆成 8 个 `Cell`：183ms 对 17ms / 182ms 对 8ms。

三句话收尾：

- **`waitStatus` 是给后继的承诺，不是自己的状态**；`head` 的 `-1` 承诺叫醒 `head.next`，队尾的 `0` 说明身后没人。
- **一次释放只叫一个人**，被叫醒的人还要用 CAS 抢 `state`，抢不到就回队列——唤醒次数可能多于成功次数。
- **CAS 在机器码就是一条 `lock cmpxchg`**，失败要重读；线程越多失败越多，这就是 `LongAdder` 拆 `Cell` 的全部动机。

配套代码在 `code/aqs-lab`，八个模式：

| 模式 | 看什么 | 命令 |
| --- | --- | --- |
| `queue` | 队列 dump、unlock 前后、线程状态采样 | `java -cp out AqsLab queue` |
| `permit` | unpark 许可证上限、park 往返延迟 | `java -cp out AqsLab permit` |
| `barge` | unlock 后同线程立刻 lock，200 轮插队率 | `java -cp out AqsLab barge` |
| `casretry` | 1/2/4/8 线程的 attempts/op | `java -cp out AqsLab casretry` |
| `state` | 一个 int 在四种同步器里的读法 | `java -cp out AqsLab state` |
| `aba` | 无并发复现 ABA 与带 stamp 的修法 | `java -cp out AqsLab aba` |
| `adder` | AtomicLong 与 LongAdder 8×200 万 | `java -cp out AqsLab adder` |
| `asm` | 跑热 `casLoop` 供 `-XX:CompileCommand=print` 出汇编 | 见 `code/aqs-lab/README.md` |

想自己动手推一遍「几个人排队、unlock 一次谁醒」，这里有个[队列推演器]({{ '/demo/aqs/' | relative_url }})，选人数和动作，四列结论直接给，下面还有五道点一下就对答案的题。

边界说明：

- 读数来自本机 Oracle JDK 1.8.0_171、12 逻辑核，`attempts/op` 与 `adder` 的毫秒都会随核数和负载变，换机器要重跑。
- `queue` 的 dump 依赖反射读 AQS 私有字段，JDK 9 之后模块封装收紧，这段代码不能直接跑。
- `park` 往返的 23.8µs 是上下文切换成本，受系统负载影响大，`min` / `max` 跨度就说明这一点。
- `permit` 里 `parkNanos(20ms)` 实际等了 30ms，是计时粒度，不代表许可还剩。
- `casretry` 的 `max attempts in one thread` 是单次最坏，不是平均值。
- 队列顺序在这套实现里不是严格 FIFO：非公平锁下新来的线程可以直接 CAS 插队，队列保证的是「有人被唤醒」，不是「按先来后到拿锁」。
