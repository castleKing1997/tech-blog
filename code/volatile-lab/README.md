# volatile 实验：一个标志位，一条 lock，两个翻车现场

五个 mode，都在 `VolatileLab.java` 里。看的就三件事：头一次读能不能看见、`i++` 会不会丢、汇编里那条 `lock` 在不在。

## 环境

- Oracle JDK 1.8.0_171（本机 `D:\Program Files\Java\jdk1.8.0_171`）
- Windows，12 个逻辑核
- 控制台输出全英文，避免按 GBK 解码乱码
- 打印汇编要 `hsdis-amd64.dll` 放在 `jre\bin`（本机已放）

```
javac -encoding UTF-8 -d . VolatileLab.java
java -Xmx256m -cp . VolatileLab see
```

## `see`：普通标志位 vs volatile 标志位

子线程睡 50ms 后置 true，主线程在 `while` 里等，最多等 3000ms。

```
java -Xmx256m -cp . VolatileLab see
```

```
jvm=1.8.0_171 cores=12
  plain boolean (no volatile): TIMEOUT 3000ms, never seen
  volatile boolean: SEEN after 65669us
```

同一个程序关掉 JIT：

```
java -Xint -Xmx256m -cp . VolatileLab see
```

```
  plain boolean (no volatile): SEEN after 52357us
  volatile boolean: SEEN after 73911us
```

原因在汇编里：`waitPlain` 的循环体只做 `nanoTime` + 比较，`getstatic flagPlain` 被提到了循环外面；`waitVolatile` 的 `movzbl` 在循环里面，跳回目标在它前面。

## `dirty`：volatile 上的 `i++` 还是三步

```
java -Xmx256m -cp . VolatileLab dirty
```

三次连跑：

```
  plain int    : 2 threads x 100000  ->  120442   (lost 79558)
  volatile int : 2 threads x 100000  ->  155961   (lost 44039)
  plain int    : 2 threads x 100000  ->  132366   (lost 67634)
  volatile int : 2 threads x 100000  ->  169653   (lost 30347)
  plain int    : 2 threads x 100000  ->  120582   (lost 79418)
  volatile int : 2 threads x 100000  ->  157872   (lost 42128)
```

字节码（`javap -c -p 'VolatileLab$2'`）：

```
  29: getstatic     #8                  // Field VolatileLab.dirtyVol:I
  32: iconst_1
  33: iadd
  34: putstatic     #8                  // Field VolatileLab.dirtyVol:I
```

volatile 只护住 `putstatic` 那一步，前面两步不管。

## `atomic`：同样的自增，换成 AtomicIntegerArray

```
java -Xmx256m -cp . VolatileLab atomic
```

```
  volatile int[] element : 117285  (lost 82715)
  AtomicIntegerArray[0]  : 200000  (lost 0)
```

元素 `++` 丢七万多，`AtomicIntegerArray` 一次不丢：读改写被压成一步。

## `rate`：读一次、写一次各要多少

```
java -Xmx256m -cp . VolatileLab rate
```

```
== rate: one read and one write, plain vs volatile (5 rounds x 50M) ==
  round 1  read plain=0.06  read volatile=0.27  write plain=0.05  write volatile=0.23  (sink=0)
  round 2  read plain=0.03  read volatile=0.25  write plain=0.04  write volatile=0.22  (sink=837459712)
  round 3  read plain=0.01  read volatile=0.24  write plain=0.03  write volatile=0.20  (sink=837459712)
  round 4  read plain=0.01  read volatile=0.24  write plain=0.03  write volatile=0.20  (sink=837459712)
  round 5  read plain=0.01  read volatile=0.24  write plain=0.03  write volatile=0.20  (sink=837459712)
```

单位 ns/op。普通读那个 0.01 是假数——循环里根本没有读，值被提到寄存器了。

## `asm`：五个方法的汇编

```
java -Xbatch -XX:-TieredCompilation -XX:+UnlockDiagnosticVMOptions -XX:+PrintAssembly -XX:CompileCommand=print,VolatileLab::writePlain -XX:CompileCommand=print,VolatileLab::writeVolatile -XX:CompileCommand=print,VolatileLab::writeArrayElement -XX:CompileCommand=print,VolatileLab::readPlainLoop -XX:CompileCommand=print,VolatileLab::readVolatileLoop -cp . VolatileLab asm
```

普通字段写：

```
  0x0000000002d7f00c: movabs $0xfabb79b0,%r10   ;   {oop(a 'java/lang/Class' = 'VolatileLab')}
  0x0000000002d7f016: mov    %edx,0x6c(%r10)    ;*putstatic plainInt
```

volatile 字段写：

```
  0x0000000002d8b80c: movabs $0xfabb79b0,%r10   ;   {oop(a 'java/lang/Class' = 'VolatileLab')}
  0x0000000002d8b816: mov    %edx,0x70(%r10)
  0x0000000002d8b81a: lock addl $0x0,(%rsp)     ;*putstatic volInt
```

`volatile int[]` 的元素写：

```
  0x0000000002d81963: mov    %edx,0x10(%r10)    ;*getstatic volArr
```

查看循环里读的位置，看 `waitPlain` / `waitVolatile`：

```
java -XX:-TieredCompilation -XX:+UnlockDiagnosticVMOptions -XX:+PrintAssembly -XX:CompileCommand=print,VolatileLab::waitPlain -XX:CompileCommand=print,VolatileLab::waitVolatile -cp . VolatileLab see
```

## 坑

- **不加 `-Xbatch`、`-XX:-TieredCompilation`，拿到的可能是 C1 产物**，指令长得不一样，别拿它当结论。
- **`PrintAssembly` 要先装 hsdis**：`-XX:+PrintAssembly` 报找不到插件，就是 `jre\bin` 下缺 `hsdis-amd64.dll`。
- **汇编地址每次运行都不同**：文中贴的是某一次的原样输出，`0x…` 是省略写法，别对照理解成同一个方法地址不变。
- **普通字段的读会被外提**，所以「循环里读它」测出来的时间不是读的代价，是空循环的代价。
- **丢更新的次数每次不同**：线程怎么调度决定丢多少，同一台机器连跑三次就有三个值。
- **`volatile int[]` 只让引用带语义**：元素 `++` 的三步没变，`iastore` / `iaload` 不带任何标志位。
