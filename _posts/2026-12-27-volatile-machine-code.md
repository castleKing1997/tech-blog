---
layout: default
title: "同一个 putstatic，一个有 lock 一个没有：volatile 到底改了什么"
description: 拿本机 JDK 8 跑三组东西：非 volatile 标志位在 JIT 下 3 秒都看不见，volatile 的 i++ 照样丢更新，volatile 数组的元素写连一条 lock 都没有。再回到汇编，看那个字段标志位最后落成哪一条指令。
date: 2026-12-27
tags: [java, concurrency, volatile, jmm]
---

先跑三组东西，答案别急着看。

第一组：两个线程，一个负责把标志位置 true，一个在 `while` 里等它，最多等 3 秒。

```java
static boolean flagPlain;         // 没有 volatile
static volatile boolean flagVol;  // 有 volatile

static boolean waitPlain(long deadline) {
    while (System.nanoTime() < deadline) {
        if (flagPlain) {
            return true;
        }
    }
    return false;
}
```

默认 JIT 的读数：

```
jvm=1.8.0_171 cores=12
  plain boolean (no volatile): TIMEOUT 3000ms, never seen
  volatile boolean: SEEN after 65669us
```

同一个程序，加 `-Xint` 关掉 JIT、纯解释执行：

```
  plain boolean (no volatile): SEEN after 52357us
  volatile boolean: SEEN after 73911us
```

第二组：两个线程各把同一个计数器加 10 万次，正确答案是 200000。

```
  plain int    : 2 threads x 100000  ->  120442   (lost 79558)
  volatile int : 2 threads x 100000  ->  155961   (lost 44039)
```

第三组：`static volatile int[] volArr`，往它的元素里写一个值，看编译出来什么：

```
  0x0000000002d81963: mov    %edx,0x10(%r10)    ;*getstatic volArr
```

没有 lock，和普通字段写一模一样。

三件事其实是一件事：**volatile 到机器码这层，写的一侧多出一条指令，读的一侧一条都不加，而这条指令只管「单步」**。

三句话先给框架：

1. **volatile 在字节码里不是一条指令，是一个字段标志位**。读写还是 `putstatic` / `getstatic`，一个字节都不多。
2. **到 x86 汇编，写侧多出一条 `lock addl $0x0,(%rsp)`**；读侧不加指令，代价是「不能省」——不能提出循环、不能缓存。
3. **它保证单步读、单步写的可见与顺序，不管复合动作**：`i++` 还是三步，数组元素根本不继承这个标志位。

往下的每一步，都给你源码入口、命令和本机读数。

## 一、先看字节码：同一个 putstatic

两个写方法，一个写普通字段，一个写 volatile 字段。

```java
static void writePlain(int v)    { plainInt = v; }
static void writeVolatile(int v) { volInt = v; }
```

`javap -v -p -cp . VolatileLab` 看字段的 flags：

```
  static int plainInt;
    descriptor: I
    flags: ACC_STATIC

  static volatile int volInt;
    descriptor: I
    flags: ACC_STATIC, ACC_VOLATILE
```

再看两个方法的字节码：

```
  static void writePlain(int);
    Code:
         0: iload_0
         1: putstatic     #57                 // Field plainInt:I
         4: return

  static void writeVolatile(int);
    Code:
         0: iload_0
         1: putstatic     #58                 // Field volInt:I
         4: return
```

两条指令、两个字节、一样长。**volatile 在字节码这层只留下一个 `ACC_VOLATILE` 标志位，指令本身没有任何变化。**

所以「volatile 做了什么」这个问题，在 `javap` 里问不出答案。得往下看一层。

## 二、再看汇编：三个写并排

同一台机器，Oracle JDK 1.8.0_171，反汇编插件在 `jre\bin\hsdis-amd64.dll`，命令是：

```
java -Xbatch -XX:-TieredCompilation -XX:+UnlockDiagnosticVMOptions -XX:+PrintAssembly -XX:CompileCommand=print,VolatileLab::writePlain -XX:CompileCommand=print,VolatileLab::writeVolatile -XX:CompileCommand=print,VolatileLab::writeArrayElement -cp . VolatileLab asm
```

`writePlain` 写普通字段：

```
  0x0000000002d7f00c: movabs $0xfabb79b0,%r10   ;   {oop(a 'java/lang/Class' = 'VolatileLab')}
  0x0000000002d7f016: mov    %edx,0x6c(%r10)    ;*putstatic plainInt
```

