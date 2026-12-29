# chm-tl：共享一份，还是各存一份

配套文章 `_posts/2026-12-29-chm-threadlocal-two-paths.md`。七个模式都只依赖 JDK 自带的类，没有第三方库。

## 编译与运行

Windows PowerShell，JDK 8：

```powershell
$jdk = 'D:\Program Files\Java\jdk1.8.0_171'
New-Item -ItemType Directory -Force out | Out-Null
& "$jdk\bin\javac.exe" -encoding UTF-8 -d out .\SharedOrOwn.java

& "$jdk\bin\java.exe" @('-Dfile.encoding=UTF-8','-Xmx256m','-cp','out','SharedOrOwn','read')
```

`-Dfile.encoding=UTF-8` 这句按数组传，别写成 `-Dfile.encoding=UTF-8` 连着后面一起，PowerShell 会把它拆成两个参数。

`resize` 与 `readgrow` 要开大一点堆：

```powershell
& "$jdk\bin\java.exe" @('-Dfile.encoding=UTF-8','-Xmx512m','-cp','out','SharedOrOwn','resize')
& "$jdk\bin\java.exe" @('-Dfile.encoding=UTF-8','-Xmx512m','-cp','out','SharedOrOwn','readgrow')
```

## 七个模式

| 模式 | 看什么 |
| --- | --- |
| `read` | 桶结构，锁住一个桶头 900ms 时 get / 同桶 put / 异桶 put 的耗时 |
| `grow` | 构造器传参与实际表长，10 线程各 1000 次 put，补一次 put 前后的表长 |
| `resize` | 忙采样表长与 `sizeCtl`，抓扩容正在进行的样本 |
| `readgrow` | 扩容进行时 20 万次 get 是否返回 null |
| `own` | `ThreadLocalMap` 槽位：set / 三次 GC / remove 三段 |
| `spill` | 单线程池四个任务，值怎么从 A 串到 B |
| `slots` | `0x61c88647` 步长与 6 个 ThreadLocal 的最终落点 |

## 本机实测快照（2026-12-29，Oracle JDK 1.8.0_171，12 核）

`read`：

```
new ConcurrentHashMap<>(64) -> table length = 128
keys=45  non-empty buckets=41  longest chain=5
  01 o -> o -> o -> o -> o   (chain of 5, head k=1)
hold the head node of bucket 1 under synchronized for 900 ms
    get  (same bucket, key=1)        = 3 us (0 ms), value=g0
    put  (same bucket, key=200066)   = 905 ms (905990 us)
    put  (bucket 67, key=200000)     = 29 us (0 ms)
```

`grow`：

```
new ConcurrentHashMap<>()      -> 16
new ConcurrentHashMap<>(1)     -> 2
new ConcurrentHashMap<>(16)    -> 32
new ConcurrentHashMap<>(64)    -> 128
new ConcurrentHashMap<>(100)   -> 256
expected puts = 10000, map.size() = 10000
sumCount()    = 10000   (baseCount=419, cells=9581)
table length  = 8192, sizeCtl = 6144
[3] one more put
table length  = 16384, sizeCtl = 12288, size = 10001
```

`resize`：

```
16 threads x 20000 put = 320000 keys in 27 ms, size = 320000
table length sampled: 0,16,32,...,8192,32768,65536,131072,262144
samples where sizeCtl was negative: 1800 of 4320
sizeCtl = 0x80160002 low16 = 2 ; 0x80130009 low16 = 9
final: table length = 262144, sizeCtl = 196608
```

`readgrow`：

```
preloaded 1000 keys, table length = 2048
8 writers x 20000 put, 4 readers x 50000 get
total gets = 200000 / null = 0 / elapsed = 27 ms
final: size = 161000, table length = 131072
```

`own`：

```
[after set] slot 3: key = ThreadLocal alive, value = byte[8388608] (8 MB)
[after 3 GC] slot 3: key = null (weak ref cleared), value = byte[8388608] (8 MB)
[before remove] slot 3: key = null (...) 8 MB ; slot 10: key alive 8 MB
[after remove]  slot 3: key = null (...) 8 MB
```

`spill`：

```
task A on [pool-1-thread-1] set value, no remove
task B on [pool-1-thread-1] reads = task-A-value
task C on [pool-1-thread-1] set value / removed in finally
task D on [pool-1-thread-1] reads = null
```

`slots`：

```
tl0 hash=0xe8ea9f63 hash&15=3 slot=3
tl1 hash=0x4ab325aa hash&15=10 slot=10
tl2 hash=0xac7babf1 hash&15=1 slot=1
tl3 hash=0x0e443238 hash&15=8 slot=8
tl4 hash=0x700cb87f hash&15=15 slot=15
tl5 hash=0xd1d53ec6 hash&15=6 slot=6
after 6 removes: slot 5 Object[], slot 7/14 SoftReference（JDK 自己的）
```

## 几个坑

- 所有结构读数靠反射读 `ConcurrentHashMap.table`、`counterCells` 和 `Thread.threadLocals`，字段名按 JDK 8 写的。JDK 9 之后模块封装收紧，这份代码不能直接搬过去跑。
- `grow` 里线程停下时表长可能还停在 8192（`size` 已经 10000），补一次 `put` 才翻到 16384。这是观察到的行为，具体由哪一次 put 触发没抓到现场，所以文章里也没往下推。
- `resize` 的采样是忙循环，自己占一个核；4320 个样本只用来说明 `sizeCtl` 为负有多频繁，不代表精确时间分布。
- `readgrow` 预置的 1000 个 key 必须全部在 0..hot 范围内，否则读者线程取到的本就是 null，会把实验跑成假阴性。
- `own` 依赖 `System.gc()` 真的执行。跑的时候不要在外面再持有那个 `ThreadLocal` 的引用，否则 key 不会被回收。
- Windows 控制台默认按 GBK 解码，所有输出都是英文；用 `-Dfile.encoding=UTF-8` 也只是为了不让中文注释里的字符出错。
