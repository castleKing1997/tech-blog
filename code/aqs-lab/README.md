# aqs-lab

配套文章《一次 unlock 只叫醒一个人：AQS 队列里的 waitStatus 与 CAS 重试实测》。

八个入口：`queue` / `permit` / `barge` / `casretry` / `state` / `aba` / `adder` / `asm`，输出全是英文（Windows 控制台按 GBK 解码中文会乱码），读数全部来自本机 Oracle JDK 1.8.0_171、12 逻辑核。

## 怎么跑

```powershell
cd D:\LLC\MyProject\技术博客\code\aqs-lab
& 'D:\Program Files\Java\jdk1.8.0_171\bin\javac.exe' -encoding UTF-8 -nowarn -d out .\AqsLab.java
& 'D:\Program Files\Java\jdk1.8.0_171\bin\java.exe' '-Dfile.encoding=UTF-8' -Xmx256m -cp out AqsLab queue
```

`out` 目录要先存在。把最后的 `queue` 换成 `permit` / `casretry` / `state` / `aba` / `adder`。

不加 `-Xmx256m` 时这台机器会报 `Could not reserve enough space for object heap`，与代码无关。

## 模式与实测快照

### queue — 队列长什么样，unlock 之后谁醒了

```
main lock()  -> state = 1   (lock is held by main)

-- before main unlock --
  head = Node{thread=null <sentinel>, waitStatus=-1 SIGNAL}
     -> Node{thread=T1, waitStatus=-1 SIGNAL}
     -> Node{thread=T2, waitStatus=-1 SIGNAL}
     -> Node{thread=T3, waitStatus=-1 SIGNAL}
     -> Node{thread=T4, waitStatus=0 fresh}
  tail = Node{thread=T4, waitStatus=0 fresh}
  thread states:  T1=WAITING  T2=WAITING  T3=WAITING  T4=WAITING

main unlock()  -> state = 1   (t = 0)
  T1 got the lock at 54183ms

-- 30ms after main unlock --
  head = Node{thread=null <sentinel>, waitStatus=-1 SIGNAL}
     -> Node{thread=T2, waitStatus=-1 SIGNAL}
     -> Node{thread=T3, waitStatus=-1 SIGNAL}
     -> Node{thread=T4, waitStatus=0 fresh}
  tail = Node{thread=T4, waitStatus=0 fresh}
  thread states:  T1=TIMED_WAITING  T2=WAITING  T3=WAITING  T4=WAITING
  T2 got the lock at 54395ms
  T3 got the lock at 54599ms
  T4 got the lock at 54803ms

all four done, state back to 0
```

四个线程每个拿到锁后 `sleep(200)`，所以拿锁时刻正好差 200ms 左右；30ms 那次采样能看到 T1 在 `TIMED_WAITING`（持锁睡觉），另外三个还是 `WAITING`。

### permit — unpark 是许可证，最多存一张

```
-- 1. unpark twice, then park --
two unpark(), first park() returned in 6600 ns
second park() blocked 101630 us   (waker fires at +100ms)
three unpark() then park() once, next parkNanos(20ms) waited 30 ms   (timeout, the permit did not stack)

-- 2. park/unpark round trip, 1000 iterations --
  avg = 23784 ns   min = 12900 ns   max = 119700 ns
```

`parkNanos(20ms)` 在这台机器上实际等了 30ms，是 `parkNanos` 的计时粒度，不是许可还在。

### barge — 醒来的人不等于拿到锁

```
200 rounds: main holds, a waiter parks, main unlock() then lock() again at once
  re-locked without parking : 200 / 200
  main re-lock took          : avg 637 ns
  waiter waited              : avg 4978 us
```

主线程 `unlock()` 之后立刻 `lock()`，200 轮全在第一次 CAS 就进去了，被它 `unpark` 的线程平均等了 4978us。

### casretry — 一次 increment 平均试几次

两次连跑，同一份代码：

