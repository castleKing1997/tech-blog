---
layout: default
title: 一次 put 走完 HashMap：建表、落桶、扩容、树化，六步全部跑出来
description: 不背结论。跟着一个 key 从 new HashMap() 走到红黑树，每一步都给源码入口和本机读数，JDK 8 上原样可复现。
date: 2026-12-24
tags: [java, hashmap, jdk]
---

讲 HashMap 的文章很多，多数是「先说结论，再补一段源码」。这篇反过来：**只跟一次 `put`**，从表还没建立开始，一直走到桶里长出一棵红黑树。每一步都回答三个问题——源码在哪个方法里、此刻对象内部长什么样、你背的那句结论在这一步对不对。

所有读数都是本机跑出来的：Oracle JDK 1.8.0_171 / Windows，用反射读 `table`、`threshold`、桶首节点类型和链长。代码在文末的 `code/hashmap-lab`，四个程序，`javac` 加 `java` 就能复现。

<div class="tldr" markdown="1">

**60 秒版**

一次 `put` 的全部行程：建表 → 算 hash → 落桶 → 尾插 → 到阈值或桶挤爆时扩容 → 树化；反方向删除到 6，树退回链表。

| 数字 | 是什么 | 在第几步能看到 |
|---|---|---|
| 16 / 12 | 默认容量 / 阈值（16 × 0.75） | 第 0 步，首个 `put` 才建表 |
| 8 | 桶内节点到 8，开始**检查**树化 | 第 5 步，`treeifyBin` 被调用 |
| 64 | 表长够 64 才**允许**树化 | 第 5 步，不够就只扩容 |
| 6 | 树里只剩 6 个，删除后退回链表 | 第 5 步，`remove` 实测 |

一句话记：**8 是「该看树了」，64 是「能种树」，6 是「树倒了」**；扩容有两个入口——`size > threshold`，以及「桶挤到 8 但表还小」。

</div>

先给全景，后面一节一节走：

| 阶段 | 源码入口 | 面经里的常见说法 | 本机读数 |
|---|---|---|---|
| 0 建表 | `putVal` → `resize` | 「默认容量 16」 | 第一次 `put` 才建表，`table=16`、`thr=12` |
| 1 算 hash | `hash(Object)` | 「扰动让 hash 更随机」 | 1000 个只差高位的 key：不扰动全挤 1 个桶 |
| 2 落桶与冲突 | `putVal` 的桶内循环 | 「冲突挂链表」 | `h1 -> h17 -> h33`，尾插，顺序等于插入序 |
| 3 阈值扩容 | `putVal` 末尾 `++size > threshold` | 「到 0.75 就扩容」 | 第 13 个元素触发 `16 → 32`，`thr 12 → 24` |
| 4 搬链 | `resize` 的 lo/hi 拆分 | 「扩容会打乱顺序」 | `1 -> 33` 顺序不动，`17` 搬到 17 号桶 |
| 5 树化 | `treeifyBin` | 「链表到 8 变红黑树」 | 第 9、10 个只扩容，**第 11 个**才变 `TreeNode`；删到 6 又退回链表 |

---

## 第 0 步：`new HashMap<>()` 之后，表还不存在

很多人以为构造器里就把数组建好了。没有。`new HashMap<>()` 只记下两个数：容量 16、负载因子 0.75，真正的数组要等第一次 `put`。

`putVal` 一进来的第一段就是这个：

```java
if ((tab = table) == null || (n = tab.length) == 0)
    n = (tab = resize()).length;
```

`resize()` 在这里承担了「首次建表」的活：老表是 null，就按 `DEFAULT_INITIAL_CAPACITY` 建一张 16 的，阈值设成 `16 × 0.75 = 12`。

**跑一下**（`PutWalkthrough` 的 phase 1）：

```
put h1#1     hash=1     idx=1   size 0->1  table=16  thr=12   Node len=1: h1#1   <== table created (lazy)
```

一个元素、一张 16 的表、阈值 12。到这一步为止，书上的说法都对。

---

## 第 1 步：算 hash，再算下标

`put` 的第一步不是找桶，是先把 `hashCode` 加工一遍：

