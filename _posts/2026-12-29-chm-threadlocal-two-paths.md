---
layout: default
title: 什么都没加，一边一万次没丢，一边把上个任务的值漏给了下一个：ConcurrentHashMap 与 ThreadLocal 实测
description: 10 个线程往同一个 ConcurrentHashMap 写 1000 次，size 正好 10000；同一个单线程池里，任务 A 设了 ThreadLocal 不删，任务 B 原样读到 A 的值。锁桶头的 905ms、扩容落后的表长、GC 后 key 为 null 而 8 MB 还在，全部本机实测。
date: 2026-12-29 13:00:00 +0800
tags: [java, concurrency, concurrenthashmap, threadlocal]
---

两个实验，都没写 `synchronized`，都没加任何外部的锁，结果一个是满分，一个是错的。

第一个：10 个线程，每个往同一张 `ConcurrentHashMap` 里 `put` 1000 次，key 互不重复。跑完 `size()` 正好 10000，`sumCount()` 也是 10000——3 ms，一次不多一次不少。

```
expected puts = 10000, map.size() = 10000
sumCount()    = 10000   (baseCount=419, cells=9581)
elapsed       = 3 ms
```

第二个：单线程池，两个任务。任务 A 往一个 `ThreadLocal` 里塞了值，没删就结束；任务 B 什么都没设，直接 `get`：

```
task A on [pool-1-thread-1] set value, no remove
task B on [pool-1-thread-1] reads = task-A-value
```

A 的值跑到了 B 身上。两个任务之间没有任何共享变量，只有一条被复用的线程。

**同样是"线程安全"的工具，一个替你兜住了并发，一个把错误原样留给了下一个任务。区别不在你有没有加锁，在数据到底存在哪。**

三句话先把框架立起来：

1. `ConcurrentHashMap` 的数据只有一份，安全性靠三件事：桶头 `volatile` 读、空桶 `CAS`、非空桶 `synchronized (头节点)`。
2. `ThreadLocal` 的数据是每个线程各一份，安全性靠"不共享"；代价是值挂在 `Thread` 对象上，所以你得在意线程会不会被复用、会不会一直活着。
3. 选型的分水岭就一条：这份数据别人要不要看见。

## 一、先看桶：45 个 key 落进 41 个非空桶

`ConcurrentHashMap` 内部就一个 `Node[] table`，每个槽要么空，要么挂一条链。我塞进 4 个哈希冲突的 key，再加 40 个散开的 key，反射把前 12 个桶打出来：

```
new ConcurrentHashMap<>(64) -> table length = 128
keys=45  non-empty buckets=41  longest chain=5

first 12 buckets (o = node, -> = next):
  00 o k=0
  01 o -> o -> o -> o -> o   (chain of 5, head k=1)
  02 -
  03 o k=100098
  04 -
  05 -
  06 o k=100231
  07 -
  08 o k=100105
  09 -
  10 -
  11 -
```

45 个 key，41 个非空桶，最长链 5 个节点。撞在桶 01 的那组是 1、129、257、385，加上一个同样落进来的 key，一共 5 个。

桶号是 `spread(hash) & (n - 1)`，`spread` 先把高位折下来（`h ^ (h >>> 16)`），再 `& 0x7fffffff` 抹掉符号位。符号位那一步不能省：CHM 自己用负数的 `hash` 标记"这个桶正在搬"或"这个桶是树"，你把 key 的符号位留着，算出来的桶号就对不上实际放的位置。

**读为什么不拿锁？** 因为桶头的读是 `volatile` 语义的：

```java
static final <K,V> Node<K,V> tabAt(Node<K,V>[] tab, int i) {
    return (Node<K,V>)U.getObjectVolatile(tab, ((long)i << ASHIFT) + ABASE);
}

static final <K,V> boolean casTabAt(Node<K,V>[] tab, int i,
                                    Node<K,V> c, Node<K,V> v) {
    return U.compareAndSwapObject(tab, ((long)i << ASHIFT) + ABASE, c, v);
}
```

