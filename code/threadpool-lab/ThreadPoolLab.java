import java.lang.reflect.Field;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread pool lab: watch one execute() walk through its four checks.
 *
 * modes:
 *   steps    one execute at a time: core -> queue -> grow to max -> reject
 *   queues   same 12 tasks, only the queue changes; see poolSize diverge
 *   ctl      one int holds two numbers: run state and worker count
 *   reject   four built-in rejection policies side by side
 *   builtin  what Executors.newFixedThreadPool really sets
 *
 * run: java -cp . ThreadPoolLab steps
 */
public class ThreadPoolLab {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    private static java.util.concurrent.ThreadFactory factory(final String tag) {
        return new java.util.concurrent.ThreadFactory() {
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, tag + "-" + SEQ.getAndIncrement());
                t.setDaemon(false);
                return t;
            }
        };
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "steps";
        System.out.println("=== mode=" + mode + "  jdk=" + System.getProperty("java.version")
                + "  cpus=" + Runtime.getRuntime().availableProcessors() + " ===");
        if ("steps".equals(mode)) steps();
        else if ("queues".equals(mode)) queues();
        else if ("ctl".equals(mode)) ctl();
        else if ("reject".equals(mode)) reject();
        else if ("builtin".equals(mode)) builtin();
        else System.out.println("usage: ThreadPoolLab steps|queues|ctl|reject|builtin");
        System.exit(0);
    }

    /* ============================================================
     * 1. steps: one execute(), four checks, printed one by one
     * ============================================================ */
    private static void steps() throws Exception {
        final int core = 2, max = 8, cap = 3;
        System.out.println("config: core=" + core + " max=" + max + " queueCap=" + cap
                + "  (capacity = core + queue + (max-core) = " + (core + cap + (max - core)) + ")");
        System.out.println();
        System.out.printf("%-5s %-9s %-8s %-7s %-7s %-9s %s%n",
                "no", "poolSize", "active", "queued", "largest", "verdict", "ran by");

        final ThreadPoolExecutor pool = new ThreadPoolExecutor(
                core, max, 2, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(cap),
                factory("w"),
                new ThreadPoolExecutor.AbortPolicy());

        final CountDownLatch gate = new CountDownLatch(1);
        final StringBuffer ranBy = new StringBuffer();

        for (int i = 1; i <= 12; i++) {
            final int no = i;
            Runnable task = new Runnable() {
                public void run() {
                    synchronized (ranBy) {
                        if (ranBy.length() > 0) ranBy.append(',');
                        ranBy.append(no).append('@').append(Thread.currentThread().getName());
                    }
                    try { gate.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            };

            String verdict;
            ranBy.setLength(0);
            try {
                pool.execute(task);
                verdict = "accepted";
            } catch (RejectedExecutionException e) {
                verdict = "REJECTED";
            }
            Thread.sleep(50); // let the pool settle so the numbers are readable
            String by;
            synchronized (ranBy) { by = ranBy.length() == 0 ? "-" : ranBy.toString(); }
            System.out.printf("%-5s %-9d %-8d %-7d %-7d %-9s %s%n",
                    "#" + i, pool.getPoolSize(), pool.getActiveCount(),
                    pool.getQueue().size(), pool.getLargestPoolSize(), verdict, by);
        }

        System.out.println();
        System.out.println("end: core=" + pool.getCorePoolSize() + " poolSize=" + pool.getPoolSize()
                + " largest=" + pool.getLargestPoolSize() + " queue=" + pool.getQueue().size()
                + " taskCount=" + pool.getTaskCount() + " completed=" + pool.getCompletedTaskCount());

        gate.countDown();
        Thread.sleep(2500);
        System.out.println("after release: poolSize=" + pool.getPoolSize()
                + " completed=" + pool.getCompletedTaskCount());
        pool.shutdown();
        pool.awaitTermination(3, TimeUnit.SECONDS);
        System.out.println("after shutdown: terminated=" + pool.isTerminated());
    }

    /* ============================================================
     * 2. queues: same 12 tasks, only the queue type changes
     * ============================================================ */
    private static void queues() throws Exception {
        System.out.println();
        System.out.println("--- A) ArrayBlockingQueue(3), core=2 max=8 ---");
        runQueue("ArrayBlockingQueue(3)", new ArrayBlockingQueue<Runnable>(3), 2, 8);

        System.out.println();
        System.out.println("--- B) SynchronousQueue, core=2 max=8 ---");
        runQueue("SynchronousQueue", new SynchronousQueue<Runnable>(), 2, 8);

        System.out.println();
        System.out.println("--- C) LinkedBlockingQueue (unbounded), core=2 max=8 ---");
        runQueue("LinkedBlockingQueue()", new LinkedBlockingQueue<Runnable>(), 2, 8);

        System.out.println();
        System.out.println("summary: same 12 blocking tasks, only the queue differs");
        System.out.println("  A ArrayBlockingQueue(3)   -> largestPoolSize & queue fills first");
        System.out.println("  B SynchronousQueue       -> no queue at all, so every task beyond core adds a thread");
        System.out.println("  C LinkedBlockingQueue()  -> queue never fills, so max is dead code");
    }

    private static void runQueue(String label, BlockingQueue<Runnable> q, int core, int max) throws Exception {
        final ThreadPoolExecutor pool = new ThreadPoolExecutor(
                core, max, 2, TimeUnit.SECONDS, q, factory("q"),
                new ThreadPoolExecutor.AbortPolicy());
        final CountDownLatch gate = new CountDownLatch(1);
        int accepted = 0, rejected = 0;

        for (int i = 1; i <= 12; i++) {
            Runnable task = new Runnable() {
                public void run() {
                    try { gate.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            };
            try {
                pool.execute(task);
                accepted++;
            } catch (RejectedExecutionException e) {
                rejected++;
            }
            Thread.sleep(45);
        }

        System.out.printf("  %-26s accepted=%d rejected=%d poolSize=%d largest=%d queue=%d%n",
                label, accepted, rejected, pool.getPoolSize(),
                pool.getLargestPoolSize(), pool.getQueue().size());

        gate.countDown();
        Thread.sleep(1200);
        pool.shutdown();
        pool.awaitTermination(3, TimeUnit.SECONDS);
    }

    /* ============================================================
     * 3. ctl: one int, two numbers
     * ============================================================ */
    private static void ctl() throws Exception {
        int capBits = 29;
        System.out.println("COUNT_BITS=" + capBits + "  CAPACITY=" + ((1 << capBits) - 1));
        System.out.println("RUNNING   = " + (-1 << capBits) + "  0x" + pad(Integer.toHexString(-1 << capBits)).toUpperCase());
        System.out.println("SHUTDOWN  = " + (0 << capBits) + "  0x" + pad(Integer.toHexString(0 << capBits)).toUpperCase());
        System.out.println("STOP      = " + (1 << capBits) + "  0x" + pad(Integer.toHexString(1 << capBits)).toUpperCase());
        System.out.println("TIDYING   = " + (2 << capBits) + "  0x" + pad(Integer.toHexString(2 << capBits)).toUpperCase());
        System.out.println("TERMINATED= " + (3 << capBits) + "  0x" + pad(Integer.toHexString(3 << capBits)).toUpperCase());
        System.out.println();

        ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 8, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(3), factory("c"),
                new ThreadPoolExecutor.AbortPolicy());

        System.out.printf("%-30s %-14s %-11s %s%n", "moment", "ctl", "state", "workers");
        dump(pool, "just constructed");

        final CountDownLatch gate = new CountDownLatch(1);
        pool.execute(new Runnable() {
            public void run() { try { gate.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        });
        pool.execute(new Runnable() {
            public void run() { try { gate.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        });
        Thread.sleep(150);
        dump(pool, "2 tasks submitted");

        pool.shutdown();
        Thread.sleep(150);
        dump(pool, "after shutdown()");

        gate.countDown();
        pool.awaitTermination(3, TimeUnit.SECONDS);
        Thread.sleep(80);
        dump(pool, "after workers exit");
        System.out.println();
        System.out.println("note: ctl stays negative while RUNNING; shutdown() only rewrites the top 3 bits,");
        System.out.println("      so the same int jumps from a negative number to a small positive one.");
    }

    private static String pad(String s) {
        while (s.length() < 8) s = "0" + s;
        return s;
    }

    private static void dump(ThreadPoolExecutor pool, String when) throws Exception {
        Field f = ThreadPoolExecutor.class.getDeclaredField("ctl");
        f.setAccessible(true);
        Object raw = f.get(pool);
        int c = (raw instanceof AtomicInteger) ? ((AtomicInteger) raw).get() : ((Integer) raw).intValue();

        int rs = c & 0xE0000000;
        int wc = c & ((1 << 29) - 1);
        String name;
        if (rs == (-1 << 29)) name = "RUNNING";
        else if (rs == 0) name = "SHUTDOWN";
        else if (rs == (1 << 29)) name = "STOP";
        else if (rs == (2 << 29)) name = "TIDYING";
        else if (rs == (3 << 29)) name = "TERMINATED";
        else name = "?";

        System.out.printf("%-30s %-14d %-11s %d%n", when, c, name, wc);
    }

    /* ============================================================
     * 4. reject: four built-in policies
     * ============================================================ */
    private static void reject() throws Exception {
        System.out.println("config for every policy: core=1 max=1 queueCap=1, submit 3 blocking tasks");
        System.out.println();
        runPolicy("AbortPolicy (default)", new ThreadPoolExecutor.AbortPolicy());
        runPolicy("CallerRunsPolicy", new ThreadPoolExecutor.CallerRunsPolicy());
        runPolicy("DiscardPolicy", new ThreadPoolExecutor.DiscardPolicy());
        runPolicy("DiscardOldestPolicy", new ThreadPoolExecutor.DiscardOldestPolicy());
    }

    private static void runPolicy(String name, java.util.concurrent.RejectedExecutionHandler h) throws Exception {
        final ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(1), factory("r"), h);
        final CountDownLatch gate = new CountDownLatch(1);
        final StringBuffer ranBy = new StringBuffer();

        Runnable blocker = new Runnable() {
            public void run() {
                synchronized (ranBy) {
                    if (ranBy.length() > 0) ranBy.append(',');
                    ranBy.append(Thread.currentThread().getName());
                }
                // timeout, not await(): CallerRunsPolicy runs the task on the caller thread
                try { gate.await(4000, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        };

        pool.execute(blocker);          // fills the only worker
        Thread.sleep(60);
        pool.execute(blocker);          // fills the only queue slot
        Thread.sleep(60);

        String outcome;
        long t0 = System.nanoTime();
        try {
            pool.execute(blocker);      // no worker, no queue slot -> handler decides
            outcome = "no exception thrown";
        } catch (RejectedExecutionException e) {
            outcome = "threw RejectedExecutionException";
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;

        String by;
        synchronized (ranBy) { by = ranBy.length() == 0 ? "-" : ranBy.toString(); }
        System.out.printf("%-26s 3rd task -> %-32s %4d ms   caller did: %s%n",
                name, outcome, ms, by);

        gate.countDown();
        pool.shutdown();
        pool.awaitTermination(3, TimeUnit.SECONDS);
    }

    /* ============================================================
     * 5. builtin: what the Executors factories actually set
     * ============================================================ */
    private static void builtin() throws Exception {
        System.out.println("what each factory really passes to new ThreadPoolExecutor(...)");
        System.out.println();

        ThreadPoolExecutor fixed = unwrap(Executors.newFixedThreadPool(2));
        report("newFixedThreadPool(2)", fixed);

        ThreadPoolExecutor single = unwrap(Executors.newSingleThreadExecutor());
        report("newSingleThreadExecutor()", single);

        ThreadPoolExecutor cached = unwrap(Executors.newCachedThreadPool());
        report("newCachedThreadPool()", cached);

        System.out.println();
        System.out.println("--- newFixedThreadPool(2) with its real max, 12 blocking tasks ---");
        final CountDownLatch gate = new CountDownLatch(1);
        int accepted = 0;
        for (int i = 1; i <= 12; i++) {
            Runnable t = new Runnable() {
                public void run() { try { gate.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
            };
            fixed.execute(t);
            accepted++;
        }
        Thread.sleep(200);
        System.out.println("  accepted=" + accepted + " poolSize=" + fixed.getPoolSize()
                + " largest=" + fixed.getLargestPoolSize()
                + " queueSize=" + fixed.getQueue().size()
                + "  (queue type=" + fixed.getQueue().getClass().getSimpleName() + ")");
        gate.countDown();
        Thread.sleep(1200);

        fixed.shutdown();
        single.shutdown();
        cached.shutdown();
        fixed.awaitTermination(3, TimeUnit.SECONDS);
        cached.awaitTermination(3, TimeUnit.SECONDS);
        System.out.println();
        System.out.println("note: max matters only if the queue can say 'full'. An unbounded queue never does.");
    }

    private static void report(String label, ThreadPoolExecutor p) {
        String q = p.getQueue().getClass().getSimpleName();
        int remaining = p.getQueue().remainingCapacity();
        String capText = (remaining == Integer.MAX_VALUE) ? "unbounded" : String.valueOf(remaining);
        System.out.printf("  %-26s core=%-11d max=%-11d keepAlive=%-4d queue=%-24s cap=%s%n",
                label, p.getCorePoolSize(), p.getMaximumPoolSize(),
                p.getKeepAliveTime(TimeUnit.SECONDS), q, capText);
    }

    /** newSingleThreadExecutor() 返回的是包装过的 DelegatedExecutorService，要一层层剥出里面真正的池子 */
    private static ThreadPoolExecutor unwrap(ExecutorService es) throws Exception {
        Object cur = es;
        for (int i = 0; i < 4 && !(cur instanceof ThreadPoolExecutor); i++) {
            Object next = null;
            Class<?> cls = cur.getClass();
            while (cls != null && next == null) {
                for (Field f : cls.getDeclaredFields()) {
                    if (f.getType() == Object.class || ExecutorService.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object v = f.get(cur);
                        if (v instanceof ExecutorService || v instanceof ThreadPoolExecutor) next = v;
                    }
                }
                cls = cls.getSuperclass();
            }
            if (next == null) throw new IllegalStateException("cannot unwrap " + cur.getClass());
            cur = next;
        }
        return (ThreadPoolExecutor) cur;
    }
}