```java
static final int hash(Object key) {
    int h;
    return (key == null) ? 0 : (h = key.hashCode()) ^ (h >>> 16);
}
```

然后才用它取下标：`(n - 1) & hash`。

这一步最容易被讲成「扰动函数是为了让 hash 更随机」。源码注释里写的是另一回事，两句关键：

> Because the table uses power-of-two masking, sets of hashes that vary only in bits above the current mask will always collide.

> to incorporate impact of the highest bits that would otherwise never be used in index calculations because of table bounds.

翻译成人话：取下标用的是 `(n-1) & hash`，容量 16 时 mask 是 `0b1111`，**只有低 4 位参与运算，剩下 28 位白扔**。所谓扰动，是把高 16 位异或到低 16 位，把被丢掉的信息捡回来。它不是加随机性，是补信息。

**跑一下**（`HashSpread`）：1000 个 `i << 16` 的整数，低 16 位全 0、只有高位有内容，容量按 16 算：

```
naive  (n-1)&h        : distinct buckets=1, max chain=1000
HashMap hash(h)^(h>>>16): distinct buckets=16, max chain=63
naive  bucket load    : [1000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
spread bucket load    : [62, 63, 63, 63, 63, 63, 63, 63, 63, 62, 62, 62, 62, 62, 62, 62]
```

同一批 key，同一次取模：不扰动，1000 个全挤进 0 号桶，一条 1000 长的链；扰动之后铺满 16 个桶，每个 62 到 63 个。

一对具体样本更直观——`1` 和 `65537`（即 `1 << 16 | 1`）：

```
table length = 16
bucket[0] = 65537=2   (key=65537, hashCode=65537, naive index=1)
bucket[1] = 1=1       (key=1,     hashCode=1,     naive index=1)
```

两个 `hashCode` 的低 4 位一模一样，朴素下标都是 1，注定撞一起；异或完 `65537 ^ 1 = 65536`，低 4 位变 0，落进 0 号桶，避开了。

顺带解释一句为什么容量必须是 2 的幂：只有 2 的幂，`n-1` 的二进制才是全 1，`&` 才等价于取模且能用满每个桶；也正因为 `n-1` 是连续的低位全 1，扩容后才可能「只看一位」就定去向——第 4 步会用到这个前提。

---

## 第 2 步：桶空着就放，不空就挂到链尾

`putVal` 拿到下标之后，分三种情况：桶是空的，直接放一个 `Node`；桶里是链表，顺着 `next` 找；桶里已经是树，走 `putTreeVal`。

链表那段循环长这样，注意新节点是挂在 `p.next` 上——**尾插**：

```java
for (int binCount = 0; ; ++binCount) {
    if ((e = p.next) == null) {
        p.next = newNode(hash, key, value, null);
        if (binCount >= TREEIFY_THRESHOLD - 1) // -1 for 1st
            treeifyBin(tab, hash);
        break;
    }
    ...
}
```

`binCount` 这个计数器不是装饰：它就是给第 5 步那个「到 8 就检查树化」用的，先记住它。

**跑一下**（`PutWalkthrough` 的 phase 2，三个 key 的 hash 在容量 16 下都落 1 号桶）：

```
put h17#2    hash=17    idx=1   size 1->2  table=16  thr=12   Node len=2: h1#1 -> h17#2
put h33#3    hash=33    idx=1   size 2->3  table=16  thr=12   Node len=3: h1#1 -> h17#2 -> h33#3
```

链上的顺序就是插入顺序。这条链以后会决定遍历顺序，也决定第 4 步扩容时的拆分结果。

顺便说两个同在这个方法里的钩子：`onlyIfAbsent` 决定这次是 `put` 还是 `putIfAbsent`（找到了 key 也不覆盖）；末尾的 `afterNodeAccess(e)` / `afterNodeInsertion(evict)` 是留给 `LinkedHashMap` 维护双向链表的钩子，`HashMap` 里是空实现。这也是为什么 `LinkedHashMap` 不用自己重写 `put`。

---

## 第 3 步：size 过了阈值，才扩容

放完元素、`++size`，然后一句判断：

```java
if (++size > threshold)
    resize();
```