`U.getObjectVolatile` 就是拿到那一刻的最新值。链上的 `val` 和 `next` 也都声明成 `volatile`，所以读只需要"看见"，不需要互斥。

## 二、把桶头锁住 900 ms，再看三个动作

道理好讲，读数才难反驳。我让一个线程先 `synchronized` 占住桶 01 的头节点（`k=1` 那个 `Node`）900 毫秒，然后同时发起三个动作：

| 动作 | key | 实测 |
| --- | --- | --- |
| `get` 桶 01 | `1` | **3 µs** |
| `put` 同一个桶 | `200066` | **905 ms** |
| `put` 另一个桶（67） | `200000` | **29 µs** |

<figure>
  <img src="{{ '/assets/img/chm-bucket-lock.svg' | relative_url }}" alt="ConcurrentHashMap 的桶结构，以及同一个桶被锁住 900ms 时 get、同桶 put、异桶 put 的耗时">
  <figcaption>红框是这次被锁住的桶 01 头节点。同一个桶上，get 3 µs、put 905 ms；换到桶 67，put 只要 29 µs。</figcaption>
</figure>

905 ms 不是 CHM 的开销，是 holder 持锁的时长——put 在等锁。**三个数放在一起才说明问题：锁的是桶，不是表；读不参与这把锁。**

三个数怎么测的：holder 先 `synchronized (f)` 再 `countDown` 一个 latch，主线程等 latch 才发起动作，所以那个 905 ms 是从"锁已经被占住"开始算的。29 µs 那次落在空桶上，走的是 `casTabAt`，路径里没有任何 `synchronized`。

## 三、put 的三条路：CAS、synchronized(f)、MOVED

`putVal` 开头这几行把三条路都摆出来了：

```java
for (Node<K,V>[] tab = table;;) {
    Node<K,V> f; int n, i, fh;
    if (tab == null || (n = tab.length) == 0)
        tab = initTable();
    else if ((f = tabAt(tab, i = (n - 1) & hash)) == null) {
        if (casTabAt(tab, i, null,
                     new Node<K,V>(hash, key, value, null)))
            break;                   // no lock when adding to empty bin
    }
    else if ((fh = f.hash) == MOVED)
        tab = helpTransfer(tab, f);
    else {
        V oldVal = null;
        synchronized (f) {
```

第一条：桶是空的，没有对象可锁，直接把新节点 `CAS` 进去，失败就重来。
第二条：桶上的头节点标着 `MOVED`，说明这张表正在扩容，当前线程不干等，去帮忙搬（`helpTransfer`）。
第三条：桶里有东西，`synchronized (f)`，`f` 就是那个头节点。

**锁的粒度是一个桶。两个线程只要落进不同的桶，根本不会互相看见对方的锁。**

空桶那条 CAS 失败时，说明有人抢先一步，循环重来一次就行——这条路上没有互斥，只有一次比较交换。

顺带说一句，`put` 末尾会调 `addCount(1L, binCount)`，而 `binCount` 的值取决于走了哪条路：空桶 CAS 插入时它是 `0`，进了 `synchronized` 才从 `1` 开始数。这个细节下面会起大作用。

## 四、计数不抢一把锁：baseCount 加一圈 Cell

`put` 最后一行是 `addCount(1L, binCount)`。如果它底层是一个 `AtomicLong`，这一行立刻变成全表最热的点——所有线程都在这儿 CAS 同一个字段。CHM 的做法是把它摊开：

```java
private final void addCount(long x, int check) {
    CounterCell[] as; long b, s;
    if ((as = counterCells) != null ||
        !U.compareAndSwapLong(this, BASECOUNT, b = baseCount, s = b + x)) {
        CounterCell a; long v; int m;
        boolean uncontended = true;
        if (as == null || (m = as.length - 1) < 0 ||
            (a = as[ThreadLocalRandom.getProbe() & m]) == null ||
            !(uncontended =
              U.compareAndSwapLong(a, CELLVALUE, v = a.value, v + x))) {
            fullAddCount(x, uncontended);
            return;
        }
        if (check <= 1)
            return;
        s = sumCount();
    }
```

