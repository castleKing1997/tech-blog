---
layout: default
title: 跟一次 new 走完：类怎么被加载进来，对象怎么被摆进内存
description: 同一份 .class 用两个加载器加载，就是两个类；一个只有两个 int 的对象占 24 字节；两千万次 new 可以一次 GC 都不发生。每一步给字节码位置和本机读数。
date: 2026-12-25
tags: [java, jvm, classloading, memory]
---

先做两个实验。

把同一个 `Demo.class` 用两个不同的加载器各加载一次，各 `new` 一个。

`k1 == k2` 是 `false`。把其中一个强转成 `Demo` 类型，抛 `ClassCastException`。`Demo` 的静态块还打印了两遍。

同一份字节码、同一个文件名，JVM 认的是两个类。

第二个实验。两个类，字段一样，只是写的顺序不同：

```java
class BoolThenLong { boolean b; long l; }
class LongThenBool { long x; boolean b; }
```

读出来的字段偏移一模一样：`b@12`、`l@16`，都是 24 字节。顺序反着写，内存布局一个字节都不差。

换成 `class TwoLongs { long a; long b; }`，`a` 落在 16、`b` 落在 24，一共 32 字节——12 到 16 那 4 个字节空着，没法用。

第三个：循环里 `new` 两千万个只有两个 `int` 的对象，`-Xmx128m` 跑。14 毫秒结束，GC 日志一片空白。加上 `-XX:-DoEscapeAnalysis`，同一条命令，79 毫秒，8 次 GC。

这三件事都不是背出来的，是看现场看出来的。

所以这篇只跟一次 `new` 走完全程：类的加载 → 链接 → 初始化 → 分配 → 装配 → 对象头 → 逃逸分析把这一整段抹掉。每一步给三样东西：字节码或源码在哪儿、此刻内存里是什么样、那句流传最广的话在这一步对不对。

先给框架：

1. **类的身份是「名字 + 定义它的加载器」**，不是文件名。加载器换了，同名同类就是两个类。
2. **分配和装配是两条指令**：`new` 只给一块全零内存，`invokespecial` 进去才填值。
3. **字段先按宽度排、再回头填缝**，最后对齐到 8 字节。顺序影响的是占几字节，不影响逻辑。

读数全部来自本机：Oracle JDK 1.8.0_171 / Windows，默认开压缩指针。代码在文末 `code/instantiation-lab`，`javac` 加 `java` 就能复现。

例子造得极小：一个类、两个字段、三个对象。只有小到这个程度，对象头里的 8 个字节才能一行一行打出来看。

---

## 第 0 步：一行 `new`，编译出来是四条指令

源码一行 `Point p = new Point();`，`javap -c` 出来是这样：

```
0: new           #2   // class NewTrace$Point
3: dup
4: invokespecial #3   // Method NewTrace$Point."<init>":()V
7: astore_1
```

四条指令各管一件事：

- `new`：按 `Point` 的模板要一块内存，对象头写好，字段全是 0。
- `dup`：引用复制一份留在栈顶，因为下一条指令会把它用掉。
- `invokespecial`：调 `Point.<init>`，也就是构造器。
- `astore_1`：把引用存进局部变量 1，也就是 `p`。

要紧的是第一行和第三行是两条指令。**分配是一个动作，装配是另一个动作**，后面所有现象都从这儿长出来。

`<init>` 里面长这样（类里是 `int x = 7; int y; Point() { y = 9; }`）：

```
0: aload_0
1: invokespecial #1   // Method java/lang/Object."<init>":()V   ← 先调父类构造器
4: aload_0
5: bipush  7
7: putfield #2        // Field x:I                                ← 字段初始化器
10: aload_0
11: bipush 9
13: putfield #3       // Field y:I                                ← 构造器体
16: return
```

父类构造器、字段初始化器、构造体，三段的顺序不是约定，是字节码里就是这么排的。

问题来了：这两条指令执行的时候，`Point` 这个类得已经在内存里。类是怎么进来的？

---

## 第 1 步：类先进来，才有模板

`new` 指令的操作数里有个常量池下标，解析出来是这个类的元数据。类没加载过，这一步就无从谈起。

先看加载器本身：

```
ClassLoaderLab 的加载器 = sun.misc.Launcher$AppClassLoader@73d16e93
  往上一层 parent      = sun.misc.Launcher$ExtClassLoader@15db9742
  再往上一层           = null
String 的加载器 = null  ← null 就代表 Bootstrap
```