注意是 **`>`**，不是 `>=`，而且阈值是「容量 × 0.75」——所以 16 的表，第 13 个元素进来时（`size` 从 12 变 13，`13 > 12`）才扩容。

**跑一下**（phase 3，往里塞 10 个互不冲突的填充 key）：

```
put h11#111  hash=11    idx=11  size 11->12  table=16  thr=12   Node len=1: h11#111
put h12#112  hash=12    idx=12  size 12->13  table=32  thr=24   Node len=1: h12#112   <== resize 16 -> 32
```

`table` 翻倍到 32，`thr` 跟着翻倍到 24。到这一步，「到 0.75 扩容」这个说法是对的——但只是**两个**扩容入口中的一个，另一个在第 5 步。

---

## 第 4 步：扩容怎么搬，为什么搬完顺序没乱

`resize()` 里搬链表那段，注释只有两个词：`// preserve order`。

```java
else { // preserve order
    Node<K,V> loHead = null, loTail = null;
    Node<K,V> hiHead = null, hiTail = null;
    Node<K,V> next;
    do {
        next = e.next;
        if ((e.hash & oldCap) == 0) {          // 这一位是 0，留在原位置
            if (loTail == null) loHead = e;
            else loTail.next = e;
            loTail = e;
        }
        else {                                 // 这一位是 1，搬到 j + oldCap
            if (hiTail == null) hiHead = e;
            else hiTail.next = e;
            hiTail = e;
        }
    } while ((e = next) != null);
    if (loTail != null) { loTail.next = null; newTab[j] = loHead; }
    if (hiTail != null) { hiTail.next = null; newTab[j + oldCap] = hiHead; }
}
```

三件事同时发生：**不重算 hash**（`e.hash` 是现成的）、**只看一位**（`e.hash & oldCap`）、**尾插**（`loTail.next = e`）。所以一条链搬过去，相对顺序还是原来的。

只看一位为什么够？容量翻倍，mask 只多出最高那一位。这一位是 0，元素留在 `j`；是 1，搬到 `j + oldCap`。没有第三个去处。

**跑一下**（phase 4，扩容后回头看原来那条 `h1 -> h17 -> h33`）：

```
bucket[1]  : Node len=2: h1#1 -> h33#3
bucket[17] : Node len=1: h17#2
table=32 threshold=24
```

原来一条链拆成两条：`1` 和 `33` 留在 1 号桶（相对顺序没变），`17` 搬到 17 号桶。这就是「扩容不打乱顺序」的完整机制——不是巧合，是写法决定的。

**那「扩容会倒序」是哪来的？** JDK 7。它的 `transfer` 是这么搬的：

```java
while(null != e) {
    Entry<K,V> next = e.next;
    int i = indexFor(e.hash, newCapacity);
    e.next = newTable[i];
    newTable[i] = e;
    e = next;
}
```

`e.next = newTable[i]; newTable[i] = e;` 是**头插**：一条链顺着遍历、逐个插到新表头部，结果必然整体反转。同一条 `[33, 1]`，JDK 7 搬完是 `[1, 33]`；JDK 8 搬完还是 `[33, 1]`（`ResizeOrder` 里的 `jdk7Transfer` 就是照这段复现的，本机输出 `[1, 33]`）。

头插还留下一段著名事故：两个线程同时扩容，一个线程把 `e.next` 指向新表节点，另一个线程已经把顺序翻过来，两个节点就能互相指着，链变成**环**，此后 `get` 一个不存在的 key 会在环里转到 CPU 100%。JDK 8 换尾插，成环这条路堵死了——但**它依然不是线程安全的**，并发 `put` 照样互相覆盖、`size` 照样不准。

---

## 第 5 步：桶里挤到 8，先扩容，不是先树化

回到第 2 步那个 `binCount`。链上元素到 8 时，`treeifyBin` 被调用——但它进门第一件事不是转树：

```java
final void treeifyBin(Node<K,V>[] tab, int hash) {
    int n, index; Node<K,V> e;
    if (tab == null || (n = tab.length) < MIN_TREEIFY_CAPACITY)
        resize();
    else if ((e = tab[index = (n - 1) & hash]) != null) {
        // 这里才真正转 TreeNode
```