先试 `baseCount` 一次 CAS；失败或已经有 `counterCells`，就退到"自己那一格"——格子由 `ThreadLocalRandom.getProbe() & m` 选，基本每个线程固定一个，互不打扰。

10 线程 × 1000 次，摊开之后是这样：

```
sumCount()    = 10000   (baseCount=419, cells=9581)
counterCells: length 8 -> cell[0]=2801, cell[1]=2945, cell[2]=1200, cell[3]=1474,
                          cell[4]=102, cell[5]=437, cell[6]=622
```

419 落在 `baseCount`，9581 分成 7 格。总和 10000，和 `size()` 一致。

**"计数准确"不是靠一把大锁，是靠每个线程写自己的格子，读的时候再加起来。**

## 五、扩容：表长会落后于 size

先看一个构造器陷阱：

```
new ConcurrentHashMap<>()      -> 16
new ConcurrentHashMap<>(1)     -> 2
new ConcurrentHashMap<>(16)    -> 32
new ConcurrentHashMap<>(64)    -> 128
new ConcurrentHashMap<>(100)   -> 256
```

传 64 建出来 128，因为构造器先算 `64 + 64/2 + 1 = 97`，再取不小于 97 的 2 的幂。传 16 得 32、传 100 得 256 都是同一个算式。

阈值跟着表长走，是它的 0.75：8192 对应 6144，16384 对应 12288。

更值得看的是那句"10 线程跑完"：

```
expected puts = 10000, map.size() = 10000
table length  = 8192, sizeCtl = 6144
```

10000 个 key，表还停在 8192，阈值 6144 早就过了。连跑三次都是这个结果。我再补一次 `put`：

```
table length  = 16384, sizeCtl = 12288, size = 10001
```

表立刻翻倍。为什么最后一千次 put 没把它推过去，补一次就过去了？`addCount` 里有一行能解释一半：

```java
if (check <= 1)
    return;
```

`check` 就是 `putVal` 传进来的 `binCount`。落到空桶的 `put`，`binCount` 是 `0`，到这一行直接返回，**扩容判定根本没跑**。只有进了 `synchronized`、并且链长数到 2 以上的那些 `put`，才会往下走这段：

```java
if (check >= 0) {
    Node<K,V>[] tab, nt; int n, sc;
    while (s >= (long)(sc = sizeCtl) && (tab = table) != null &&
           (n = tab.length) < MAXIMUM_CAPACITY) {
```

至于最后到底是哪一次 `put` 把表推过去的，我没抓到那一刻的现场，所以只写观察到的两段：停下时表长 8192、补一次变 16384。

扩容本身也不是一个人干的。16 线程 × 20000 次 `put`，同时有个线程死循环读 `sizeCtl` 和表长：

```
[1] 16 threads x 20000 put = 320000 keys in 27 ms, size = 320000

[2] table length sampled (length -> samples)
    0 -> 866, 16 -> 4, 32 -> 3, 64 -> 7, 128 -> 17, 256 -> 19, 512 -> 68,
    1024 -> 12, 2048 -> 100, 4096 -> 95, 8192 -> 93, 32768 -> 1262,
    65536 -> 79, 131072 -> 65, 262144 -> 1630

[3] samples where sizeCtl was negative (a resize was in progress): 1800 of 4320
    sizeCtl = 0x80160002  low16 = 2  seen 58 times
    sizeCtl = 0x80150005  low16 = 5  seen 5 times
    sizeCtl = 0x80130009  low16 = 9  seen 24 times
```

4320 次采样里 1800 次 `sizeCtl` 是负数，也就是扩容正在进行。负数的高位是这张表的 resize stamp，低 16 位在 1 到 9 之间变。**同一个扩容过程里，参与搬桶的线程数在变，不止一个。** 表长采样里 16384 没抓到，因为它只存在了一小会儿。