往上数两层到 `null`，`null` 就是 Bootstrap。JDK 9 之后这三层改叫 Bootstrap、Platform、App，结构还是三层。

再看双亲委派。写一个自己的加载器，让它去请求 `java.util.HashMap`：

```
用自定义加载器请求 java.util.HashMap：
  实际加载器 = null（Bootstrap）
  和 HashMap.class 是同一个吗 = true
```

自定义加载器在 `findClass` 里明明能读字节，但请求先被顶到最上层，Bootstrap 找到了就直接返回，它没有插手的机会。

源码就在 `ClassLoader` 里，`loadClass` 那一小段一共四步：

```java
protected Class<?> loadClass(String name, boolean resolve) {
    synchronized (getClassLoadingLock(name)) {
        Class<?> c = findLoadedClass(name);          // 1. 自己这儿有没有现成的
        if (c == null) {
            if (parent != null) c = parent.loadClass(name, false);  // 2. 先问父亲
            else c = findBootstrapClassOrNull(name);
            if (c == null) c = findClass(name);      // 3. 父亲没有，才自己找
        }
        if (resolve) resolveClass(c);                // 4. 需要的话做链接
        return c;
    }
}
```

「双亲委派」就是第 2 步和第 3 步的先后顺序，别的没有了。

那这个顺序能不能改？能，但得改对地方。

```
守规矩的加载器（只重写 findClass）：
  加载 Demo → class Demo   定义者 = sun.misc.Launcher$AppClassLoader@...
  ↑ findClass 里能自己读字节，但父类先被问，App 找到了，没它的事

打破委派的加载器（重写 loadClass，先自己找）：
  加载 Demo → class Demo   定义者 = BreakingLoader(本人)
  ↑ 同一份字节，顺序倒过来，类就归自己了
```

只重写 `findClass` 是改不动顺序的，因为它排在父亲后面。

认到这儿，那个 `false` 就有了解释：

```
k1 = class Demo   定义它的加载器 = BreakingLoader(loader-A)
k2 = class Demo   定义它的加载器 = BreakingLoader(loader-B)

k1 == k2          ? false
k1 == Demo.class  ? false
```

JVM 判断「是不是同一个类」用的是 名字加定义它的加载器。所以同一份字节进两次，得到两个类型，各自的静态变量也是两份——实验里 `Demo` 的静态块确实跑了两次，一次是自定义加载器 new 的，一次是 App 加载器 new 的。

用反射调 `hello()` 是通的，强转就炸：

```
强转失败：java.lang.ClassCastException
  因为 o1 的类是 Demo，由 BreakingLoader(loader-A) 定义；
  而 Demo 这个类型由 sun.misc.Launcher$AppClassLoader@73d16e93 定义。
```

顺带说个常被问到的点：`loadClass` 和 `Class.forName` 拿到的常常是同一个 `Class`，区别在初始化。

```
ClassLoader.loadClass("LoadOnly") → 拿到 LoadOnly，静态块没出现
Class.forName("LoadOnly")         → 静态块执行了
c1 == c2 ? true
```

`loadClass` 默认只到「加载 + 链接」，`Class.forName` 默认带初始化（`forName(name, true, loader)` 的第二个参数就是它）。不是加载出两个类，是一份类、初始化补上了。

还有一道保险在委派之外：把要自己定义的类名换成 `java.lang.String`，会抛

```
java.lang.SecurityException: Prohibited package name: java.lang
```

`java.*` 开头的一律不许自己定义。名字和加载器都拦不住的情况下，这一层兜底。

---

## 第 2 步：初始化按什么顺序跑

类被加载、链接完，还没「初始化」。初始化才是跑 `<clinit>`、把静态字段填上的那一步。

一个程序把顺序全打出来：

```java
static class A {
    static int sx = v("A 静态字段 sx");
    static { p("A 静态块"); }
    int f = v("A 字段 f 初始化");
    A() { p("A 构造器体"); }
    static int v(String t) { p(t); return 1; }
}

static class B extends A {
    static int sy = v("B 静态字段 sy");
    static { p("B 静态块"); }
    int g = v("B 字段 g 初始化");
    B() { p("B 构造器体"); }
}
```

`main` 里只 `new B()` 两次，中间不碰别的东西：

```
== main 开始：B 这个类还没被初始化
A 静态字段 sx
A 静态块
B 静态字段 sy
B 静态块
A 字段 f 初始化
A 构造器体
B 字段 g 初始化
B 构造器体
== 第二次 new B：类的部分不再出现
A 字段 f 初始化
A 构造器体
B 字段 g 初始化
B 构造器体
```

