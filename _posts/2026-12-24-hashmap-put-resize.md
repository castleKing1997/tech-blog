---
layout: default
title: 一次 put 走完 HashMap：容量 16、阈值 12，为什么第 11 个元素才树化
description: 别背结论。跟一个 key 从 new HashMap() 走到红黑树，每一步都给源码入口和本机读数，顺便看那句流传最广的话在哪一步不成立。
date: 2026-12-24
tags: [java, hashmap, jdk]
---

先做个实验。

写 `new HashMap<>()`，往里塞 8 个 `hashCode` 恒为 1 的 key。

按那句流传最广的话，这会儿桶里该长出红黑树了。

跑一遍，还是 8 个 `Node`。

再塞一个，表从 16 扩到 32，桶里 9 个 `Node`。再塞，表到 64，还是链表。

第 11 个进去，`TreeNode` 才出现。

类似的还有几处：

- `new HashMap<>()` 之后，`table` 是 `null`，不是一张长度 16 的数组。
- 1000 个只差高位的 key，不加扰动会全挤进同一个桶，最长链 1000。
- 扩容搬链，JDK 8 保序，JDK 7 倒序，同一份数据搬出两个结果。

这些问题背结论是背不出来的，得看现场。

所以这篇不列知识点，只跟一次 `put` 走完全程：建表 → 算 hash → 落桶 → 冲突 → 扩容 → 搬链 → 树化 → 退化。每一步给三样东西：源码在哪个方法里、此刻对象内部长什么样、那句结论在这一步对不对。

先给框架：

1. **建表是懒的**，第一次 `put` 才 `resize()` 出 16 和 12。
2. **扰动不是加随机性**，是把被 `(n-1)&hash` 丢掉的高位捡回来。
3. **扩容有两个入口**，树化要「链上 8 个」和「表长 64」同时满足。

读数全部来自本机：Oracle JDK 1.8.0_171 / Windows，用反射读 `table`、`threshold`、桶首节点类型和链长。代码在文末 `code/hashmap-lab`，四个程序，`javac` + `java` 就能复现。

例子特意选得极小：一个 key、三个 key、十来个元素。只有小到这个程度，桶里的东西才能一行一行打出来看。

还有一点可以先说在前面：HashMap 里每个看着奇怪的写法，都在回答同一个问题——**怎么让取下标足够便宜，又尽量不撞**。带着这个问题往下看，那些 `if` 都不难懂。

---

## 第 0 步：`new HashMap<>()` 之后，表还不存在

构造器里没有数组。

`new HashMap<>()` 只记两个数：容量 16、负载因子 0.75。数组要等第一次 `put`。

`putVal` 进来第一段就是这个：

```java
if ((tab = table) == null || (n = tab.length) == 0)
    n = (tab = resize()).length;
```

`resize()` 在这里干的是「首次建表」：老表是 null，就按 `DEFAULT_INITIAL_CAPACITY` 建一张 16 的，阈值设成 `16 × 0.75 = 12`。

**跑一下**（`PutWalkthrough` 的 phase 1）：

```
put h1#1     hash=1     idx=1   size 0->1  table=16  thr=12   Node len=1: h1#1   <== table created (lazy)
```

一个元素、一张 16 的表、阈值 12。

到这一步为止，书上的说法都对。

---

## 第 1 步：算 hash，再算下标

`put` 的第一步不是找桶，是先把 `hashCode` 加工一遍：

```java
static final int hash(Object key) {
    int h;
    return (key == null) ? 0 : (h = key.hashCode()) ^ (h >>> 16);
}
```

然后才拿它取下标：`(n - 1) & hash`。

这一步经常被讲成「扰动函数让 hash 更随机」。源码注释写的是另一回事，两句关键：

> Because the table uses power-of-two masking, sets of hashes that vary only in bits above the current mask will always collide.

> to incorporate impact of the highest bits that would otherwise never be used in index calculations because of table bounds.

说人话：取下标用的是 `(n-1) & hash`，容量 16 时 mask 是 `0b1111`，**只有低 4 位参与运算，剩下 28 位白扔**。

