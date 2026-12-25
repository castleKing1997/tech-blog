# 线程池实验：一次 execute 的四道判断

五个 mode，都在 `ThreadPoolLab.java` 里。只有一个问题：**任务进来时，池子按什么顺序做决定。**

## 环境

- Oracle JDK 1.8.0_171（本机 `D:\Program Files\Java\jdk1.8.0_171`）
- Windows，12 个逻辑核
- 控制台输出全部用英文，避免按 GBK 解码乱码

```
javac -encoding UTF-8 -d . ThreadPoolLab.java
java -cp . ThreadPoolLab steps
```

五个 mode：`steps` / `queues` / `ctl` / `reject` / `builtin`。

---

## `steps`：一次 execute 的四道判断

参数 `core=2`、`max=8`、队列容量 3，连续提交 12 个堵在同一个 `CountDownLatch` 上的任务，每次提交后读一次快照。

```
no    poolSize  active   queued  largest verdict   ran by
#1    1         1        0       1       accepted  1@w-1
#2    2         2        0       2       accepted  2@w-2
#3    2         2        1       2       accepted  -
#4    2         2        2       2       accepted  -
#5    2         2        3       2       accepted  -
#6    3         3        3       3       accepted  6@w-3
#7    4         4        3       4       accepted  7@w-4
#8    5         5        3       5       accepted  8@w-5
#9    6         6        3       6       accepted  9@w-6
#10   7         7        3       7       accepted  10@w-7
#11   8         8        3       8       accepted  11@w-8
#12   8         8        3       8       REJECTED  -

end: core=2 poolSize=8 largest=8 queue=3 taskCount=11 completed=0
after release: poolSize=2 completed=11
after shutdown: terminated=true
```

怎么读：

- #3 到 #5 三个任务都进了队列，`poolSize` 一动不动卡在 2。两个线程明明都在忙，池子选择让人排队。
- #6 才开始加人，因为队列满了，`offer()` 返回 `false`，才走到「扩到 max」那一支。
- 容量账：核心 2 + 队列 3 + 扩容 6 = 11，所以 #12 必被拒。
- `after release: poolSize=2`：放行后闲了 2 秒（构造时 `keepAliveTime=2`），6 个非核心线程自己退了，核心 2 个留着。
- `ran by` 那一列是 `序号@线程名`，证明任务是被哪个线程接走的；空白代表它当时还在队列里没开跑。

## `queues`：只换队列

`core=2`、`max=8` 完全相同，喂同样 12 个堵住的任务，只换队列类型：

```
ArrayBlockingQueue(3)      accepted=11 rejected=1 poolSize=8 largest=8 queue=3
SynchronousQueue           accepted=8  rejected=4 poolSize=8 largest=8 queue=0
LinkedBlockingQueue()      accepted=12 rejected=0 poolSize=2 largest=2 queue=10
```

- 有界队列：排 3 个、扩 6 个、拒 1 个。
- `SynchronousQueue` 容量 0，`offer` 基本都失败，于是一律去加线程；到 8 之后开始拒。
- 无界队列 `offer` 永远成功，12 个全排队，`max=8` 一次都没被问到，`largest` 也是 2。

## `ctl`：一个 int 装两个数

反射读 `ctl`，拆高 3 位状态和低 29 位线程数：

```
moment                         ctl            state       workers
just constructed               -536870912     RUNNING     0
2 tasks submitted              -536870910     RUNNING     2
after shutdown()               2              SHUTDOWN    2
after workers exit             1610612736     TERMINATED  0
```

五种状态常量：

```
RUNNING     -536870912   0xE0000000
SHUTDOWN             0   0x00000000
STOP         536870912   0x20000000
TIDYING     1073741824   0x40000000
TERMINATED  1610612736   0x60000000
```

`shutdown()` 只改高 3 位，低 29 位的两个线程不动，所以 `-536870910` 变成 `2`。JDK 8 里 `ctl` 是 `AtomicInteger`，JDK 9 之后是 `int`，反射读的写法要跟着改。

## `reject`：四种拒绝策略

参数 `core=1 max=1` 队列容量 1，提交 3 个堵住的任务，第 3 个必定落到处理器上：

```
AbortPolicy (default)      3rd task -> threw RejectedExecutionException    0 ms   caller did: r-1
CallerRunsPolicy           3rd task -> no exception thrown              4009 ms   caller did: r-2,main,r-2
DiscardPolicy              3rd task -> no exception thrown                 0 ms   caller did: r-3
DiscardOldestPolicy        3rd task -> no exception thrown                 0 ms   caller did: r-4
```

`caller did` 记的是「哪些线程真的跑过这个任务」。`CallerRunsPolicy` 那一行的 `main` 就是主线程自己把被拒任务跑完了，任务里等 4 秒，所以 `execute()` 卡了 4 秒。

注意代码里任务用的是 `gate.await(4000, MILLISECONDS)` 而不是无超时的 `await()`。`CallerRunsPolicy` 会把任务退回主线程，无超时的话主线程就在等自己放行，直接死锁。

## `builtin`：三个工厂方法的真参数

```
newFixedThreadPool(2)      core=2  max=2            keepAlive=0   queue=LinkedBlockingQueue  cap=unbounded
newSingleThreadExecutor()  core=1  max=1            keepAlive=0   queue=LinkedBlockingQueue  cap=unbounded
newCachedThreadPool()      core=0  max=2147483647   keepAlive=60  queue=SynchronousQueue     cap=0
```

`newSingleThreadExecutor()` 返回的是包了一层的 `FinalizableDelegatedExecutorService`，这里的数字是沿继承链反射剥掉外壳后读的。

固定池跑 12 个堵住的任务：

```
accepted=12 poolSize=2 largest=2 queueSize=10 (queue type=LinkedBlockingQueue)
```

`max=2` 在这里无所谓——队列无界，第三道判断永远走不到。真正的风险是队列吃内存，堆撑爆时报的是 `OutOfMemoryError`，不是 `RejectedExecutionException`。

---

## 与源码的对应

`ThreadPoolExecutor.java`，JDK 1.8.0_171（`src.zip` 里那份）：

| 行 | 内容 |
|---|---|
| 382–383 | `COUNT_BITS = 32 - 3`、`CAPACITY = (1 << COUNT_BITS) - 1` |
| 394–395 | `workerCountOf` / `ctlOf` |
| 901 | `addWorker` |
| 916–918 | `wc >= (core ? corePoolSize : maximumPoolSize)` |
| 1046 | `getTask` |
| 1062 | `boolean timed = allowCoreThreadTimeOut \|\| wc > corePoolSize` |
| 1072–1074 | `timed ? poll(keepAliveTime) : take()` |
| 1342–1379 | `execute` 的四道判断 |
| 1393 / 1424 | `shutdown` / `shutdownNow` |