前六行只出现一次，后四行每次都出现。这就是「类初始化一次、对象装配每次」。

顺序也在里面：父类静态部分 → 子类静态部分 → 父类字段 → 父类构造体 → 子类字段 → 子类构造体。

静态部分严格按源码顺序，`<clinit>` 里就是一串 `putstatic` 加调用：

```
static {};
  Code:
     0: ldc           #7    // String A 静态字段 sx
     2: invokestatic  #3    // Method v:(Ljava/lang/String;)I
     5: putstatic     #8    // Field sx:I
     8: ldc           #9    // String A 静态块
    10: invokestatic  #6    // Method p:(Ljava/lang/String;)V
    13: return
```

同一个程序还顺手验了两件事。

读一个编译期常量，不触发初始化：

```
== 读 C.CONST（编译期常量）
== 读 C.NOT_CONST（运行期常量）
C 静态块
```

`C.CONST` 是 `static final int CONST = 42`，值在编译时被内联进 `main` 的字节码里，运行期根本不访问 `C`。`C.NOT_CONST = Integer.parseInt("42")` 得跑代码才算得出来，所以静态块出现了。

`new A[3]` 也不初始化 `A`：建的是一个数组对象，元素类型只是记在头里，没被真正用到。

到这里，JVM 手里有一份完整的类元数据：有多少字段、每个字段什么类型、父类是谁、`<clinit>` 和 `<init>` 在哪儿、**这个类的实例要占多少字节、每个字段在哪个偏移**。

后面分配对象，就是照这份元数据来的。

---

## 第 3 步：分配：先给一块全零的内存

`new` 只做两件事：按模板算好的大小拿一块内存，把头写好。字段一律 0、`null`、`false`。

想单独看这一步，可以绕过构造器直接分配。`Unsafe.allocateInstance` 就是干这个的：

```java
static class Account {
    static int created;
    final String owner;
    long balance;
    boolean frozen = true;
    Account(String owner, long balance) {
        created++;
        this.owner = owner;
        this.balance = balance;
        System.out.println("  [构造器执行] owner=" + owner + " balance=" + balance);
    }
}
```

跑出来：

```
== 正常 new 一个
  [构造器执行] owner=张三 balance=100
  created=1 frozen=true
== Unsafe.allocateInstance：只分配，不装配
  owner=null  balance=0  frozen=false  created=1
  类指针还在吗 = true
```

三件事一眼能看出来：

- `owner` 是 `null`、`balance` 是 `0`、`frozen` 是 `false`——字段初始化器 `boolean frozen = true` 一次都没跑。零值就是 `false`，不是 `true`。
- 静态计数 `created` 还是 1，构造器确实没进去。
- `b.getClass()` 还是 `Account`。**类指针在分配那一刻就写进对象头了**，那时候对象还没有任何字段值。

所以「分配」这件事，和「装配」在时间上是分开的，在字节码上也是两条指令。

源码位置：`new` 指令进 `InterpreterRuntime::_new`（`hotspot/src/share/vm/interpreter/interpreterRuntime.cpp`），转到 `InstanceKlass::allocate_instance`，再进 `CollectedHeap::obj_allocate`。小对象默认走 TLAB——每个线程在堆里占一小块，分配就是在自己的 TLAB 里把指针往前挪，不用每次都去抢堆顶。

大小和偏移不用现算。它们在链接阶段就已经算好，存在类元数据里，`allocate_instance` 直接读。

---

## 第 4 步：装配：`<init>` 里按什么顺序填

回到第 2 步那段输出，后四行是每次 `new` 都跑的部分：

```
A 字段 f 初始化
A 构造器体
B 字段 g 初始化
B 构造器体
```

对应到字节码，`A.<init>` 就是三段：

```
0: aload_0
1: invokespecial #1   // Object."<init>":()V          ← 父类构造器
4: aload_0
5: ldc           #2   // String A 字段 f 初始化
7: invokestatic  #3   // v:(Ljava/lang/String;)I
10: putfield      #4  // Field f:I                      ← 字段初始化器
13: ldc           #5  // String A 构造器体
15: invokestatic  #6  // p:(Ljava/lang/String;)V        ← 构造器体
18: return
```

所以构造器体里读到的字段，一定已经是初始化器算过的值；反过来，想在字段初始化器里读构造器参数，读不到。

`frozen = true` 这种写法只是把赋值挪进了 `<init>`，没有别的魔法。`allocateInstance` 跳过 `<init>`，`frozen` 就停在零值 `false` 上。