```
threads |  attempts |   fails | attempts/op | max attempts in one thread | elapsed
      1 |    200000 |       0 |        1.00 |                     200000 |    6 ms   result=200000
      2 |    529800 |  129800 |        1.32 |                     271861 |   10 ms   result=400000
      4 |   1651690 |  851690 |        2.06 |                     464519 |   23 ms   result=800000
      8 |   4496510 | 2896510 |        2.81 |                     604617 |   73 ms   result=1600000

第二次：
      1 |    200000 |       0 |        1.00 |                     200000 |    6 ms   result=200000
      2 |    465143 |   65143 |        1.16 |                     235591 |    6 ms   result=400000
      4 |   1471397 |  671397 |        1.84 |                     415847 |   21 ms   result=800000
      8 |   3842614 | 2242614 |        2.40 |                     622109 |   59 ms   result=1600000
```

`max attempts in one thread` 是某一线程这 20 万次里最费劲的那一次试了几次 CAS。

### state — 一个 int 四种意思

```
before lock()    state = 0   holdCount = 0
lock() x3        state = 3   holdCount = 3
unlock() x2      state = 1   holdCount = 1

Semaphore(3)     state = 3   (permits left)
acquire() x1     state = 2   availablePermits = 2
CountDownLatch(5) state = 5  (count left)
countDown() x1   state = 4   getCount = 4
RW lock, idle    state = 0  (0x0)
writeLock()      state = 1  (0x1)  = write 1
readLock() x1    state = 65537  (0x10001)  = 1 + (1<<16)
readLock() x2    state = 131073  (0x20001)  = 1 + (2<<16)
```

### aba — 不用并发也能复现

```
stack            A -> B -> C
T1 reads         oldTop=A newTop=B, plans CAS(A -> B)
T2 pops A, pops B, pushes the same A object back  ->  stack A -> C
T1 CAS           true, top is now B, stack B -> C

stack            A, stamp = 0
T1 reads         oldRef=A stamp=0
T2 does the same three steps  ->  top A, stamp = 3
T1 CAS           false, top still A, stamp = 3
```

### adder — AtomicLong 与 LongAdder

```
-- round 1 --
AtomicLong      183 ms   result = 16000000
LongAdder        17 ms   result = 16000000

-- round 2 --
AtomicLong      182 ms   result = 16000000
LongAdder         8 ms   result = 16000000
```

### asm — 把 CAS 编成机器码

```powershell
& 'D:\Program Files\Java\jdk1.8.0_171\bin\java.exe' '-Dfile.encoding=UTF-8' -Xmx256m -Xbatch -XX:-TieredCompilation '-XX:+UnlockDiagnosticVMOptions' '-XX:+PrintAssembly' '-XX:CompileCommand=print,AqsLab::casLoop' -cp out AqsLab asm > asm.txt 2>&1
```

`asm.txt` 里 `AqsLab::casLoop` 的核心五行：

```
0x0000000002a116aa: mov    (%rcx),%eax              ;*invokevirtual getInt
0x0000000002a116ac: mov    %eax,%r8d
0x0000000002a116af: inc    %r8d
0x0000000002a116b2: lock cmpxchg %r8d,(%rcx)        ;*invokevirtual compareAndSwapInt
0x0000000002a116b7: sete   %r9b
```

同一份方法里 `lock cmpxchg` 出现两次（`0x…6b2` 与 `0x…70b`），第二条是循环被展开后跳回去重试的那份。

不带 PrintAssembly 时 `asm` 模式只报吞吐：5,000,000 次无竞争 CAS 自增 = 10664400 ns，2 ns/op。

## 坑

1. `sun.misc.Unsafe` 是内部 API，`javac` 会报 5 条 warning，不影响编译；要拿实例必须反射 `theUnsafe`。
2. 静态字段别用 `objectFieldOffset`，换成实例字段 + 一个 holder 对象（本仓库用 `Cell`），offset 才稳定。
3. `queue` 里四个线程都 `setDaemon(true)`，主线程退出不会挂住；但 dump 之前必须睡够，让 `addWaiter` + `park` 都走完，否则会看到 `waitStatus=0` 的中间态。
4. `permit` 的 ping-pong 依赖「每次只 unpark 一次」，任何一个多出来的 unpark 都会让许可证错位，测出来的延迟就不是往返延迟了。
5. `casretry` 的倍数随核数与负载变化，别当基准测试；同一台机器两次连跑也不一样（2.81 与 2.40）。
6. `adder` 的毫秒数同理，只看倍数。