就一条 `mov`，把值塞进类对象的偏移 `0x6c`。

`writeVolatile` 写 volatile 字段：

```
  0x0000000002d8b80c: movabs $0xfabb79b0,%r10   ;   {oop(a 'java/lang/Class' = 'VolatileLab')}
  0x0000000002d8b816: mov    %edx,0x70(%r10)
  0x0000000002d8b81a: lock addl $0x0,(%rsp)     ;*putstatic volInt
```

多了一行：`lock addl $0x0,(%rsp)`。

`writeArrayElement` 写 `volatile int[]` 的元素：

```
  0x0000000002d81963: mov    %edx,0x10(%r10)    ;*getstatic volArr
```

还是一条 `mov`，没有 lock。

**同一个 `putstatic` 语义，编译出来两个样子，差的只有那一条 `lock addl`。** 三段是三个不同的方法、三次不同的编译，地址天生对不上，别照着数字比大小。

## 三、这条 lock 干了什么

这条指令长得奇怪：`addl $0x0` 是「给栈顶那个地址加 0」，值不会变。它的作用全在 `lock` 前缀上。

在 x86 上，普通写的路径是：值先进本核的 store buffer，什么时候到内存、别核什么时候看见，都不保证顺序。`lock` 前缀的指令是完整的内存屏障，手册里的语义是：把这条指令之前的所有写排空、并禁止跨越它重排。

JVM 不需要真的做加法，就借「对一个栈地址加 0」凑出一条 `lock` 指令。**加的是 0，CPU 只出力不出结果，唯一的效果就是那道屏障。**

你可能要问：为什么加在 `(%rsp)` 这个栈顶地址上，而不是某个有意义的地方？因为它根本不需要有意义。`lock` 前缀对任何可写地址都有效，JVM 挑一个手边就有的栈地址，省掉算地址的功夫。**这条指令的语义不在加法的结果上，全在 `lock` 上。**

顺带说一句：x86 上还有专门的屏障指令 `mfence`、`sfence`、`lfence`。这次打印出来的产物里一条都没有，JDK 8 的 C2 选的是 `lock addl`。为什么选它而不选 `mfence`，是编译器的取舍，本文只记录产物长什么样。

注意，这段只能解释到「为什么是 `lock addl $0x0`」这层。本文能实测的是两件事：这条指令在不在、在不在程序行为差多少。至于 store buffer 里怎么排空，是 x86 内存模型的规定，不是这次测出来的读数。

写侧就这一条。那读侧呢？

## 四、读侧一条指令都没加

`flagPlain` 的循环，编译出来是这样（`-XX:CompileCommand=print,VolatileLab::waitPlain`，这次是 OSR 编译，`%` 号就是 OSR）：

```
  0x000000000342f56f: movabs $0xfabb79b0,%r10   ;   {oop(a 'java/lang/Class' = 'VolatileLab')}
  0x000000000342f579: movzbl 0x7c(%r10),%ebp    ;*getstatic flagPlain
  0x000000000342f57e: test   %ebp,%ebp
  0x000000000342f580: je     0x000000000342f5a6
  ...
  0x000000000342f5a6: movabs $0x74377310,%r10
  0x000000000342f5b0: callq  *%r10              ;*invokestatic nanoTime
  0x000000000342f5b3: cmp    %rbx,%rax
  0x000000000342f5b6: jl     0x000000000342f5a0  ;*ifge
```

看循环体：`0x…5a6` 之后只有一次 `nanoTime` 调用、一次比较、一次跳回。**`flagPlain` 的读被提到了循环外面，只在进循环前读了那一次。**

子线程在 50ms 时把 `flagPlain` 置成了 true，可这个循环已经不读它了，读的是一个寄存器里的旧值。所以 3000ms 到点，`TIMEOUT`。

`flagVol` 的循环长这样：

```
  0x000000000342f280: movabs $0x74377310,%r10
  0x000000000342f28a: callq  *%r10              ; nanoTime
  0x000000000342f28d: cmp    %rbx,%rax
  0x000000000342f290: jge    0x000000000342f2b5
  0x000000000342f292: movzbl 0x7d(%rbp),%r11d
  0x000000000342f29d: test   %r11d,%r11d
  0x000000000342f2a0: je     0x000000000342f280  ;*ifeq
```