**扩容进行时，读还能读到吗？** 这是"读不加锁"最该被追问的地方。先塞 1000 个固定的 key，然后 8 个线程往里灌 16 万个新 key，同时 4 个线程反复 `get` 那 1000 个老 key：

```
[1] preloaded 1000 keys, table length = 2048
[2] 8 writers x 20000 put, 4 readers x 50000 get (on the preloaded keys)
    total gets   = 200000
    get returned null = 0
    elapsed      = 27 ms
    final: size = 161000, table length = 131072
```

20 万次读，0 次返回 null，而这段时间表从 2048 翻到了 131072。`get` 遇到正在搬的桶会怎么处理？源码里就一个分支：头节点 `hash == MOVED` 时，交给 `ForwardingNode.find` 去新表里找。**读不阻塞扩容，扩容也不挡读。**

## 六、换一条路：值不在 ThreadLocal 里

`ThreadLocal` 这个对象本身几乎不存东西。`set` 就三行：

```java
public void set(T value) {
    Thread t = Thread.currentThread();
    ThreadLocalMap map = getMap(t);
    if (map != null)
        map.set(this, value);
    else
        createMap(t, value);
}
```

`getMap(t)` 返回的是 `t.threadLocals`——**值存在 `Thread` 对象的字段里，`ThreadLocal` 只是那把钥匙。**

我把 `tl-owner` 线程的 map 反射掏出来，`set` 完一个 8 MB 的数组之后：

```
[after set] thread [tl-owner] ThreadLocalMap: table length = 16
  slot 3: key = ThreadLocal alive, value = byte[8388608] (8 MB)
```

一个槽位，key 是我们的 `ThreadLocal`，value 是 8 MB。

## 七、泄漏：弱引用包的是 key

`ThreadLocalMap` 的 `Entry` 长这样：

```java
static class Entry extends WeakReference<ThreadLocal<?>> {
    /** The value associated with this ThreadLocal. */
    Object value;

    Entry(ThreadLocal<?> k, Object v) {
        super(k);
        value = v;
    }
}
```

`super(k)` 把 key 交给弱引用；`value` 是 Entry 自己的普通字段。**弱引用只包 key，包不住 value。**

把那个 `ThreadLocal` 引用置 null，`System.gc()` 三轮，再 dump 同一个线程：

```
[after 3 GC] thread [tl-owner] ThreadLocalMap: table length = 16
  slot 3: key = null (weak ref cleared), value = byte[8388608] (8 MB)
```

key 被回收了，8 MB 原地不动。引用链写出来就一句：

`Thread → threadLocals → Entry → value`

这条链上没有 `ThreadLocal`，所以钥匙丢了也带不走值。

<figure>
  <img src="{{ '/assets/img/threadlocal-leak.svg' | relative_url }}" alt="ThreadLocal 的引用链：Thread 到 value 全为强引用，Entry 到 key 是弱引用">
  <figcaption>同一份槽位 dump 的两次快照。上面 key 还活着，下面 key 变成 null，8 MB 的 value 两次都在。</figcaption>
</figure>

注意别说过头：key 变 null 的槽位叫"过期槽位"，`ThreadLocalMap` 在下一次 `set` / `remove` / `rehash` 扫到它时会清掉（`expungeStaleEntry`）。所以是延迟清理，不是永不清理。真正麻烦的是线程池里的线程不死，没人走到那次 `set` 上去。

延迟清理还有个细节：一次 `expungeStaleEntry` 清的是它扫过的那一段连续槽位，扫不到的地方就继续留着。线程活得越久，攒下来的旧槽位越多。

`remove` 能清哪一格？同一线程里再设一个，再删：

```
[before remove] slot 3: key = null (weak ref cleared), value = byte[8388608]
                slot 10: key = ThreadLocal alive, value = byte[8388608]
[after remove]  slot 3: key = null (weak ref cleared), value = byte[8388608]
```