`MIN_TREEIFY_CAPACITY` 是 64，注释里还解释了为什么是 64：

> Should be at least 4 * TREEIFY_THRESHOLD to avoid conflicts between resizing and treeification thresholds.

**跑一下**（`TreeifyGate`，`hashCode` 恒为 1 的 key，全部落同一个桶）：

```
put  size   table   bucket[1]    chainLen
8    8      16      Node         8
9    9      32      Node         9
10   10     64      Node         10
11   11     64      TreeNode     11
```

第 9 个元素进来时，链上已经 8 个，`treeifyBin` 确实被调用了；但表长 16 不够 64，于是它只做了一次扩容，桶里还是 9 个 `Node`。第 10 个再来，表长 32 依然不够，再扩一次到 64。**第 11 个才同时满足「链上有 8 个」和「表长 ≥ 64」，你才第一次看到 `TreeNode`。**

这就是第二个扩容入口：不是 `size > threshold`，而是「某个桶挤到 8、但表还太小」。也正因为有这条，默认容量 16 的表上你几乎看不到树化——真挤到 8 个，扩容先把冲突摊薄了。

树化之后会退化吗？会。`remove` 时树太小就退回链表，实测：

```
remove size   table   bucket[1]    len
7      6      64      TreeNode     6
6      5      64      Node         5
```

树里剩 6 个节点时要删到 5 个，就退回 `Node` 了。`UNTREEIFY_THRESHOLD = 6` 与 `TREEIFY_THRESHOLD = 8` 之间差一格，留的就是这个缓冲：避免在第 8 个节点上反复增删导致「树化—退化」来回抖。

---

## 把六步串成一条时间线

一次 `map.put(k, v)` 的完整行程：

1. `putVal` 进来，`table` 还是 null → `resize()` 建表，容量 16、阈值 12
2. `hash(k)`：`hashCode` 异或自身右移 16 位，把高位补进低位
3. 取下标：`(n - 1) & hash`
4. 桶空 → 直接放新 `Node`
5. 桶非空 → 顺着 `next` 找：找到相同 key 就按 `onlyIfAbsent` 决定覆不覆盖；没找到就尾插一个新节点
6. 插入过程中数 `binCount`：到 8 就 `treeifyBin`，但它先看表长够不够 64——不够就只扩容
7. `++size`：`size > threshold` 就 `resize()`，容量和阈值一起翻倍
8. `resize()` 搬数据：每条链只看 `e.hash & oldCap` 一位，为 0 留 `j`、为 1 去 `j + oldCap`，尾插保序
9. 树化后如果 `remove` 到只剩 6 个，退回链表

背的时候压成三句：

- **建表靠第一次 put，容量 16、阈值 12。**
- **算 hash 是为了补高位（`(n-1)&hash` 只吃低位），落桶靠 `(n-1)&hash`，冲突尾插。**
- **两个扩容入口：`size > threshold`，以及桶挤到 8 但表还不够 64；树化要 8 和 64 同时满足，退化在 6。**

---

## 配套代码

四个程序，都在 `code/hashmap-lab`，编译运行方式见那里的 README：

| 程序 | 跟的是哪一段 |
|---|---|
| `PutWalkthrough` | 建表 → 落桶 → 冲突 → 阈值扩容 → 搬链，一步一行读数 |
| `TreeifyGate` | 桶挤到 8 时的扩容与树化，以及 `remove` 到 6 的退化 |
| `ResizeOrder` | 一次扩容前后，链怎么拆、顺序怎么保；附 JDK 7 头插复现 |
| `HashSpread` | 扰动前后，1000 个高位 key 的落桶分布 |

完整一课的讲解、落桶演算器和自测卡在 [Java 面试课 · 第 1 课：把 HashMap 的 put 讲成一条线](https://castleking1997.github.io/java-enhancement/lessons/0001-hashmap-put-resize.html)。

**边界说明**：实测环境 Oracle JDK 1.8.0_171 / Windows；JDK 7 那部分是照 jdk7u 的 `HashMap#transfer` 源码复现的，没有在本机真跑一个 JDK 7，代码里对应方法叫 `jdk7Transfer`。
