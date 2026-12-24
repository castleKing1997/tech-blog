# hashmap-lab

配套代码：《一次 put 走完 HashMap：容量 16、阈值 12，为什么第 11 个元素才树化》。

环境：JDK 8（实测用 1.8.0_171），无第三方依赖，全部用反射读 `HashMap` 的私有字段。

## 跑法

```bash
javac -encoding UTF-8 -d build PutWalkthrough.java TreeifyGate.java ResizeOrder.java HashSpread.java
java -cp build PutWalkthrough
java -cp build TreeifyGate
java -cp build ResizeOrder
java -cp build HashSpread
```

## 四个实验各自跟哪一段

| 程序 | 做法 | 结论 |
|---|---|---|
| `PutWalkthrough` | 首个 put 建表，三个 key 落同一桶，再用填充 key 推过阈值 | `table=16 thr=12` 起步；第 13 个元素触发 `16 → 32`；扩容后 `1 -> 33` 留 1 号桶、`17` 搬到 17 号桶 |
| `TreeifyGate` | `hashCode` 恒为 1 的 key 逐个 put，再逐个 remove | 9 个冲突元素只把表扩到 32，10 个扩到 64，第 11 个才变 `TreeNode`；删到 5 个退回 `Node` |
| `ResizeOrder` | hash 1 / 17 / 33 三个 key 逆序插入，凑满阈值触发扩容 | 扩容后 lo 链 `33 -> 1` 相对顺序不变；对照 JDK 7 `transfer` 头插会变成 `1 -> 33` |
| `HashSpread` | 1000 个 `i << 16` 的 int，比较朴素下标与扰动后的下标 | 朴素下标全挤 1 个桶（最长链 1000），扰动后铺满 16 个桶（最长链 63） |

输出标签用英文，避免 Windows 控制台按 GBK 解码出现乱码；源码注释是中文。

## 实测快照（1.8.0_171 / Windows）

```
put h1#1     hash=1     idx=1   size 0->1  table=16  thr=12   Node len=1: h1#1   <== table created (lazy)
put h12#112  hash=12    idx=12  size 12->13  table=32  thr=24   Node len=1: h12#112   <== resize 16 -> 32
bucket[1]  : Node len=2: h1#1 -> h33#3
bucket[17] : Node len=1: h17#2
```

```
put  size   table   bucket[1]    chainLen
9    9      32      Node         9
10   10     64      Node         10
11   11     64      TreeNode     11
```

```
remove size   table   bucket[1]    len
7      6      64      TreeNode     6
6      5      64      Node         5
```

```
keys = i<<16, i=1..1000, table cap=16
naive  (n-1)&h        : distinct buckets=1, max chain=1000
HashMap hash(h)^(h>>>16): distinct buckets=16, max chain=63
```