`slot 10` 那一格干净消失了，先前漏下的 `slot 3` 还在。**`remove` 只负责自己那一格，不负责别人的历史。**

## 八、串值：比泄漏更疼的那种错

内存泄漏至少还看得见堆。这一节的错不报异常，直接给你错的数据。

单线程池，四个任务，都跑在 `pool-1-thread-1` 上：

```
task A on [pool-1-thread-1] set value, no remove
task B on [pool-1-thread-1] reads = task-A-value
task C on [pool-1-thread-1] set value
task C on [pool-1-thread-1] removed in finally
task D on [pool-1-thread-1] reads = null
```

<figure>
  <img src="{{ '/assets/img/pool-spill.svg' | relative_url }}" alt="单线程池里四个任务依次跑在同一条线程上，A 不 remove 导致 B 读到 A 的值">
  <figcaption>四个任务排在同一条线程上，`threadLocals` 跟着线程走，不跟着任务走。C 在 `finally` 里 `remove`，D 就读到 null。</figcaption>
</figure>

A 没删，B 就捡到了。**规矩只有一条：`set` 了就 `remove`，写在 `finally` 里。** 这不是洁癖，是"下一个任务不该看见我的上下文"。

链路里拿 ThreadLocal 存 traceId、用户身份这类东西，图的就是"改一处、各层都能读"。代价也在这里：请求结束没清，池里下一个请求读到的就是上一个人的身份；这种错不会抛异常，只会把日志和权限悄悄记到别人头上。所以要么把清理写进 `finally`，要么干脆用方法参数往下传——传得下去就别藏进线程里。

## 九、顺带一个细节：哈希按 0x61c88647 往前挪

`ThreadLocal` 的 hash 不是随机的，每 new 一个就加一个固定步长：

```java
private static final int HASH_INCREMENT = 0x61c88647;
```

设 6 个 `ThreadLocal`，把它们各自的 `threadLocalHashCode` 和最终落点打出来：

```
ThreadLocalMap table length = 16
tl0  hash=0xe8ea9f63  hash & 15 =  3  actual slot =  3
tl1  hash=0x4ab325aa  hash & 15 = 10  actual slot = 10
tl2  hash=0xac7babf1  hash & 15 =  1  actual slot =  1
tl3  hash=0x0e443238  hash & 15 =  8  actual slot =  8
tl4  hash=0x700cb87f  hash & 15 = 15  actual slot = 15
tl5  hash=0xd1d53ec6  hash & 15 =  6  actual slot =  6
```

6 个 key 的 `hash & 15` 没撞，落点和算出来的位置一致。取消掉之后再看这张 map：

```
slot 5:  key = ThreadLocal alive, value = Object[]
slot 7:  key = ThreadLocal alive, value = SoftReference
slot 14: key = ThreadLocal alive, value = SoftReference
```

剩下的这 3 个不是我们的——主线程里本来就有 JDK 自己的 `ThreadLocal`。**你 dump 出来的 map 往往不止你自己那几个，看槽位时别把它们算进来。**

## 十、两条路怎么选：一张表就够

| | ConcurrentHashMap | ThreadLocal |
| --- | --- | --- |
| 数据给谁看 | 所有线程看同一份 | 每个线程只看自己那份 |
| 安全靠什么 | 桶头 volatile 读 + 空桶 CAS + 锁桶头 | 不共享，天生没有竞争 |
| 代价 | 同桶写要排队（905 ms 那次） | 线程池里会串值；忘了 remove 会留下 8 MB |
| 典型用法 | 计数、缓存、共享状态 | 请求上下文、traceId、`SimpleDateFormat` |

一句话：**数据要跨线程看见，用 `ConcurrentHashMap`；只是本线程的上下文，用 `ThreadLocal`，并且 `finally` 里 `remove`。**

选错的后果很具体：拿 `ThreadLocal` 做计数，最后拿到的是每个线程各算各的几个数；拿一张共享 map 加锁做请求上下文，功能是对的，但所有请求排成一队。

## 最后，把这一轮按时间顺序串一遍