所谓扰动，是把高 16 位异或到低 16 位，把原本会被丢掉的信息捡回来。

它不是加随机性，是补信息。

**跑一下**（`HashSpread`）：1000 个 `i << 16` 的整数，低 16 位全 0，只有高位有内容，容量按 16 算。

```
naive  (n-1)&h        : distinct buckets=1, max chain=1000
HashMap hash(h)^(h>>>16): distinct buckets=16, max chain=63
naive  bucket load    : [1000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
spread bucket load    : [62, 63, 63, 63, 63, 63, 63, 63, 63, 62, 62, 62, 62, 62, 62, 62]
```

同一批 key，同一次取模。不扰动，1000 个全挤进 0 号桶，一条 1000 长的链；扰动之后铺满 16 个桶，每个 62 到 63 个。

一对具体样本更直观。`1` 和 `65537`（也就是 `1 << 16 | 1`）：

```
table length = 16
bucket[0] = 65537=2   (key=65537, hashCode=65537, naive index=1)
bucket[1] = 1=1       (key=1,     hashCode=1,     naive index=1)
```

两个 `hashCode` 的低 4 位一模一样，朴素下标都是 1，注定撞一起。异或完 `65537 ^ 1 = 65536`，低 4 位变 0，落进 0 号桶，躲开了。

<figure>
  <img src="{{ '/assets/img/hashmap-hash-index.svg' | relative_url }}" alt="key 65537 的 hashCode 拆成高低 16 位，高位移到低位异或后低 4 位清零，落进 0 号桶；右边是不扰动时的落桶结果">
  <figcaption>同一个 hashCode，只补了一步高位异或，落桶就从 1 变成了 0。</figcaption>
</figure>

顺便说一句容量为什么必须是 2 的幂。

只有 2 的幂，`n-1` 的二进制才是连续的低位全 1，`&` 才等价于取模，还能用满每个桶。

也因为 `n-1` 是连续低位全 1，扩容后才可能「只看一位」就定去向——第 4 步要用这个前提。

---

## 第 2 步：桶空就放，不空就挂到链尾

拿到下标之后分三种情况：桶是空的，直接放一个 `Node`；桶里是链表，顺着 `next` 找；桶里已经是树，走 `putTreeVal`。

链表那段循环长这样，注意新节点挂在 `p.next` 上——**尾插**：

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

`binCount` 不是装饰。它就是第 5 步那个「到 8 就检查树化」的计数器，先记住。

**跑一下**（phase 2，三个 key 的 hash 在容量 16 下都落 1 号桶）：

```
put h17#2    hash=17    idx=1   size 1->2  table=16  thr=12   Node len=2: h1#1 -> h17#2
put h33#3    hash=33    idx=1   size 2->3  table=16  thr=12   Node len=3: h1#1 -> h17#2 -> h33#3
```

链上的顺序就是插入顺序。

这条链以后会决定遍历顺序，也决定第 4 步扩容时的拆分结果。

同在这个方法里还有两个钩子：`onlyIfAbsent` 决定这次是 `put` 还是 `putIfAbsent`（找到 key 也不覆盖）；末尾的 `afterNodeAccess(e)` / `afterNodeInsertion(evict)` 是留给 `LinkedHashMap` 维护双向链表的，`HashMap` 里是空实现。

这也是 `LinkedHashMap` 不用自己重写 `put` 的原因。

---

## 第 3 步：size 过了阈值，才扩容

放完元素、`++size`，然后一句判断：

```java
if (++size > threshold)
    resize();
```

注意是 **`>`**，不是 `>=`。阈值是「容量 × 0.75」，所以 16 的表，第 13 个元素进来时（`size` 从 12 变 13，`13 > 12`）才扩容。

**跑一下**（phase 3，塞进 10 个互不冲突的填充 key）：

```
put h11#111  hash=11    idx=11  size 11->12  table=16  thr=12   Node len=1: h11#111
put h12#112  hash=12    idx=12  size 12->13  table=32  thr=24   Node len=1: h12#112   <== resize 16 -> 32
```

