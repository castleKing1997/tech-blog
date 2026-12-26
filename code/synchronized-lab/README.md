# synchronized 实验：同一把锁被三个线程碰过之后

四个 mode，都在 `SynchronizedLab.java` 里。要看的只有一件事：**对象头的前 8 字节**。

## 环境

- Oracle JDK 1.8.0_171（本机 `D:\Program Files\Java\jdk1.8.0_171`）
- Windows，12 个逻辑核
- 控制台输出全英文，避免按 GBK 解码乱码

```
javac -encoding UTF-8 -d . SynchronizedLab.java
java -Xmx256m -XX:BiasedLockingStartupDelay=0 -cp . SynchronizedLab walk
```

`-Xmx256m` 不是必须的，只是本机跑多个 JVM 时防止堆预留失败。低 3 位就是锁类型：`001` 无锁、`101` 偏向、`00` 轻量级、`10` 重量级。

## `walk`：一条时间线

A 进门 → A 出门（线程不退出）→ B 进门 → C 在 B 还持锁时撞门。

```
jvm=1.8.0_171 cores=12
1. new Object()
   head=0x0000000000000005 low3=101 kind=101/biased
2. A inside synchronized (its first monitorenter)
   head=0x000000001605D805 low3=101 kind=101/biased
3. A left the block (thread still alive)
   head=0x000000001605D805 low3=101 kind=101/biased
4. B inside synchronized (A alive, A not in the block)
   head=0x0000000017CFF208 low3=00 kind=00/lightweight
5. C blocked on the same lock (B still holds it)
   head=0x00000000148336AA low3=10 kind=10/heavyweight
   C thread state=BLOCKED name=C tid=13
   C monitor info threadState=BLOCKED lockName=java.lang.Object@70dea4e lockOwner=B blockedCount=1
6. everybody left
   head=0x00000000148336AA low3=10 kind=10/heavyweight
```

怎么读：

- 第 1 行 `0x…05`：低 3 位 `101`，中间 54 位全 0，代表「允许被偏向，还没人来认领」。
- 第 2 行：中间那 54 位变成线程指针，头归 A 了。
- 第 3 行：**出锁一个字节都没写**。偏向锁退出不改头。
- 第 4 行：低 2 位 `00`，高 62 位是 B 栈上 Lock Record 的地址。A 还活着，所以走的是撤销（要停到安全点、确认 A 不在临界区）。
- 第 5 行：低 2 位 `10`，指针改指堆外的 ObjectMonitor。同一行下面 `lockOwner=B blockedCount=1` 是线程面板读出来的。
- 第 6 行不稳：我跑过一组头回到 `0x…01`（中间那串是 hash），也跑过一组停在 `10`。这一步取决于退出时序，别把它当结论，结论在前五行。

## `inflate`：200 轮争抢，有没有人停在轻量级

A 持锁 500µs，主线程立刻来抢，两个线程都结束后再读头。

偏向锁开着：

```
rounds=200 heavy=181 light=0 free=19
avg wait when inflated=1235us
```

关掉偏向锁（`-XX:-UseBiasedLocking`）：

```
rounds=200 heavy=200 light=0 free=0
avg wait when inflated=1259us
```

`light` 记的是「两个线程都走完之后头还停在 `00`」的对象数，两次都是 0。开着偏向时那 19 个 `free` 是 `001`：这个类在 40 次撤销之后失去偏向资格，新建对象直接 `001`，抢完又还原成 `001`。

## `bulk`：同一个类的 40 个对象，撤销计数 20 / 40

两个长期存活的线程轮流锁同一批 `H` 对象，读的都是临界区里那个头。

```
#1  atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked
#19 atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked
#20 atBirth=101/biased inside1=101/biased inside2=101/biased      afterRelease=101/biased
#21 atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked
#40 atBirth=101/biased inside1=101/biased inside2=00/lightweight  afterRelease=001/unlocked

rounds=40 afterReleaseBiased=1 afterReleaseTornDown=39
a fresh H() now: head=0x0000000000000001 kind=001/unlocked
```

配 `-XX:+TraceBiasedLocking` 再跑一遍，虚拟机自己会说：

```
* Beginning bulk revocation (kind == rebias) because of object 0x… , mark 0x…05 , type SynchronizedLab$H
Rebiased object toward thread 0x…
* Beginning bulk revocation (kind == revoke) because of object 0x… , mark 0x…05 , type SynchronizedLab$H
```

- 第 20 次撤销触发整类**批量重偏向**：第二个主人进门时头还是 `101`，主人已经换成它，头只被写了一次。
- 第 40 次触发整类**批量撤销**：之后 `new H()` 直接 `0x…01`，这个类不再有偏向资格。
- 其余 39 次是普通撤销：第二个主人进门前头被拆成 `001`，再重新拿轻量级锁，所以临界区里读到的 `00` 只活在这一段。

## `hash`：算过 identityHashCode 之后还偏得动吗

```
java -XX:BiasedLockingStartupDelay=0 -Xmx256m -cp . SynchronizedLab hash
```

```
1. new Object()                 head=0x0000000000000005 low3=101 kind=101/biased
2. identityHashCode=6d06d69c    head=0x0000006D06D69C01 low3=001 kind=001/unlocked
3. inside synchronized after the hash
                                head=0x000000000324F058 low3=00  kind=00/lightweight
4. after leaving                head=0x0000006D06D69C01 low3=001 kind=001/unlocked
```

hash 写进头里的那 54 位，和偏向标记要占的是同一块位置。所以第 2 行之后 `101` 不会再出现：加锁只能走轻量级，出锁之后头还原成带 hash 的 `001`。

## 与字节码的对应
一句 `synchronized (o) { }` 在字节码里：

```
3: monitorenter
5: monitorexit
11: monitorexit      ← 异常路径上的那一个
```

`javap -c -p -cp . SynchronizedLab` 就能看到 `enterOnce` 这一段。

## 坑

- 不加 `-XX:BiasedLockingStartupDelay=0`，新建对象是 `0x…01`，偏向整条路走不到（JDK 8 默认等 4 秒才启用偏向）。
- **撤销要看线程是否存活**：本实验里 A 出锁后挂住不退出，撤销才是「当前没在临界区但要翻栈」那条路。
- **同一个类反复做撤销，会踩整类阈值**：20 次批量重偏向、40 次整类禁偏，之后怎么跑都不再出现 `101`。所以 `bulk` 用自定义类 `H`，不拿 `Object` 做。
- 读 `ThreadInfo.getLockName()` 会顺带算出 identityHashCode，写进头里：这就是第 6 行出现一串 hash 的原因。hash 和偏向标记抢同一块位置，算过 hash 的对象此后偏不了向。
- 临界区外面读到的头是**还原后**的值。判断「撤销还是重偏向」必须在 `synchronized` 里面读，`walk` 的第 4 行、`bulk` 的 `inside1/inside2` 都是这么取的。

