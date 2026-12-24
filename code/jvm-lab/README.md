# jvm-lab

跟着一篇博文走 JVM 内存与回收的实验：一个对象从 `new` 落 Eden，到四种 OOM 各报一句话。

文章：`_posts/2026-12-24-jvm-memory-and-gc.md`

## 怎么跑

需要 JDK 8（本仓库实测用 Oracle JDK 1.8.0_171），`javac` / `java` 在 PATH 里就行：

```
javac -encoding UTF-8 -d out JvmLab.java
```

控制台输出全是英文，因为 Windows 的 GBK 控制台会把中文日志打成乱码，而这些日志要原样贴进文章。

| 模式 | 命令 | 看什么 |
|---|---|---|
| `env` | `java -Xmx64m -Xmn24m -cp out JvmLab env` | 收集器是谁，新生代老年代各多大 |
| `probe` | `java -cp out JvmLab probe` | 8,192 KB 数组落在 Eden；非堆与 `-Xmx` 无关 |
| `cycle` | `java -Xmx64m -Xmn24m -cp out JvmLab cycle` | 互相引用的对象照样被回收 |
| `minor` | `java -Xmx64m -Xmn24m -XX:+UseSerialGC -Xloggc:logs/gc-serial.log -XX:+PrintGCDetails -cp out JvmLab minor` | Eden 满触发 Minor GC，换收集器看日志格式 |
| `promote` | `java -Xmx64m -Xmn24m -cp out JvmLab promote` | 提前晋升，以及 `Full GC (Ergonomics)` |
| `bigobj` | `java -Xmx64m -Xmn24m -XX:+UseSerialGC -XX:PretenureSizeThreshold=1m -cp out JvmLab bigobj` | 大对象绕过 Eden |
| `full` | `java -Xmx64m -Xmn24m -cp out JvmLab full` | `System.gc()` 时活对象被挪进老年代 |
| `oomheap` | `java -Xmx32m -cp out JvmLab oomheap` | `Java heap space` |
| `oomstack` | `java -Xss256k -cp out JvmLab oomstack` | `StackOverflowError` |
| `oommeta` | `java -XX:MaxMetaspaceSize=32m -cp out JvmLab oommeta` | `Metaspace` |
| `oomdirect` | `java -Xmx64m -XX:MaxDirectMemorySize=32m -cp out JvmLab oomdirect` | `Direct buffer memory` |
| `hold` | `java -Xmx64m -Xmn24m -cp out JvmLab hold` | 挂着不退出，供另一个窗口 `jstat` / `jmap` |

`minor` 的四个收集器换的是开关：`-XX:+UseSerialGC` / `-XX:+UseParallelGC` / `-XX:+UseConcMarkSweepGC` / `-XX:+UseG1GC`。

## 实测快照（JDK 1.8.0_171 / Windows）

- `env`：`PS Scavenge` + `PS MarkSweep`；Eden 18,432、Survivor 3,072（一块）、Old 40,960 KB；`Runtime.maxMemory()` 报 62,464 KB，比 `-Xmx64m` 少一块 Survivor。
- `probe`：8,192 KB 全进 Eden（5,263 → 13,455），Old 0；`System.gc()` 后 Eden 2,631、Old 742，committed 全程不动。
- `cycle`：两个互相引用的对象，弱引用双双被清空。
- `minor`：Serial `DefNew` / Parallel `PSYoungGen` / CMS `ParNew` / G1 `GC pause (G1 Evacuation Pause) (young)`；Serial 的 Eden 固定 19,712 KB，Parallel 的 Eden 自适应 18,432 → 19,968 → 21,504 KB；CMS 自动追加 `-XX:MaxTenuringThreshold=6` 和 `-XX:+UseParNewGC`。
- `promote`：老年代 6,152 → 12,304 → 18,456 → 24,608 → 30,760 KB；Survivor 里只有 872~1,080 KB，max 从 3,072 缩到 1,536；第 6 轮 `[Full GC (Ergonomics) [ParOldGen: 37802K->19164K(40960K)]`。加 `-Xloggc:logs/promote-gc.log -XX:+PrintGCDetails` 能看到每次晋升实际是 6,152 KB，是活对象 3,072 KB 的两倍。Parallel 会自适应调 Eden/Survivor，重跑一次这些数就变，对比时别混用两次的读数。
- `bigobj`：2,048 KB 数组直接进 `Tenured Gen`，Eden 只多 394 KB。
- `full`：Eden 6,594 → 368 KB，Old 0 → 5,862 KB。
- 四种 OOM：28,672 KB / 第 3,993 层 / 第 4,673 个类 / 32,768 KB。
- `hold` + `jstat -gcutil`：`S1 91.41 E 27.14 O 35.02 M 55.70 YGC 1 FGC 0`。

栈层数、Eden 自适应容量、元空间能装多少类都跟机器和方法体有关，换环境要重跑，别照抄。