`0x…292` 这条读在循环里面，跳回的目标 `0x…280` 也在它前面——每转一圈都要重新从内存读一次。所以 65669µs 就看见了。

**读侧的代价不是多一条指令，是「不许省」。** 编译器不能把它提出循环，也不能把它缓存进寄存器。

那 JIT 是唯一的原因吗？加 `-Xint` 再跑同一个程序，普通字段 52357µs 就看见了——解释器每次都老老实实读字段，没有外提这回事。同一份代码、同一条时间线，只有执行方式不同，结果从 `TIMEOUT` 变成「半秒内看见」。

## 五、同一个差别，出现在普通的累加循环里

把读放进一个 16 次的累加循环，两个版本各跑 20 万轮：

```java
static int readPlainLoop(int n)    { int s = 0; for (int i = 0; i < n; i++) s += plainInt; return s; }
static int readVolatileLoop(int n) { int s = 0; for (int i = 0; i < n; i++) s += volInt; return s; }
```

普通版本的编译结果：

```
  0x0000000002d7f227: mov    0x6c(%r10),%r10d   ;*getstatic plainInt
  ...
  0x0000000002d7f250: add    %r9d,%eax          ;*iadd
  0x0000000002d7f253: add    $0x8,%r8d          ;*iinc
  0x0000000002d7f257: cmp    %r11d,%r8d
  0x0000000002d7f25a: jl     0x0000000002d7f250  ;*if_icmpge
```

`getstatic plainInt` 在循环之前读一次，进循环之后只剩 `add`，还把 8 次合并成 `add %r9d,%eax`（`r9d` 是四倍的值）。

volatile 版本：

```
  0x0000000002d8b510: mov    0x70(%r8),%r9d
  0x0000000002d8b514: add    %r9d,%eax
  0x0000000002d8b517: mov    0x70(%r8),%r9d
  0x0000000002d8b51b: add    %r9d,%eax
  0x0000000002d8b51e: mov    0x70(%r8),%r9d
  0x0000000002d8b522: add    %r9d,%eax
  0x0000000002d8b525: mov    0x70(%r8),%r9d     ;*getstatic volInt
```

循环体里四次 `mov`，每轮四次重读。顺带说一句，这里面一条 `lock` 都没有——**读侧不加指令，所以编译器只能放弃合并和缓存**，代价全在次数上。

## 六、volatile 保不住 i++

上面那组丢更新的读数，拆开看就明白了。

`dirtyVol++` 在字节码里不是一步（`VolatileLab$2` 的 `run()`，`javap -c -p` 原文）：

```
  29: getstatic     #8                  // Field VolatileLab.dirtyVol:I
  iconst_1
  iadd
  putstatic     dirtyVol
```

读、加、写。volatile 只保证最后那一步 `putstatic` 是可见且有序的，读那一步已经可能读到别的线程还没写完的值。两个线程在同一段时间里读到同一个值，各自加一写回，就吞掉一次。

三次连跑的读数：

| 跑第几次 | 普通 int | 丢 | volatile int | 丢 |
| --- | --- | --- | --- | --- |
| 1 | 120442 | 79558 | 155961 | 44039 |
| 2 | 132366 | 67634 | 169653 | 30347 |
| 3 | 120582 | 79418 | 157872 | 42128 |

volatile 那列丢得少一些，但它照样丢了两三万次。**少丢不等于不丢，volatile 从头到尾没承诺过复合操作的原子性。**

同样的道理适用于任何「先看再动」的写法。比如 `if (flagVol) { 干活 }` 里的 `flagVol` 是 volatile：判断那一刻的值是准的，可判断完到真正动手之间，别人完全可能已经把它改回去了。**volatile 把「读到的这个值是最新的」这一件事做到了，把「读到之后这个世界不变」这件事从来没承诺过。**

要一次不丢，得把「读、加、写」压成一步：`AtomicInteger.incrementAndGet()` 走的是 `lock cmpxchg` 那条路，那是另一个话题。

再往上抽象一层，Java 语言规范（JLS 17.4）的说法是：对同一个 volatile 字段的写，happens-before 后续对它的读。这句话是规定，不是这次的读数——本文测的是它在 x86 上落成哪条指令、以及这条指令能保住什么。

## 七、数组元素不继承标志位

`static volatile int[] volArr` 里，volatile 修饰的是那个引用，不是数组里的元素。字节码也说明了：