0. 10 个线程各 `put` 1000 次：落进空桶的走 `casTabAt`，落进非空桶的 `synchronized (f)`；`addCount` 把计数摊进 `baseCount` 和 `counterCells`，跑完 `size` 正好 10000。
1. 占住桶 01 头节点 900 ms：`get` 3 µs，同桶 `put` 905 ms，桶 67 的 `put` 29 µs。
2. 线程停下时表长 8192、`sizeCtl` 6144，而 `size` 已经是 10000；补一次 `put`，表翻到 16384。
3. 16 线程 32 万 key：4320 次采样里 1800 次 `sizeCtl` 为负，低 16 位在 1 到 9 之间变。
4. `ThreadLocal.set`：值写进 `Thread.threadLocals` 的 slot 3，8 MB。
5. 引用置 null 再 GC 三轮：`key = null`，8 MB 还在；`remove` 只清掉自己那一格。
6. 单线程池 A → B：B 读到 A 的值；C 在 `finally` 里 `remove` 后，D 读到 null。

三句话收尾：

- **`ConcurrentHashMap` 的锁在桶上，不在表上**；读靠 `volatile` 看见，空桶用 CAS，非空桶才 `synchronized`，所以同桶写会等、异桶写不会。
- **`ThreadLocal` 的值挂在 `Thread` 上，不在 `ThreadLocal` 上**；弱引用只包 key，key 没了 value 还在，所以既要 `remove`，又要小心线程被复用。
- **选型只看一件事：这份数据别人要不要看见。** 要，就共享并接受局部锁；不要，就各存一份并把清理写进 `finally`。

配套代码在 `code/chm-tl`，七个模式：

| 模式 | 看什么 | 命令 |
| --- | --- | --- |
| `read` | 桶结构与链长，锁桶头时三个动作的耗时 | `java -cp out SharedOrOwn read` |
| `grow` | 构造器传参与实际表长，10 线程计数，补一次 put 前后 | `java -cp out SharedOrOwn grow` |
| `resize` | 忙采样表长与 `sizeCtl`，看扩容正在进行的样本 | `java -cp out SharedOrOwn resize` |
| `readgrow` | 扩容进行时 20 万次 get 是否落空 | `java -cp out SharedOrOwn readgrow` |
| `own` | `ThreadLocalMap` 槽位：set / GC / remove 三段 | `java -cp out SharedOrOwn own` |
| `spill` | 单线程池四个任务，值怎么串 | `java -cp out SharedOrOwn spill` |
| `slots` | `0x61c88647` 步长与最终落点 | `java -cp out SharedOrOwn slots` |

想自己推一遍"这个场景该走哪条路、代价是什么"，这里有个[选路推演器]({{ '/demo/chm-tl/' | relative_url }})，选需求和线程来源，四列结论直接给，下面还有五道点一下就对答案的题。

边界说明：

- 读数来自本机 Oracle JDK 1.8.0_171、12 逻辑核，`-Xmx256m`（`resize` 用 `-Xmx512m`）。毫秒和微秒都会随核数与负载变，换机器要重跑。
- 所有结构读数靠反射读 `table` / `counterCells` / `threadLocals` 这类私有字段，JDK 9 之后模块封装收紧，这段代码不能直接搬过去跑。
- 905 ms 是 holder 持锁的时长，不是 CHM 的开销；`put` 同桶的等待取决于它发起时 holder 已经睡了多久，所以这个数只能看量级。
- `grow` 里"表长 8192、补一次 put 变 16384"是观察到的事实，具体由哪一次 put 触发没抓到现场，所以正文没有往下推。
- `resize` 的采样是忙循环，自己占一个核，4320 个样本只说明"扩容期间 `sizeCtl` 为负"这件事的频率，不代表精确时间分布。
- `own` 依赖 `System.gc()` 真的执行，跑的时候别让别的引用挂住那个 `ThreadLocal`；`slots` 里剩下的 3 个条目是 JDK 自己的，不是本次实验留下的。


