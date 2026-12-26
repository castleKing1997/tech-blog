import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import sun.misc.Unsafe;

/**
 * synchronized 实验：同一把锁被三个线程依次碰过之后，对象头上发生了什么。
 *
 * 三个 mode：
 *   walk    - 一条时间线：A 进门（偏向）-> A 出门（不写回）-> B 进门（撤销，轻量级）
 *             -> A 在 B 还持锁时再进门（膨胀，重量级），每步读对象头 + 线程状态
 *   inflate - 200 轮：A 持锁 500us，B 立刻来抢，两线程结束后读对象头归类，
 *             看「停在轻量级上等锁」到底有几个
 *   bulk    - 同一个类的 40 个对象，依次被 A 偏向、再被 B 抢，看撤销计数到 20 / 40 时头怎么变
 *
 * 只读对象头前 8 字节（Unsafe.getLong(o, 0L)），不引第三方库、不挂 javaagent。
 * 低 3 位就是锁类型：001 无锁 / 101 偏向 / 00 轻量级 / 10 重量级。
 */
public class SynchronizedLab {

    static final Unsafe U;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
        } catch (Exception e) {
            throw new RuntimeException("no Unsafe", e);
        }
    }

    static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "walk";
        System.out.println("jvm=" + System.getProperty("java.version")
                + " cores=" + Runtime.getRuntime().availableProcessors());
        System.out.println("low3: 001=unlocked 101=biased 00=lightweight 10=heavyweight");
        System.out.println();

        if ("walk".equals(mode)) walk();
        else if ("inflate".equals(mode)) inflate();
        else if ("bulk".equals(mode)) bulk();
        else if ("hash".equals(mode)) hash();
        else System.out.println("unknown mode: " + mode);
    }

    // ---------------------------------------------------------------- walk

    static void walk() throws Exception {
        section("walk: three threads touch the same lock");

        final Object o = new Object();
        printHead("1. new Object()", o, null);

        final CountDownLatch aIn = new CountDownLatch(1);
        final CountDownLatch aRelease = new CountDownLatch(1);
        final CountDownLatch aExit = new CountDownLatch(1);
        final CountDownLatch aForever = new CountDownLatch(1);

        Thread a = new Thread(new Runnable() {
            public void run() {
                synchronized (o) {
                    aIn.countDown();
                    await(aRelease);
                }
                aExit.countDown();
                await(aForever);            // 线程一直活着：撤销偏向时它必须在世
            }
        }, "A");
        a.setDaemon(true);
        a.start();
        aIn.await();
        printHead("2. A inside synchronized (its first monitorenter)", o, a);

        aRelease.countDown();
        aExit.await();
        printHead("3. A left the block (thread still alive)", o, a);

        final CountDownLatch bIn = new CountDownLatch(1);
        final CountDownLatch bRelease = new CountDownLatch(1);
        Thread b = new Thread(new Runnable() {
            public void run() {
                synchronized (o) {
                    bIn.countDown();
                    await(bRelease);
                }
            }
        }, "B");
        b.setDaemon(true);
        b.start();
        bIn.await();
        printHead("4. B inside synchronized (A alive, A not in the block)", o, b);

        Thread c = new Thread(new Runnable() {
            public void run() {
                synchronized (o) {
                    // 抢到锁才会走到这里
                }
            }
        }, "C");
        c.setDaemon(true);
        c.start();
        TimeUnit.MILLISECONDS.sleep(300);
        printHead("5. C blocked on the same lock (B still holds it)", o, b);
        printThread("   C thread state", c);
        printLockInfo("   C monitor info", c);

        bRelease.countDown();
        b.join();
        c.join();
        printHead("6. everybody left", o, null);
        System.out.println();
        System.out.println("note: hex tails change every run; only the low 3 bits and whether a pointer is there are stable");
    }

    // -------------------------------------------------------------- inflate

    static void inflate() throws Exception {
        section("inflate: 200 rounds, does anyone stop at lightweight while waiting?");

        int rounds = 200;
        int heavy = 0, light = 0, free = 0;
        long totalWait = 0;

        for (int i = 1; i <= rounds; i++) {
            final Object o = new Object();
            final CountDownLatch inA = new CountDownLatch(1);

            Thread a = new Thread(new Runnable() {
                public void run() {
                    synchronized (o) {
                        inA.countDown();
                        sleepMicros(500);       // 持锁 500us
                    }
                }
            }, "A" + i);
            a.start();
            inA.await();

            long t0 = System.nanoTime();
            synchronized (o) { }                 // 主线程立刻来抢
            long waited = System.nanoTime() - t0;
            a.join();

            int k = kind(o);
            if (k == HEAVY) { heavy++; totalWait += waited; }
            else if (k == LIGHT) light++;
            else free++;

            if (i == 1 || i == rounds) {
                System.out.println("   round " + i + ": head=" + hex(o) + " kind=" + kindName(k)
                        + " waited=" + (waited / 1000) + "us");
            }
        }
        System.out.println();
        System.out.println("   rounds=" + rounds + " heavy=" + heavy + " light=" + light + " free=" + free);
        if (heavy > 0) System.out.println("   avg wait when inflated=" + (totalWait / heavy / 1000) + "us");
        System.out.println("   read: light = objects that stopped at 00 after both threads finished");
    }

    // ----------------------------------------------------------------- bulk

    static class H { }

    /** 只为了 javap 看一眼：一句 synchronized 在字节码里就是 monitorenter / monitorexit。 */
    static void enterOnce(Object o) {
        synchronized (o) {
            // 空
        }
    }

    /** 一个长期存活的线程，按队列里的顺序去拿锁，拿完通知一次。 */
    static class Holder extends Thread {
        final BlockingQueue<H> queue = new LinkedBlockingQueue<H>();
        volatile CountDownLatch current;
        volatile long headInside;     // 临界区里读到的对象头，出锁前记下来

        Holder(String name) { super(name); setDaemon(true); }

        public void run() {
            while (true) {
                H h;
                try { h = queue.take(); } catch (InterruptedException e) { return; }
                synchronized (h) {
                    headInside = head(h);       // 只有这里读到的才是「持锁中」的头
                }
                CountDownLatch l = current;
                if (l != null) l.countDown();
            }
        }

        long lockOnce(H h) throws InterruptedException {
            CountDownLatch l = new CountDownLatch(1);
            current = l;
            queue.put(h);
            l.await();
            return headInside;
        }
    }

    static void bulk() throws Exception {
        section("bulk: one class, 40 objects, revoke counter 20 / 40");

        Holder first = new Holder("owner");      // 先认领的对象归它
        Holder second = new Holder("grabber");   // 第二个来抢的
        first.start();
        second.start();

        int n = 40, stayedBiased = 0, tornDown = 0;

        for (int i = 1; i <= n; i++) {
            H h = new H();
            int atBirth = kind(h);

            long headFirst = first.lockOnce(h);
            int insideFirst = kindOfHead(headFirst);

            long headSecond = second.lockOnce(h);
            int insideSecond = kindOfHead(headSecond);
            int afterSecond = kind(h);          // 出锁之后

            if (afterSecond == BIASED) stayedBiased++;
            else tornDown++;

            if (i == 1 || i == 19 || i == 20 || i == 21 || i == n) {
                System.out.println("   #" + i
                        + " atBirth=" + kindName(atBirth)
                        + " inside1=" + kindName(insideFirst)
                        + " inside2=" + kindName(insideSecond)
                        + " afterRelease=" + kindName(afterSecond));
            }
        }
        System.out.println();
        System.out.println("   rounds=" + n + " afterReleaseBiased=" + stayedBiased + " afterReleaseTornDown=" + tornDown);
        System.out.println("   inside2 = what the second owner holds: 00 means redo as lightweight, 101 means it still owns a bias");

        H fresh = new H();
        System.out.println("   a fresh H() now: head=" + hex(fresh) + " kind=" + kindName(kind(fresh)));
        System.out.println("   read: 101 after the second owner = rebiased in place, 00 = torn down and redone");
    }

    // ----------------------------------------------------------------- hash

    static void hash() throws Exception {
        section("hash: identityHashCode takes the same bits as the bias");

        Object o = new Object();
        printHead("1. new Object()", o, null);

        int h = System.identityHashCode(o);
        System.out.println("2. identityHashCode=" + Integer.toHexString(h));
        printHead("   head right after the hash", o, null);

        synchronized (o) {
            printHead("3. inside synchronized after the hash", o, Thread.currentThread());
        }
        printHead("4. after leaving", o, null);
        System.out.println("   read: 101 never comes back once bit2 is taken by the hash");
    }

    // ---------------------------------------------------------------- utils

    static final int FREE = 1, BIASED = 2, LIGHT = 3, HEAVY = 4;

    static long head(Object o) { return U.getLong(o, 0L); }

    static int kindOfHead(long w) {
        int tag = (int) (w & 0x7);
        if ((tag & 0x3) == 0x0) return LIGHT;
        if ((tag & 0x3) == 0x2) return HEAVY;
        if (tag == 0x5) return BIASED;
        return FREE;
    }

    static int kind(Object o) { return kindOfHead(head(o)); }

    static String kindName(int k) {
        switch (k) {
            case BIASED: return "101/biased";
            case LIGHT: return "00/lightweight";
            case HEAVY: return "10/heavyweight";
            default: return "001/unlocked";
        }
    }

    static String hex(Object o) {
        String s = Long.toHexString(head(o)).toUpperCase();
        while (s.length() < 16) s = "0" + s;
        return "0x" + s;
    }

    static void printHead(String step, Object o, Thread expected) {
        long w = head(o);
        int tag = (int) (w & 0x7);
        String low3 = (tag & 0x3) == 0x0 ? "00" : (tag & 0x3) == 0x2 ? "10" : (tag == 0x5 ? "101" : "001");
        System.out.println(step);
        System.out.println("   head=" + hex(o) + " low3=" + low3 + " kind=" + kindName(kind(o)));
        if (expected != null) {
            System.out.println("   expected holder=" + expected.getName() + " tid=" + expected.getId()
                    + " threadState=" + expected.getState());
        }
    }

    static void printThread(String label, Thread t) {
        System.out.println(label + "=" + t.getState() + " name=" + t.getName() + " tid=" + t.getId());
    }

    static void printLockInfo(String label, Thread t) {
        ThreadInfo ti = MX.getThreadInfo(t.getId());
        if (ti == null) { System.out.println(label + "=<none>"); return; }
        System.out.println(label + " threadState=" + ti.getThreadState()
                + " lockName=" + ti.getLockName()
                + " lockOwner=" + ti.getLockOwnerName()
                + " blockedCount=" + ti.getBlockedCount());
    }

    static void section(String t) { System.out.println("== " + t + " =="); }

    static void await(CountDownLatch l) {
        try { l.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    static void sleepMicros(long us) {
        try { Thread.sleep(us / 1000, (int) ((us % 1000) * 1000)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