---

## 第 5 步：装完之后，这块内存长什么样

对象头两格。第一格 8 字节 Mark Word，第二格类指针（压缩指针下 4 字节，头一共 12 字节）。

Mark Word 会被复用，同一块内存四种样子：

```
刚 new 出来        0x0000000000000001
调过 hashCode()    0x0000007D4991AD01   ← hash 0x7d4991ad 被整体左移 8 位
synchronized 里    0x00000002A3F438     ← 低 2 位 00，值指向栈上的 Lock Record
出锁之后           0x0000007D4991AD01   ← 还原，hash 没丢
```

第二行值得盯三秒：`0x7d4991ad` 左移 8 位塞进 bit 8–38，这就是 OpenJDK 源码里 `hash_shift = 8` 的字面意思。

加 `-XX:BiasedLockingStartupDelay=0` 再跑一次，同一个 `new Object()` 出来是 `0x0000000000000005`（低 3 位 `101`，可偏向未偏向）；只要算过一次 `hashCode()`，就变成 `0x0000007D4991AD01`，回不去了——hash 和偏向标记抢的是同一块地方。

第二格是类指针，也就是第 1 步加载出来的那份元数据的地址：

```
JVM 1.8.0_171，引用宽度 4 字节，对象头 12 字节
a1 的类指针 = 0xF800C043
a2 的类指针 = 0xF800C043   a1 与 a2 一样吗 = true
b1 的类指针 = 0xF800C081   b1 与 a1 一样吗 = false
```

同一类的两个实例共用一个指针，不同类的不一样。关掉压缩指针：

```
JVM 1.8.0_171，引用宽度 8 字节，对象头 16 字节
a1 的类指针 = 0x0000000025D915B8
b1 的类指针 = 0x0000000025D919F0
```

指针从 4 字节变 8 字节，头从 12 变 16。具体数值每次运行都不同，有意义的是「同类相同、异类不同」。

再往后才是字段。几个类的实测：

```
Empty        （无字段）                     → 16   （12 补 4）
OneByte      （b）              b@12        → 16   （13 补 3）
BoolThenLong （b, l）           b@12 l@16   → 24
LongThenBool （x, b）           b@12 x@16   → 24   ← 和上一行完全一样
TwoLongs     （a, b）           a@16 b@24   → 32   ← 12→16 白丢 4
IntThenLong  （a, l）           a@12 l@16   → 24   ← 4 字节的 int 正好填进那道缝
TwoIntsThenLong（a, b, l）      a@12 l@16 b@24 → 32  ← 缝被 a 占满，b 只能排到 long 后面
Mixed        （b, l, c, i）     i@12 l@16 c@24 b@26 → 32
```

<figure>
  <img src="{{ '/assets/img/object-bytes.svg' | relative_url }}" alt="三种对象的字节级布局：两个字段的对象 24 字节，两个 long 的对象 32 字节且 12 到 16 空着，int[10] 是 56 字节，其中头部 16 字节含 4 字节 length">
  <figcaption>同一套规则下摆出来的三种对象：填缝、白丢、数组头多一个 length。</figcaption>
</figure>

规则只有一句：**按宽度从大到小分组，每个字段放进第一个既满足自己对齐、又还空着的位置，最后整体向上取整到 8。**

所以 `BoolThenLong` 和 `LongThenBool` 结果一样——`boolean` 最后都落进 12 那道缝里；而 `TwoLongs` 没有 1/2/4 字节的字段可填，12 到 16 就只能空着。

最后一行最值得看：同一个类里两个 `int`，`a` 落在 12，`b` 落在 24。不是「同类字段挨着放」，是「谁先抢到空位谁就在前面」。

数组多 4 字节 `length`：

```
压缩指针开（默认）                关掉 -XX:-UseCompressedOops
  int[]     首元素偏移 16           首元素偏移 24
  long[]    首元素偏移 16           首元素偏移 24
  Object[]  首元素偏移 16           首元素偏移 24
  引用元素宽度 4                    8
  new int[10] = 16 + 40 = 56        = 24 + 40 = 64
```

同一份代码，只差一个 VM 参数。

---

## 第 6 步：逃逸分析把这一整段抹掉

前面五步是「对象真被创建出来」的流程。现在换个前提：对象没跑出方法。

```java
for (int i = 0; i < 20000000; i++) {
    Point p = new Point(i, i + 1);
    sink += p.x + p.y;
}
```

`-Xmx128m -Xmn64m -XX:+PrintGC`：

