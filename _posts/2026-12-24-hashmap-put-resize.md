---
layout: default
title: HashMap 的三句「标准答案」，源码里都不是这么写的
description: 树化阈值 8 前面还有个 64、扩容到底会不会打乱顺序、扰动函数到底在干嘛——源码位置加本机实测，逐句拆。
date: 2026-12-24
tags: [java, hashmap, jdk]
---

「链表长度到 8 就转红黑树。」

这句话你在多少篇面经、多少篇「HashMap 详解」里见过？它是 `HashMap.java` 里 `TREEIFY_THRESHOLD = 8` 这个常量的简写版，简写到把另一个数吞掉了。我把 JDK 1.8.0_171 的源码翻出来，又在本机跑了一遍：**第 9 个冲突元素只把表从 16 扩到 32，第 10 个扩到 64，第 11 个才真的变成 `TreeNode`。**

背结论本身不亏，亏在你答完「8」之后，面试官追问一句「那你跑出来过吗」，或者「为什么我往 HashMap 里塞九个冲突元素，它没树化」。下面三句最常被抄错的结论，我逐句对源码、跑数字。

---

## 一、「到 8 就树化」——漏掉的 64 才是开关

**通行说法**：链表节点数到 8，转红黑树。

**源码位置**：`java.util.HashMap#treeifyBin`，JDK 8 第 755–758 行。

```java
final void treeifyBin(Node<K,V>[] tab, int hash) {
    int n, index; Node<K,V> e;
    if (tab == null || (n = tab.length) < MIN_TREEIFY_CAPACITY)
        resize();
    else if ((e = tab[index = (n - 1) & hash]) != null) {
        // ... 真正转成 TreeNode
```

`MIN_TREEIFY_CAPACITY` 在第 273 行定义成 64，官方注释写得很直白：

> The smallest table capacity for which bins may be treeified. (Otherwise the table is resized if too many nodes in a bin.) Should be at least 4 * TREEIFY_THRESHOLD to avoid conflicts between resizing and treeification thresholds.

也就是说，`treeifyBin` 进来先看表长：**不够 64 就 `resize()`，压根不树化**。作者自己解释了这个 4 倍关系的理由：让「扩容阈值」和「树化阈值」错开，别互相打架。

**本机数字**：用 `hashCode` 恒为 1 的 key，让所有元素落进同一个桶，每 `put` 一次反射读一次 `table.length` 和桶首节点的真实类型（代码在文末的配套目录里）。

```
put  size   table   bucket[1]    chainLen
1    1      16      Node         1
...
8    8      16      Node         8
9    9      32      Node         9
10   10     64      Node         10
11   11     64      TreeNode     11
```

看第 9 行：链上已经 8 个节点了，`treeifyBin` 确实被调用了，但它发现表长 16 不够 64，于是只扩容——桶里还是 8 个 `Node`。第 10 个元素同理，表长 32 还是不够，再扩一次到 64。到第 11 个才同时满足「链上有 8 个」和「表长 ≥ 64」，你才第一次看到 `TreeNode`。

**正确说法**：8 是「该考虑树化了」，64 是「允许树化」。两个数得一起说，只答 8 是半句话。更狠的一句：**默认容量 16、负载因子 0.75 的 `new HashMap<>()`，在你手里几乎永远走不到树化这条路**——因为在这之前，扩容早把冲突摊薄了。

---

## 二、「扩容会打乱顺序」——JDK 8 偏偏是保序的

**通行说法**：扩容会重新计算 hash、把元素重新散列，顺序就被打乱了。

**源码位置**：`HashMap#resize`，第 715 行开始搬链表，注释只有两个词：`// preserve order`。

```java
else { // preserve order
    Node<K,V> loHead = null, loTail = null;
    Node<K,V> hiHead = null, hiTail = null;
    Node<K,V> next;
    do {
        next = e.next;
        if ((e.hash & oldCap) == 0) {
            if (loTail == null) loHead = e;
            else loTail.next = e;
            loTail = e;
        }
        else {
            if (hiTail == null) hiHead = e;
            else hiTail.next = e;
            hiTail = e;
        }
    } while ((e = next) != null);
    if (loTail != null) { loTail.next = null; newTab[j] = loHead; }
    if (hiTail != null) { hiTail.next = null; newTab[j + oldCap] = hiHead; }
}
```

三件事同时发生：**不重算 hash**（`e.hash` 是现成的）；**只看一位**（`e.hash & oldCap`）；**尾插**（`loTail.next = e`，追加而不是插头）。所以一条链搬过去，相对顺序还是原来的。

只看一位为什么够？因为容量是 2 的幂，扩容后 mask 只多出最高那一位。这一位是 0，元素留在 `j`；是 1，搬到 `j + oldCap`。原文没有第三个去处。

**本机数字**：三个 hash 分别是 1 / 17 / 33 的 key，容量 16 时全落 1 号桶，故意逆序插入（33、1、17），再塞填充元素把 size 推过 12，触发扩容到 32。

```
insert order      : 33, 1, 17
table before resize: 16
bucket[1] chain    : Node(h33) -> Node(h1) -> Node(h17) -> null
iteration before   : [h33, h1, h17]

table after resize : 32
bucket[1] chain    : Node(h33) -> Node(h1) -> null
bucket[17] chain   : Node(h17) -> null
iteration after    : [h33, h1, h17]
```

`33 -> 1 -> 17` 拆成 `33 -> 1` 和 `17` 两条，`33` 和 `1` 的相对顺序没动，遍历出来的顺序也没动。注意 `33` 在 `1` 前面——那是插入顺序决定的，不是大小顺序，扩容只是没去动它。

