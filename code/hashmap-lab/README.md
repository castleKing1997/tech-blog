# hashmap-lab

配套代码：验证《HashMap 的三句「标准答案」，源码里都不是这么写的》里的三个结论。

环境：JDK 8（实测用 1.8.0_171），无第三方依赖，全部用反射读 `HashMap` 的私有字段。

## 跑法

```bash
javac -encoding UTF-8 -d build TreeifyGate.java ResizeOrder.java HashSpread.java
java -cp build TreeifyGate
java -cp build ResizeOrder
java -cp build HashSpread
```

## 三个实验各自证明什么

| 程序 | 做法 | 结论 |
|---|---|---|
| `TreeifyGate` | `hashCode` 恒为 1 的 key，逐个 put，反射读 `table.length` 与桶首节点类型 | 9 个冲突元素只把表扩到 32，10 个扩到 64，第 11 个才变 `TreeNode` |
| `ResizeOrder` | hash 1 / 17 / 33 三个 key 逆序插入，凑满阈值触发扩容 | 扩容后 lo 链 `33 -> 1` 相对顺序不变，`17` 搬到 `j + oldCap`；对照 JDK 7 `transfer` 头插会变成 `1 -> 33` |
| `HashSpread` | 1000 个 `i << 16` 的 int，比较朴素下标 `(n-1)&h` 与 `h ^ (h >>> 16)` | 朴素下标全挤 1 个桶（最长链 1000），扰动后铺满 16 个桶（最长链 63） |

## 实测快照（1.8.0_171 / Windows）

```
put  size   table   bucket[1]    chainLen
9    9      32      Node         9
10   10     64      Node         10
11   11     64      TreeNode     11
```

```
table before resize: 16
bucket[1] chain    : Node(h33) -> Node(h1) -> Node(h17) -> null
table after resize : 32
bucket[1] chain    : Node(h33) -> Node(h1) -> null
bucket[17] chain   : Node(h17) -> null
```

```
keys = i<<16, i=1..1000, table cap=16
naive  (n-1)&h        : distinct buckets=1, max chain=1000
HashMap hash(h)^(h>>>16): distinct buckets=16, max chain=63
```