```
循环 20000000 次，每次 new 一个 Point，只取它的两个字段
耗时 14 ms，sink=400000000000000，在此期间没有任何一次 GC
```

两千万个对象、128 MB 堆，一次 GC 都没有。加上 `-XX:-DoEscapeAnalysis`：

```
[GC (Allocation Failure)  49152K->760K(122880K), 0.0014241 secs]
[GC (Allocation Failure)  49912K->776K(122880K), 0.0006128 secs]
...（共 8 次）
耗时 79 ms
```

差在哪儿？`p` 没传出这个方法，C2 编译时做逃逸分析，发现它的两个字段只在方法内部被读，就把这个对象拆成两个局部变量，`new`、`<init>`、`putfield` 三条指令一起消失。这叫标量替换。

所以「栈上分配」这个说法是不准的：真在栈上分配两千万个对象，栈早溢出了。实际是**根本没有分配**，字段变成了栈帧里的两个临时值，或者干脆只留在寄存器里。

问题来了：为什么你在自己机器上跑同样的循环，看不到 14 毫秒？

因为逃逸分析属于 C2 的优化，只在方法热起来之后才做。循环次数太少、方法没被编译，那三条指令就一条不少地执行，GC 该出现还是出现。优化只对热代码生效。

<figure>
  <img src="{{ '/assets/img/class-to-object.svg' | relative_url }}" alt="从 .class 到一个可用对象的流程：加载、链接、初始化各只做一次，分配、装配、使用每次都做，逃逸分析生效时分配和装配整段被删掉">
  <figcaption>左半段一辈子只跑一次，右半段每个对象跑一次，最后一步可能一次都不跑。</figcaption>
</figure>

---

## 最后，把这条线收一下

一次 `new` 的完整行程：

1. 编译期：`new Point()` 拆成 `new` + `dup` + `invokespecial` + `astore`
2. 第一次用到 `Point`：`loadClass` 先问父亲，父亲没有才自己 `findClass` 读字节
3. 链接：验证字节、准备静态字段（零值）、解析常量池；这一步算好实例大小和字段偏移
4. 初始化：父类 `<clinit>` → 子类 `<clinit>`，静态字段与静态块按源码顺序
5. `new` 指令：按算好的大小分配，走 TLAB，头写 Mark Word 和类指针，字段全零
6. `invokespecial`：进 `<init>`，先父类构造器，再字段初始化器，最后构造体
7. 用的时候：字段按偏移读，类指针用来找回类元数据
8. 如果这个方法够热、对象没逃出去：第 5、6 步整段被删，字段被拆成局部变量

压成三句话：

- **类的身份是名字加定义它的加载器**。加载器不同，同名同类就是两个类型，静态状态也是两份。
- **分配和装配是两条指令**。`new` 只给一块全零内存，值进不进得去，看 `<init>` 跑没跑。
- **布局按宽度排、回头填缝、对齐到 8**。字段怎么写不影响逻辑，影响的是这个对象占 24 还是 32 字节。

走完这六步再看那几句常见的说法，它们各自都对，只是都对在某个前提上：说「静态变量只有一份」的前提是同一个加载器；说「一个对象就那么几字节」的前提是压缩指针和这套对齐规则没变；说「`new` 一定分配内存」的前提是这段代码还没被 JIT 编译热。

前提一换，结论就得改口。

---

## 配套代码

四个程序，都在 `code/instantiation-lab`，编译运行方式见那里的 README：

| 程序 | 跟的是哪一段 |
|---|---|
| `ClassBirth` | 类初始化与实例装配的顺序，静态部分一次、实例部分每次 |
| `AllocOnly` | `allocateInstance` 只分配不装配，字段停在零值 |
| `KlassLink` | 对象头里的类指针：同类相同、异类不同、压缩开关 |
| `NewTrace` | 一行 `new` 的字节码，以及 `<init>` 里三段的排列 |

不想开 JDK 的话，[对象字节演算器与自测题]({{ '/demo/class-birth/' | relative_url }})在浏览器里就能把字段摆一遍、算出偏移和总字节，附五道可以直接对答案的选择题。

**边界说明**：实测环境 Oracle JDK 1.8.0_171 / Windows，默认开压缩指针；类指针和 Mark Word 的具体数值每次运行都不同，文中看的是「相同还是不同」「哪几位有变化」，不是那几个十六进制数字本身。第 5 步的布局读数与 `-XX:-UseCompressedOops` 的对比是两次独立运行，别把两轮的数字混着对账。