```
  static void writeArrayElement(int);
    Code:
         0: getstatic     #59                 // Field volArr:[I
         3: iconst_0
         4: iload_0
         5: iastore
         6: return
```

`getstatic` 读引用（这一步有 volatile 语义），`iastore` 写元素（这一步没有）。汇编里就是第二节那条光秃秃的 `mov %edx,0x10(%r10)`，一条 `lock` 都没有。

要让元素本身带 volatile 语义，就得每个槽单独对待：要么 `AtomicIntegerArray`，要么把数组拆成一堆 `volatile` 字段。

那换了到底有没有用？又把两个线程各 10 万次搬过来，一边是 `volatile int[]` 的元素自增，一边是 `AtomicIntegerArray` 的同一个槽：

| 跑第几次 | `volatile int[]` 元素 `++` | `AtomicIntegerArray[0]++` |
| --- | --- | --- |
| 1 | 117285 | 200000 |
| 2 | 125140 | 200000 |
| 3 | 122087 | 200000 |

三跑三丢，丢 7 万到 8 万；换成 `AtomicIntegerArray` 三次都正好 200000，一次没丢。

原因不在「有没有 volatile」，而在「读改写是不是一步」。`incrementAndGet` 内部用一条原子指令把读、加、写合成一个动作（具体是哪条指令，这次没去拆它的汇编，只给结果）。**volatile 从来没打算把三步合成一步，它只是让每一步都算数。**

<figure>
  <img src="{{ '/assets/img/volatile-store.svg' | relative_url }}" alt="同一个 putstatic 三种写法：普通写只有 mov，volatile 写多一条 lock addl，volatile 数组元素写又回到 mov">
  <figcaption>三种写的汇编对照，读数来自本机 C2 反汇编：只有 volatile 字段写多出一条 <code>lock addl $0x0,(%rsp)</code>。</figcaption>
</figure>

<figure>
  <img src="{{ '/assets/img/volatile-read.svg' | relative_url }}" alt="读的一侧：普通字段的读被提到循环外，volatile 的读每轮重读，读数 TIMEOUT 与 65669 微秒">
  <figcaption>读侧没有额外指令，差别在「读一次」还是「每轮都读」：同一条时间线，一个 TIMEOUT，一个 65669µs 看见。</figcaption>
</figure>

## 八、多花的钱：0.02ns 与 0.25ns

前面说的都是「读被提到了环外」。那就把读单独拎出来，一个循环只读一次，各跑 5 轮、每轮 5000 万次：

```java
static int readPlainOnce(int n)    { int s = 0; for (int i = 0; i < n; i++) s += plainInt; return s; }
static int readVolatileOnce(int n) { int s = 0; for (int i = 0; i < n; i++) s += volInt; return s; }

static void writePlainOnce(int n)    { for (int i = 0; i < n; i++) plainInt = i; }
static void writeVolatileOnce(int n) { for (int i = 0; i < n; i++) volInt = i; }
```

本机读数，一个循环里只做一件事，各 5000 万次，连跑 5 轮：

```
== rate: one read and one write, plain vs volatile (5 rounds x 50M) ==
  round 1  read plain=0.06  read volatile=0.27  write plain=0.05  write volatile=0.23  (sink=0)
  round 2  read plain=0.03  read volatile=0.25  write plain=0.04  write volatile=0.22  (sink=837459712)
  round 3  read plain=0.01  read volatile=0.24  write plain=0.03  write volatile=0.20  (sink=837459712)
  round 4  read plain=0.01  read volatile=0.24  write plain=0.03  write volatile=0.20  (sink=837459712)
  round 5  read plain=0.01  read volatile=0.24  write plain=0.03  write volatile=0.20  (sink=837459712)
```

`read plain=0.01` 这个数别当真。**它不是「读一次只要 0.01 纳秒」，而是这个循环里根本没有读**——值被提到寄存器里，5000 万次只剩加法和跳转。0.01ns 差不多就是一个循环回边的时间。

`read volatile=0.24` 才是真的每轮读一次：0.24ns 在 4GHz 上下就是一次 L1 命中的量级。**这两列的差距不是「快和慢」，是「读和不读」。** 这也解释了为什么读侧不加指令：它不需要加，只要禁止编译器把读挪走，代价自然就出来了。

