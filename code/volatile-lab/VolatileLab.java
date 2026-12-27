import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * volatile 实验：可见性、原子性、以及编译出来的一条 lock 指令。
 * 控制台输出全英文。
 *
 *   java -Xmx256m -cp . VolatileLab see      # 非 volatile 标志位，默认 JIT
 *   java -Xint  -Xmx256m -cp . VolatileLab see   # 解释执行，同一个程序
 *   java -Xmx256m -cp . VolatileLab dirty    # volatile 上的 i++
 *   java -XX:+UnlockDiagnosticVMOptions -XX:+PrintAssembly ... VolatileLab asm
 */
public class VolatileLab {

    // ---------------------------------------------------------------- fields

    static int plainInt;              // 普通字段
    static volatile int volInt;       // volatile 字段
    static volatile int[] volArr = new int[1];   // 引用是 volatile，元素不是

    static boolean flagPlain;         // 非 volatile 标志位
    static volatile boolean flagVol;  // volatile 标志位

    static volatile int dirtyVol;     // 给 dirty 用的 volatile 计数器
    static int dirtyPlain;            // 对照：普通计数器

    // -------------------------------------------------------------- mode: see

    /**
     * 子线程 50ms 后把标志位置 true，主线程在 while 里等，最多等 3 秒。
     * 退出方式只有一种：主线程真的看见了新值。
     */
    static void see() throws Exception {
        section("see: can the reader ever see the write?");
        System.out.println("jit mode is printed by the JVM; the loop waits at most 3000ms");

        runOneFlag("plain boolean (no volatile)", false);
        runOneFlag("volatile boolean", true);
    }

    /** 只读非 volatile 的标志位，读到就返回 true，到点就返回 false。 */
    static boolean waitPlain(long deadline) {
        while (System.nanoTime() < deadline) {
            if (flagPlain) {
                return true;
            }
        }
        return false;
    }

    /** 同样的循环，只差这一个是 volatile。 */
    static boolean waitVolatile(long deadline) {
        while (System.nanoTime() < deadline) {
            if (flagVol) {
                return true;
            }
        }
        return false;
    }

    static void runOneFlag(String label, boolean useVolatile) throws Exception {
        flagPlain = false;
        flagVol = false;

        Thread writer = new Thread(new Runnable() {
            public void run() {
                sleepMs(50);
                if (useVolatile) {
                    flagVol = true;
                } else {
                    flagPlain = true;
                }
            }
        }, "writer");
        writer.setDaemon(true);
        writer.start();

        long t0 = System.nanoTime();
        long deadline = t0 + 3000L * 1000 * 1000;
        boolean seen = useVolatile ? waitVolatile(deadline) : waitPlain(deadline);
        long us = (System.nanoTime() - t0) / 1000;
        System.out.println("  " + label + ": " + (seen ? "SEEN after " + us + "us" : "TIMEOUT 3000ms, never seen"));
        writer.join(500);
    }

    // ------------------------------------------------------------ mode: dirty

    /** 两个线程各做 N 次 i++，join 之后看最后的值。200k 次的正确答案是 200000。 */
    static void dirty() throws Exception {
        section("dirty: i++ is three steps, volatile does not help");
        int n = 100000;

        int v = runIncrement(false, n);
        System.out.println("  plain int    : 2 threads x " + n + "  ->  " + v + "   (lost " + (2 * n - v) + ")");

        int v2 = runIncrement(true, n);
        System.out.println("  volatile int : 2 threads x " + n + "  ->  " + v2 + "   (lost " + (2 * n - v2) + ")");
    }