`table` 翻倍到 32，`thr` 跟着翻倍到 24。

到这一步，「到 0.75 就扩容」是对的——但只是**两个**扩容入口里的一个，另一个在第 5 步。

你可能要问：为什么偏偏是 0.75？

源码里只给了一句话，说这是个时间与空间的折中：太低浪费数组，太高冲突变多、链表变长。

真正该记住的是它的另一半：**阈值只是判断依据之一，不是唯一开关。**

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

三件事同时发生：**不重算 hash**（`e.hash` 现成的）、**只看一位**（`e.hash & oldCap`）、**尾插**（`loTail.next = e`）。

所以一条链搬过去，相对顺序还是原来的。

只看一位为什么够？容量翻倍，mask 只多出最高那一位。这一位是 0 就留 `j`，是 1 就去 `j + oldCap`，没有第三个去处。

**跑一下**（phase 4，扩容后回头看原来那条 `h1 -> h17 -> h33`）：

```
bucket[1]  : Node len=2: h1#1 -> h33#3
bucket[17] : Node len=1: h17#2
table=32 threshold=24
```

一条链拆成两条：`1` 和 `33` 留在 1 号桶（相对顺序没变），`17` 搬到 17 号桶。

<figure>
  <img src="{{ '/assets/img/hashmap-resize-split.svg' | relative_url }}" alt="bucket[1] 上 h1、h17、h33 三条链，按 e.hash & oldCap 这一位分成两支：等于 0 留在 bucket[1] 且顺序不变，等于 16 搬到 bucket[17]">
  <figcaption>判据只有一位，去处分两条；原来 h1 → h17 → h33 的顺序，搬完还是 h1 → h33。</figcaption>
</figure>

**「扩容不打乱顺序」不是巧合，是写法决定的。**

那「扩容会倒序」这个说法哪来的？JDK 7。它的 `transfer` 是这么搬的：

```java
while(null != e) {
    Entry<K,V> next = e.next;
    int i = indexFor(e.hash, newCapacity);
    e.next = newTable[i];
    newTable[i] = e;
    e = next;
}
```

`e.next = newTable[i]; newTable[i] = e;` 是**头插**。一条链顺着遍历、逐个插到新表头部，结果必然整体反转。

同一条 `[33, 1]`，JDK 7 搬完是 `[1, 33]`；JDK 8 搬完还是 `[33, 1]`。`ResizeOrder` 里的 `jdk7Transfer` 就是照这段复现的，本机输出 `[1, 33]`。

头插还留下一段事故：两个线程同时扩容，一个把 `e.next` 指向新表节点，另一个已经把顺序翻过来，两个节点就能互相指着，链成环。此后 `get` 一个不存在的 key，会在环里转到 CPU 100%。

JDK 8 换尾插，成环这条路堵死了。

**但它依然不是线程安全的**——并发 `put` 照样互相覆盖，`size` 照样不准。

---

## 第 5 步：桶里挤到 8，先扩容，不是先树化

回到第 2 步那个 `binCount`。链上元素到 8，`treeifyBin` 被调用——但它进门第一件事不是转树：

```java
final void treeifyBin(Node<K,V>[] tab, int hash) {
    int n, index; Node<K,V> e;
    if (tab == null || (n = tab.length) < MIN_TREEIFY_CAPACITY)
        resize();
    else if ((e = tab[index = (n - 1) & hash]) != null) {
        // 这里才真正转 TreeNode
```

`MIN_TREEIFY_CAPACITY` 是 64。注释里解释了为什么是 64：

> Should be at least 4 * TREEIFY_THRESHOLD to avoid conflicts between resizing and treeification thresholds.

**跑一下**（`TreeifyGate`，`hashCode` 恒为 1 的 key，全落同一个桶）：

```
put  size   table   bucket[1]    chainLen
8    8      16      Node         8
9    9      32      Node         9
10   10     64      Node         10
11   11     64      TreeNode     11
```

第 9 个元素进来时，链上已经 8 个，`treeifyBin` 确实被调用了。但表长 16 不够 64，于是它只做了一次扩容，桶里还是 9 个 `Node`。