写侧那两列有意思：`write plain=0.03`、`write volatile=0.20`。差了六七倍，可两个数都在纳秒以内——因为普通写只是把值塞进 store buffer 就返回，带 lock 的那条也多不到哪去。**写侧的钱花在「顺序」上，不花在「快慢」上**：循环里连着 5000 万次写，实际是不是立刻排空、别的核什么时候看见，这种吞吐读数一点都看不出来。想测那个，得回到第四节那种两个线程的场景。

这类微基准只能看量级。换机器、换 JDK、换 CPU 频率，这些数都会变，结论「普通读被优化掉了、普通写没有屏障」不变。

## 九、时间线、三句话

编号时间线，一次 volatile 写走完的样子：

0. 字节码：`putstatic` + 字段上多一个 `ACC_VOLATILE`，指令不变。
1. C2：普通字段一条 `mov`；volatile 字段在 `mov` 后面多一条 `lock addl $0x0,(%rsp)`。
2. 这条指令不改值，借 `lock` 前缀把此前的写排空、并禁止重排——x86 上的完整屏障。
3. 读侧：不加指令，但读不能提出循环、不能缓存；被外提就是 `TIMEOUT`，每轮重读就是 65669µs 看见。
5. 复合动作：`i++` 还是读、加、写三步，20 万次里丢 3 万到 4 万。
6. 数组：`volatile int[]` 只有引用 volatile，元素写回到普通 `mov`。
7. 代价：读侧 0.25ns/op，普通字段 0.02ns/op——后者其实是「没读」。

三句话收口：

- **volatile 不是一条指令，是一个字段标志位；它在字节码里只占一个 flag。**
- **到 x86 上，写侧落成一条 `lock addl $0x0,(%rsp)`，读侧一条都不加，代价是「不许省」。**
- **它管单步读、单步写的可见与顺序，不管复合动作，也不管数组元素。**

不想打汇编的话，[volatile 判定器与自测题]({{ '/demo/volatile/' | relative_url }})在浏览器里点几下就能看：选一种字段、一种动作，可见性、原子性、有没有那条 `lock` 直接给结论，附五道可以直接对答案的选择题。

## 配套代码

`code/volatile-lab`，`javac` 加 `java` 就能跑，三个 mode 对应正文三组读数：

| 文件 / mode | 跑什么 |
| --- | --- |
| `VolatileLab see` | 两个线程等标志位，普通字段 vs volatile，各等 3 秒 |
| `VolatileLab see`（加 `-Xint`） | 同一个程序关掉 JIT，对照 |
| `VolatileLab dirty` | 两线程各 10 万次 `i++`，普通字段 vs volatile |
| `VolatileLab atomic` | 两线程各 10 万次：`volatile int[]` 元素 vs `AtomicIntegerArray` |
| `VolatileLab rate` | 读、写各 5000 万次 × 5 轮，普通字段 vs volatile 的 ns/op |
| `VolatileLab asm` | 五个方法跑热，配合 `-XX:+PrintAssembly` 打汇编 |
| `demo/volatile` | 选字段和操作，看可见性、原子性、汇编里有没有 lock |

## 边界说明

- 全部读数来自本机 Oracle JDK 1.8.0_171、Windows、12 个逻辑核。换机器、换 JDK，数字和汇编都要重跑。
- 打印汇编要 `hsdis-amd64.dll` 放进 `jre\bin`，否则 `-XX:+PrintAssembly` 直接报找不到插件。
- 汇编地址每次运行都不同，文中贴的是其中一次的原文；`0x…` 省略只出现在我标注了省略的地方。
- `-XX:-TieredCompilation -Xbatch` 是为了稳定拿到 C2 的产物，不加也能跑，看到的可能是 C1 的版本。
- 只测了 x86_64。ARM 上屏障落成的指令形态不一样，这次没测，不写。
- `TIMEOUT` 是 3 秒窗口里的结论，不是「永远看不见」的证明；外提的前提是那个循环被 JIT 编译了，`-Xint` 下就不成立——这一点第四节的对照读数已经说明。
- `i++` 丢多少、元素 `++` 丢多少，都取决于两个线程怎么被调度，同一次机器上连跑三次都不一样。这些数只用来回答「会不会丢」，不能当基准。
- `AtomicIntegerArray` 那组只记录了结果，没拆它的汇编。要说它内部是哪条指令，得再单独打一次产物。
- 本文所有汇编都来自 HotSpot 的 C2。别的 JVM 实现会不会也把 `flagPlain` 提出循环，这里没有测。