**那「倒序」是哪来的？** JDK 7。它的 `transfer` 是这么搬的（jdk7u 源码）：

```java
while(null != e) {
    Entry<K,V> next = e.next;
    int i = indexFor(e.hash, newCapacity);
    e.next = newTable[i];
    newTable[i] = e;
    e = next;
}
```

`e.next = newTable[i]; newTable[i] = e;`——**头插**。同一条链按顺序遍历、逐个插到新表头部，结果必然整体反转。把上面实测那条 `[33, 1]` 套进这段逻辑，出来是 `[1, 33]`（配套代码里的 `jdk7Transfer` 就是照这段复现的，本机输出 `[1, 33]`）。

头插还留下一段著名的事故：两个线程同时扩容，一个线程把 `e.next` 指向了新表里的节点，另一个线程已经把顺序翻了过来，两个节点可以互相指着，链变成**环**。这之后 `get` 一个不存在的 key，就会在这个环里转到 CPU 100%。

**正确说法**：JDK 8 扩容保序，作者把 `// preserve order` 写在了注释里；倒序是 JDK 7 头插留下的记忆。顺带补一句必备的：**JDK 8 依然不是线程安全的**，它只是堵掉了成环这个最恶性的表现，并发 `put` 照样互相覆盖、`size` 照样不准。

---

## 三、「扰动函数是为了让 hash 更随机」——它是把丢掉的高位捡回来

**通行说法**：`h ^ (h >>> 16)` 是为了让 hash 更随机、减少碰撞。

**源码位置**：`HashMap#hash`，第 321–339 行，注释比方法本身长得多。

```java
/**
 * Computes key.hashCode() and spreads (XORs) higher bits of hash
 * to lower.  Because the table uses power-of-two masking, sets of
 * hashes that vary only in bits above the current mask will
 * always collide. (Among known examples are sets of Float keys
 * holding consecutive whole numbers in small tables.)  So we
 * apply a transform that spreads the impact of higher bits
 * downward. ...
 * to incorporate impact of the highest bits that would otherwise
 * never be used in index calculations because of table bounds.
 */
static final int hash(Object key) {
    int h;
    return (key == null) ? 0 : (h = key.hashCode()) ^ (h >>> 16);
}
```

关键词是 **`would otherwise never be used`**。取下标用的是 `(n - 1) & hash`，容量 16 时 mask 是 `0b1111`，只有低 4 位参与运算，其余 28 位白扔。扰动做的事是把高 16 位异或到低 16 位，让高位也影响落桶——**不是加随机性，是补信息**。

注释里还老老实实写了 tradeoff：「many common sets of hashes are already reasonably distributed (so don't benefit from spreading)」——常见 key 的 `hashCode` 本来散得就不错，扰动对它们没什么收益；真正救的是「只在 mask 之上的位有差异」的那类集合，官方举的例子是小表里的 `Float` 连续整数。

**本机数字**：1000 个 `i << 16` 的 int，低 16 位全是 0，只有高位带信息，容量按 16 算：

```
naive  (n-1)&h        : distinct buckets=1, max chain=1000
HashMap hash(h)^(h>>>16): distinct buckets=16, max chain=63
naive  bucket load    : [1000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
spread bucket load    : [62, 63, 63, 63, 63, 63, 63, 63, 63, 62, 62, 62, 62, 62, 62, 62]
```

朴素下标：1000 个元素全挤进 0 号桶，一条 1000 长的链。扰动之后：铺满 16 个桶，每个 62 到 63 个。同一批 key，同一次取模，差别只在有没有异或高 16 位。

再看一对具体样本，`1` 和 `65537`（`1 << 16 | 1`）：

```
table length = 16
bucket[0] = 65537=2   (key=65537, hashCode=65537, naive index=1)
bucket[1] = 1=1       (key=1,     hashCode=1,     naive index=1)
```

两个 key 的 `hashCode` 低 4 位完全一样，朴素下标都是 1，注定撞进同一个桶；经过扰动，`65537 ^ 1 = 65536`，低 4 位变成 0，落进 0 号桶，避开了。

**正确说法**：扰动不是「让 hash 更随机」，而是「让被 `(n-1)` 的 mask 丢掉的高位参与落桶」。说「减少碰撞」不算错，但没说清碰撞从哪来——碰撞的根源是 mask 太短，不是 `hashCode` 不够散。

---

## 三句话收口

1. **8 是「该树化了」，64 是「允许树化」。** 默认容量的表，你多半看不到树化，看到的是扩容。
2. **JDK 8 扩容保序**，`// preserve order` 写在源码里；倒序是 JDK 7 头插的遗产，成环事故也出在那儿。
3. **扰动是补高位，不是加随机。** 取下标只用低位，所以把高 16 位异或下来。

三条都指向同一个习惯：**面试答案里的每一个数字，都该能指出它在哪个文件的哪一行，以及在你机器上跑出来是什么样。** 背下来的结论经不起一次追问，跑过的结论经得起十次。

---

配套代码（三个可运行程序，含实测快照）：[code/hashmap-lab](https://github.com/castleKing1997/tech-blog/tree/main/code/hashmap-lab)。完整一课的讲解、落桶演算器和自测卡在 [Java 面试课 · 第 1 课：把 HashMap 的 put 讲成一条线](https://castleking1997.github.io/java-enhancement/lessons/0001-hashmap-put-and-resize.html)。

**边界说明**：实测环境为 Oracle JDK 1.8.0_171 / Windows；JDK 7 部分未在本机运行，是按 jdk7u 的 `HashMap#transfer` 源码复现的，代码里对应方法叫 `jdk7Transfer`。