    static int runIncrement(boolean useVolatile, int n) throws Exception {
        dirtyVol = 0;
        dirtyPlain = 0;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(2);
        for (int t = 0; t < 2; t++) {
            Thread th = new Thread(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    for (int i = 0; i < n; i++) {
                        if (useVolatile) {
                            dirtyVol++;      // 读、加、写，三步
                        } else {
                            dirtyPlain++;
                        }
                    }
                    done.countDown();
                }
            }, "inc-" + t);
            th.start();
        }
        start.countDown();
        done.await();
        return useVolatile ? dirtyVol : dirtyPlain;
    }

    // -------------------------------------------------------------- mode: asm

    static void writePlain(int v) {
        plainInt = v;
    }

    static void writeVolatile(int v) {
        volInt = v;
    }

    static void writeArrayElement(int v) {
        volArr[0] = v;          // 引用是 volatile，这一步只是普通数组写
    }

    static int readPlainLoop(int n) {
        int s = 0;
        for (int i = 0; i < n; i++) {
            s += plainInt;
        }
        return s;
    }

    static int readVolatileLoop(int n) {
        int s = 0;
        for (int i = 0; i < n; i++) {
            s += volInt;
        }
        return s;
    }

    /** 每次只读一次，不做别的，用来量「一发读」的耗时。 */
    static int readPlainOnce(int n) {
        int s = 0;
        for (int i = 0; i < n; i++) {
            s += plainInt;
        }
        return s;
    }

    /** 同上，但读的是 volatile 字段。 */
    static int readVolatileOnce(int n) {
        int s = 0;
        for (int i = 0; i < n; i++) {
            s += volInt;
        }
        return s;
    }

    // ----------------------------------------------------------- mode: atomic

    static volatile int[] arrCell = new int[1];
    static final AtomicIntegerArray atomicArr = new AtomicIntegerArray(1);

    /** 两个线程各加 10 万次：volatile 数组的元素 vs AtomicIntegerArray 的槽位。 */
    static void atomic() throws Exception {
        section("atomic: volatile array element vs AtomicIntegerArray, 2 threads x 100000");

        arrCell[0] = 0;
        runTwoThreadsAdd(false);
        System.out.println("  volatile int[] element : " + arrCell[0] + "  (lost " + (200000 - arrCell[0]) + ")");

        atomicArr.set(0, 0);
        runTwoThreadsAdd(true);
        System.out.println("  AtomicIntegerArray[0]  : " + atomicArr.get(0) + "  (lost " + (200000 - atomicArr.get(0)) + ")");
    }

    static void runTwoThreadsAdd(final boolean useAtomic) throws Exception {
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(2);
        for (int t = 0; t < 2; t++) {
            Thread th = new Thread(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    for (int i = 0; i < 100000; i++) {
                        if (useAtomic) {
                            atomicArr.incrementAndGet(0);   // 一条 lock cmpxchg 做完读改写
                        } else {
                            arrCell[0]++;                   // 读、加、写三步，元素没有 volatile 语义
                        }
                    }
                    done.countDown();
                }
            }, "add-" + t);
            th.start();
        }
        start.countDown();
        done.await();
    }

    // ------------------------------------------------------------- mode: rate

    /** 写一次，参数变化一下，避免被当成同一个值。 */
    static void writePlainOnce(int n) {
        for (int i = 0; i < n; i++) {
            plainInt = i;
        }
    }

    static void writeVolatileOnce(int n) {
        for (int i = 0; i < n; i++) {
            volInt = i;
        }
    }

    /** 两个读循环各跑 5 轮，每轮 5000 万次，报 ns/op；写同理。 */
    static void rate() {
        section("rate: one read and one write, plain vs volatile (5 rounds x 50M)");
        int n = 50000000;
        for (int round = 1; round <= 5; round++) {
            long t0 = System.nanoTime();
            int a = readPlainOnce(n);
            long t1 = System.nanoTime();
            int b = readVolatileOnce(n);
            long t2 = System.nanoTime();
            writePlainOnce(n);
            long t3 = System.nanoTime();
            writeVolatileOnce(n);
            long t4 = System.nanoTime();
            System.out.println("  round " + round
                    + "  read plain=" + String.format("%.2f", (t1 - t0) / (double) n)
                    + "  read volatile=" + String.format("%.2f", (t2 - t1) / (double) n)
                    + "  write plain=" + String.format("%.2f", (t3 - t2) / (double) n)
                    + "  write volatile=" + String.format("%.2f", (t4 - t3) / (double) n)
                    + "  (sink=" + (a + b) + ")");
        }
    }

    /** 把上面几个方法各跑很多次，让 C2 编译它们；汇编用 -XX:CompileCommand=print 单独打。 */
    static void asm() {
        section("asm: run the five methods hot, assembly is printed by the JVM");
        int sink = 0;
        for (int round = 0; round < 200000; round++) {
            writePlain(round);
            writeVolatile(round);
            writeArrayElement(round);
            sink += readPlainLoop(16);
            sink += readVolatileLoop(16);
            if (waitPlain(System.nanoTime())) sink++;
            if (waitVolatile(System.nanoTime())) sink++;
        }
        System.out.println("  sink=" + sink);
        System.out.println("  (assembly goes to stdout with -XX:+PrintAssembly)");
    }

    // ---------------------------------------------------------------- utils

    static void section(String title) {
        System.out.println();
        System.out.println("== " + title + " ==");
    }

    static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "see";
        System.out.println("jvm=" + System.getProperty("java.version")
                + " cores=" + Runtime.getRuntime().availableProcessors());
        System.out.println("low3 hint: volatile is a flag bit in the field, not a separate lock");

        if ("see".equals(mode)) see();
        else if ("dirty".equals(mode)) dirty();
        else if ("asm".equals(mode)) asm();
        else if ("rate".equals(mode)) rate();
        else if ("atomic".equals(mode)) atomic();
        else System.out.println("modes: see | dirty | atomic | rate | asm");
    }
}




