# instantiation-lab

配套文章：[跟一次 new 走完：类怎么被加载进来，对象怎么被摆进内存](https://castleking1997.github.io/tech-blog/2026/12/25/class-to-object/)

四个程序，都不引第三方库，只用 JDK 自带的 `javac` / `java` / `javap`。实测环境 Oracle JDK 1.8.0_171，Windows，默认开压缩指针。

## 怎么跑

```bash
javac -encoding UTF-8 *.java
java -Dfile.encoding=UTF-8 ClassBirth
java -Dfile.encoding=UTF-8 AllocOnly
java -Dfile.encoding=UTF-8 KlassLink
java -Dfile.encoding=UTF-8 -XX:-UseCompressedOops KlassLink
javap -c -p NewTrace
javap -c -p 'NewTrace$Point'
```

`KlassLink` 和 `AllocOnly` 用 `sun.misc.Unsafe`，JDK 8 会有一句「内部专用 API」的编译警告，不影响运行。

## 每个程序看什么

| 程序 | 看的是哪一段 |
|---|---|
| `ClassBirth` | 类初始化与实例装配的顺序：静态部分一次、实例部分每次；编译期常量不触发初始化；建数组不初始化元素类型 |
| `AllocOnly` | `Unsafe.allocateInstance` 只分配不装配，字段停在零值、构造器没进、类指针已经在了 |
| `KlassLink` | 对象头第二格：同类实例共用一个类指针，不同类不一样；`-XX:-UseCompressedOops` 下指针变 8 字节、头变 16 |
| `NewTrace` | 一行 `new` 编译成 `new` / `dup` / `invokespecial` / `astore`；`<init>` 里父类构造器、字段初始化器、构造体三段的排列 |

## 本机读数（JDK 1.8.0_171）

`ClassBirth`：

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
== 读 C.CONST（编译期常量）
== 读 C.NOT_CONST（运行期常量）
C 静态块
== new A[3]（只建数组，不初始化元素类型）
== 结束：42 / 42 / 3
```

`AllocOnly`：

```
== 正常 new 一个
  [构造器执行] owner=张三 balance=100
  created=1 frozen=true
== Unsafe.allocateInstance：只分配，不装配
  owner=null  balance=0  frozen=false  created=1
  类指针还在吗 = true
```

`KlassLink`（压缩指针开）：

```
JVM 1.8.0_171，引用宽度 4 字节，对象头 12 字节
a1 的类指针 = 0xF800C043
a2 的类指针 = 0xF800C043   a1 与 a2 一样吗 = true
b1 的类指针 = 0xF800C081   b1 与 a1 一样吗 = false
```

类指针的具体数值每次运行都不同，有意义的是「同类相同、异类不同」。

## 对象布局的读数来自另一份代码

文里那张字段偏移表（`b@12 l@16 → 24`、`a@16 b@24 → 32`）和数组头对比（`new int[10]` 56 / 64 字节）用的是同一台机器上的 `LayoutLab`，命令是：

```bash
java -cp . LayoutLab offset
java -cp . LayoutLab array
java -XX:-UseCompressedOops -cp . LayoutLab array
java -Xmx128m -Xmn64m -XX:+PrintGC -cp . LayoutLab alloc
java -Xmx128m -Xmn64m -XX:+PrintGC -XX:-DoEscapeAnalysis -cp . LayoutLab alloc
```

代码在课程仓库 `Java面试课/code/lesson05/`，没有重复搬到这里。