第 10 个再来，表长 32 依然不够，再扩一次到 64。

**第 11 个才同时满足「链上有 8 个」和「表长 ≥ 64」，你才第一次看到 `TreeNode`。**

这就是第二个扩容入口：不是 `size > threshold`，而是「某个桶挤到 8、但表还太小」。

<figure>
  <img src="{{ '/assets/img/hashmap-resize-entries.svg' | relative_url }}" alt="扩容的两个入口（size 超过阈值、桶里链到 8 但表长不足 64）汇到同一个 resize；链 ≥ 8 且表长 ≥ 64 才真正树化">
  <figcaption>两条判断走的是同一个 `resize()`；树化要等表本身长到 64 之后。</figcaption>
</figure>

也正因为有这条，默认容量 16 的表上你几乎看不到树化——真挤到 8 个，扩容先把冲突摊薄了。

树化之后会退化吗？会。`remove` 时树太小就退回链表：

```
remove size   table   bucket[1]    len
7      6      64      TreeNode     6
6      5      64      Node         5
```

树里剩 6 个节点时要删到 5 个，就退回 `Node`。

`UNTREEIFY_THRESHOLD = 6` 和 `TREEIFY_THRESHOLD = 8` 之间差一格，留的就是这个缓冲：避免在第 8 个节点上反复增删，来回「树化—退化」地抖。

---

## 最后，把这条线收一下

一次 `map.put(k, v)` 的完整行程：

1. `putVal` 进来，`table` 还是 null → `resize()` 建表，容量 16、阈值 12
2. `hash(k)`：`hashCode` 异或自身右移 16 位，把高位补进低位
3. 取下标：`(n - 1) & hash`
4. 桶空 → 直接放新 `Node`
5. 桶非空 → 顺着 `next` 找：同 key 就按 `onlyIfAbsent` 决定覆不覆盖，没找到就尾插
6. 插入时数 `binCount`：到 8 就 `treeifyBin`，但它先看表长够不够 64，不够只扩容
7. `++size`：`size > threshold` 就 `resize()`，容量和阈值一起翻倍
8. `resize()` 搬数据：每条链只看 `e.hash & oldCap` 一位，0 留 `j`、1 去 `j + oldCap`，尾插保序
9. 树化之后 `remove` 到只剩 6 个，退回链表

压成三句话：

- **建表靠第一次 put**，容量 16、阈值 12。
- **扰动是补高位**，因为 `(n-1)&hash` 只吃低位；落桶靠这一位与运算，冲突尾插。
- **扩容两个入口**：`size > threshold`，以及桶挤到 8 但表还不够 64；树化要 8 和 64 同时满足，退化在 6。

走完这六步再看那几句结论，你会发现它们各自都对，只是都对在某个前提上：说「8 就树化」的前提是表已经有 64，说「到 0.75 扩容」的前提是没人往一个桶里硬塞。

前提一换，结论就得改口。

---

## 配套代码

四个程序，都在 `code/hashmap-lab`，编译运行方式见那里的 README：

| 程序 | 跟的是哪一段 |
|---|---|
| `PutWalkthrough` | 建表 → 落桶 → 冲突 → 阈值扩容 → 搬链，一步一行读数 |
| `TreeifyGate` | 桶挤到 8 时的扩容与树化，以及 `remove` 到 6 的退化 |
| `ResizeOrder` | 一次扩容前后，链怎么拆、顺序怎么保；附 JDK 7 头插复现 |
| `HashSpread` | 扰动前后，1000 个高位 key 的落桶分布 |

不想开 JDK 的话，[落桶演算器与自测题]({{ '/demo/hashmap-bucket/' | relative_url }})在浏览器里就能手算 hash → 桶号 → 扩容去向，附五道可以直接对答案的选择题。

**边界说明**：实测环境 Oracle JDK 1.8.0_171 / Windows；JDK 7 那部分是照 jdk7u 的 `HashMap#transfer` 源码复现的，没有在本机真跑一个 JDK 7，代码里对应方法叫 `jdk7Transfer`。
