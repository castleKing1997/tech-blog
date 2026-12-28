import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import sun.misc.Unsafe;

/**
 * Lab for the AQS / CAS post.
 *
 * Modes:
 *   queue     four threads queue behind a held ReentrantLock, dump head/tail/waitStatus,
 *             then release and show that exactly one thread leaves WAITING
 *   permit    unpark is a permit, not a signal: count what one park consumes
 *   casretry  hand-rolled Unsafe CAS loop, count attempts per increment at 1/2/4/8 threads
 *   state     one int, four meanings (ReentrantLock / Semaphore / CountDownLatch / RW lock)
 *   aba       deterministic ABA on a lock-free stack, then the stamped fix
 *   adder     AtomicLong vs LongAdder, 8 threads x 2M
 *   asm       run casLoop hot so -XX:CompileCommand=print can print its machine code
 *
 * Run: java -Dfile.encoding=UTF-8 -Xmx256m -cp . AqsLab <mode>
 */
public class AqsLab {

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "queue";
        System.out.println("=== mode: " + mode + "   (JDK " + System.getProperty("java.version") + ") ===");
        if ("queue".equals(mode)) {
            queue();
        } else if ("permit".equals(mode)) {
            permit();
        } else if ("barge".equals(mode)) {
            barge();
        } else if ("casretry".equals(mode)) {
            casretry();
        } else if ("state".equals(mode)) {
            state();
        } else if ("aba".equals(mode)) {
            aba();
        } else if ("adder".equals(mode)) {
            adder();
        } else if ("asm".equals(mode)) {
            asm();
        } else {
            System.out.println("usage: java AqsLab [queue|permit|casretry|state|aba|adder|asm]");
        }
    }

    // ------------------------------------------------------------------ queue

    private static void queue() throws Exception {
        final ReentrantLock lock = new ReentrantLock();
        final Object sync = fld(lock, "sync");
        final CountDownLatch started = new CountDownLatch(4);
        final CountDownLatch ended = new CountDownLatch(4);
        final Thread[] ts = new Thread[4];

        lock.lock();
        System.out.println("main lock()  -> state = " + stateOf(sync) + "   (lock is held by main)");

        for (int i = 0; i < 4; i++) {
            final int id = i + 1;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    started.countDown();
                    lock.lock();
                    try {
                        System.out.println("  T" + id + " got the lock at "
                                + (System.currentTimeMillis() % 100000) + "ms");
                        sleep(200);
                    } finally {
                        lock.unlock();
                        ended.countDown();
                    }
                }
            }, "T" + id);
            t.setDaemon(true);
            ts[i] = t;
            t.start();
        }

        started.await();
        Thread.sleep(400);

        System.out.println();
        System.out.println("-- before main unlock --");
        dump(sync);
        printStates(ts);

        lock.unlock();
        System.out.println();
        System.out.println("main unlock()  -> state = " + stateOf(sync) + "   (t = 0)");
        Thread.sleep(30);

        System.out.println();
        System.out.println("-- 30ms after main unlock --");
        dump(sync);
        printStates(ts);

        ended.await();
        System.out.println();
        System.out.println("all four done, state back to " + stateOf(sync));
        System.out.println("note: head moved forward by one node, and exactly one thread left WAITING.");
    }

    private static void printStates(Thread[] ts) {
        StringBuilder sb = new StringBuilder("  thread states:");
        for (int i = 0; i < ts.length; i++) {
            sb.append("  ").append(ts[i].getName()).append("=").append(ts[i].getState());
        }
        System.out.println(sb);
    }

    // ----------------------------------------------------------------- permit

    private static volatile boolean pinging = true;

    private static void permit() throws Exception {
        final Thread main = Thread.currentThread();

        System.out.println("-- 1. unpark twice, then park --");
        LockSupport.unpark(main);
        LockSupport.unpark(main);
        long a = System.nanoTime();
        LockSupport.park();
        long b = System.nanoTime();
        System.out.println("two unpark(), first park() returned in " + (b - a) + " ns");

        final Thread waker = new Thread(new Runnable() {
            public void run() {
                sleep(100);
                LockSupport.unpark(main);
            }
        }, "waker");
        waker.setDaemon(true);
        waker.start();
        a = System.nanoTime();
        LockSupport.park();
        b = System.nanoTime();
        System.out.println("second park() blocked " + ((b - a) / 1000) + " us   (waker fires at +100ms)");

        LockSupport.unpark(main);
        LockSupport.unpark(main);
        LockSupport.unpark(main);
        LockSupport.park();
        a = System.nanoTime();
        LockSupport.parkNanos(20L * 1000 * 1000);
        b = System.nanoTime();
        System.out.println("three unpark() then park() once, next parkNanos(20ms) waited "
                + ((b - a) / 1000000) + " ms   (timeout, the permit did not stack)");

        System.out.println();
        System.out.println("-- 2. park/unpark round trip, 1000 iterations --");
        final CountDownLatch ready = new CountDownLatch(1);
        final Thread worker = new Thread(new Runnable() {
            public void run() {
                ready.countDown();
                while (pinging) {
                    LockSupport.park();
                    if (!pinging) {
                        break;
                    }
                    LockSupport.unpark(main);
                }
            }
        }, "pinger");
        worker.setDaemon(true);
        worker.start();
        ready.await();

        long sum = 0;
        long min = Long.MAX_VALUE;
        long max = 0;
        int n = 1000;
        for (int i = 0; i < n + 200; i++) {
            long s = System.nanoTime();
            LockSupport.unpark(worker);
            LockSupport.park();
            long d = System.nanoTime() - s;
            if (i >= 200) {
                sum += d;
                if (d < min) {
                    min = d;
                }
                if (d > max) {
                    max = d;
                }
            }
        }
        pinging = false;
        LockSupport.unpark(worker);
        worker.join(2000);
        System.out.println("one complete hand-off (unpark + park + the other side waking up):");
        System.out.println("  avg = " + (sum / n) + " ns   min = " + min + " ns   max = " + max + " ns");
        System.out.println("note: this is a context switch, not a spin. The number moves with CPU load.");
    }

    // ------------------------------------------------------------------ barge

    /**
     * NonfairSync.tryAcquire never looks at the queue: if state is 0, it just CASes.
     * So a thread that releases and immediately calls lock() again can re-enter
     * before the waiter it just unparked gets scheduled.
     */
    private static void barge() throws Exception {
        final ReentrantLock lock = new ReentrantLock();
        final int rounds = 200;
        int barged = 0;
        long lockNs = 0;
        long waitNs = 0;
        System.out.println("200 rounds: main holds, a waiter parks, main unlock() then lock() again at once");
        for (int r = 0; r < rounds; r++) {
            final CountDownLatch ready = new CountDownLatch(1);
            final long[] waited = new long[1];
            lock.lock();
            Thread waiter = new Thread(new Runnable() {
                public void run() {
                    ready.countDown();
                    long t0 = System.nanoTime();
                    lock.lock();
                    waited[0] = System.nanoTime() - t0;
                    lock.unlock();
                }
            }, "W");
            waiter.start();
            ready.await();
            sleep(2);                          // let the waiter reach park
            lock.unlock();                     // unpark(head.next) happens here
            long t0 = System.nanoTime();
            lock.lock();                       // immediate re-lock, straight CAS
            long d = System.nanoTime() - t0;
            lockNs += d;
            if (d < 100000) {                  // no park: it went in on the first CAS
                barged++;
            }
            sleep(2);                          // hold, so the waiter really waits
            lock.unlock();
            waiter.join();
            waitNs += waited[0];
        }
        System.out.println(String.format("  re-locked without parking : %d / %d", barged, rounds));
        System.out.println(String.format("  main re-lock took          : avg %d ns", lockNs / rounds));
        System.out.println(String.format("  waiter waited              : avg %d us", waitNs / rounds / 1000));
        System.out.println("note: the same thread unlocked and locked again, and still beat the waiter it had just unparked.");
    }

    // --------------------------------------------------------------- casretry

    private static final Unsafe U = getUnsafe();

    static class Cell {
        int v;
    }

    private static void casretry() throws Exception {
        final long off = U.objectFieldOffset(Cell.class.getDeclaredField("v"));
        final int ops = 200000;
        int[] counts = {1, 2, 4, 8};
        System.out.println("each thread does " + ops + " CAS-increments on ONE shared int, counting attempts:");
        System.out.println();
        System.out.println("threads |  attempts |   fails | attempts/op | max attempts in one thread | elapsed");
        for (int c = 0; c < counts.length; c++) {
            final int t = counts[c];
            final Cell cell = new Cell();
            final CountDownLatch start = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(t);
            final long[] attempts = new long[t];
            for (int i = 0; i < t; i++) {
                final int idx = i;
                Thread th = new Thread(new Runnable() {
                    public void run() {
                        try {
                            start.await();
                        } catch (InterruptedException ignore) {
                        }
                        long att = 0;
                        for (int k = 0; k < ops; k++) {
                            int cur;
                            do {
                                att++;
                                cur = U.getInt(cell, off);
                            } while (!U.compareAndSwapInt(cell, off, cur, cur + 1));
                        }
                        attempts[idx] = att;
                        done.countDown();
                    }
                }, "C" + (i + 1));
                th.start();
            }
            long t0 = System.nanoTime();
            start.countDown();
            done.await();
            long ms = (System.nanoTime() - t0) / 1000000;
            long totalAtt = 0;
            long maxAtt = 0;
            for (int i = 0; i < t; i++) {
                totalAtt += attempts[i];
                if (attempts[i] > maxAtt) {
                    maxAtt = attempts[i];
                }
            }
            long opsTotal = (long) t * ops;
            System.out.println(String.format("%7d | %9d | %7d | %11.2f | %26d | %4d ms   result=%d",
                    t, totalAtt, totalAtt - opsTotal,
                    (double) totalAtt / opsTotal, maxAtt, ms, cell.v));
        }
        System.out.println();
        System.out.println("attempts/op = how many CAS attempts one increment cost on average.");
        System.out.println("1.00 means every CAS succeeded on the first try.");
    }

    private static void asm() throws Exception {
        final Cell cell = new Cell();
        final long off = U.objectFieldOffset(Cell.class.getDeclaredField("v"));
        System.out.println("warming up casLoop() so the JIT prints it with -XX:CompileCommand=print,AqsLab::casLoop ...");
        for (int i = 0; i < 3000; i++) {
            casLoop(cell, off, 20000);
        }
        long t0 = System.nanoTime();
        casLoop(cell, off, 5000000);
        long ns = System.nanoTime() - t0;
        System.out.println("5,000,000 uncontended CAS-increments: " + ns + " ns, " + (ns / 5000000) + " ns/op, value = " + cell.v);
    }

    /** Hot loop: read the int, CAS it, retry on failure. The JIT compiles this into one lock cmpxchg loop. */
    static void casLoop(Cell c, long off, int n) {
        for (int k = 0; k < n; k++) {
            int cur;
            do {
                cur = U.getInt(c, off);
            } while (!U.compareAndSwapInt(c, off, cur, cur + 1));
        }
    }

    // ------------------------------------------------------------------ state

    private static void state() throws Exception {
        System.out.println("-- ReentrantLock: state is the hold count --");
        ReentrantLock lock = new ReentrantLock();
        Object sync = fld(lock, "sync");
        System.out.println("before lock()    state = " + stateOf(sync) + "   holdCount = " + lock.getHoldCount());
        lock.lock();
        lock.lock();
        lock.lock();
        System.out.println("lock() x3        state = " + stateOf(sync) + "   holdCount = " + lock.getHoldCount());
        lock.unlock();
        lock.unlock();
        System.out.println("unlock() x2      state = " + stateOf(sync) + "   holdCount = " + lock.getHoldCount());
        lock.unlock();

        System.out.println();
        System.out.println("-- the same int, re-interpreted by another AQS subclass --");
        Semaphore sem = new Semaphore(3);
        Object semSync = fld(sem, "sync");
        System.out.println("Semaphore(3)     state = " + stateOf(semSync) + "   (permits left)");
        sem.acquire();
        System.out.println("acquire() x1     state = " + stateOf(semSync) + "   availablePermits = " + sem.availablePermits());

        CountDownLatch latch = new CountDownLatch(5);
        Object latchSync = fld(latch, "sync");
        System.out.println("CountDownLatch(5) state = " + stateOf(latchSync) + "  (count left)");
        latch.countDown();
        System.out.println("countDown() x1   state = " + stateOf(latchSync) + "   getCount = " + latch.getCount());

        ReentrantReadWriteLock rw = new ReentrantReadWriteLock();
        Object rwSync = fld(rw, "sync");
        System.out.println("RW lock, idle    state = " + stateOf(rwSync) + "  (0x" + Integer.toHexString(stateOf(rwSync)) + ")");
        rw.writeLock().lock();
        System.out.println("writeLock()      state = " + stateOf(rwSync) + "  (0x" + Integer.toHexString(stateOf(rwSync)) + ")  = write 1");
        rw.readLock().lock();
        System.out.println("readLock() x1    state = " + stateOf(rwSync) + "  (0x" + Integer.toHexString(stateOf(rwSync)) + ")  = 1 + (1<<16)");
        rw.readLock().lock();
        System.out.println("readLock() x2    state = " + stateOf(rwSync) + "  (0x" + Integer.toHexString(stateOf(rwSync)) + ")  = 1 + (2<<16)");
        rw.readLock().unlock();
        rw.readLock().unlock();
        rw.writeLock().unlock();
        System.out.println();
        System.out.println("one int, two counters: low 16 bits = write count, high 16 bits = read count.");
    }

    // -------------------------------------------------------------------- aba

    static class Node {
        final String val;
        Node next;

        Node(String val) {
            this.val = val;
        }
    }

    private static void aba() throws Exception {
        System.out.println("-- 1. one stale snapshot, one overwritten push --");
        Node a = new Node("A");
        Node b = new Node("B");
        Node c = new Node("C");
        a.next = b;
        b.next = c;
        AtomicReference<Node> top = new AtomicReference<Node>(a);
        System.out.println("stack            " + render(top.get()));

        Node oldTop = top.get();
        Node newTop = oldTop.next;
        System.out.println("T1 reads         oldTop=" + oldTop.val + " newTop=" + newTop.val + ", plans CAS(A -> B)");

        top.set(b);
        top.set(c);
        a.next = top.get();
        top.set(a);
        System.out.println("T2 pops A, pops B, pushes the same A object back  ->  stack " + render(top.get()));

        boolean ok = top.compareAndSet(oldTop, newTop);
        System.out.println("T1 CAS           " + ok + ", top is now " + top.get().val + ", stack " + render(top.get()));
        System.out.println("B was already popped by T2, and T1 just put it back in the structure.");

        System.out.println();
        System.out.println("-- 2. same code, one stamp --");
        Node a2 = new Node("A");
        Node b2 = new Node("B");
        Node c2 = new Node("C");
        a2.next = b2;
        b2.next = c2;
        AtomicStampedReference<Node> st = new AtomicStampedReference<Node>(a2, 0);
        System.out.println("stack            " + st.getReference().val + ", stamp = " + st.getStamp());

        Node oldRef = st.getReference();
        int oldStamp = st.getStamp();
        Node newRef = oldRef.next;
        System.out.println("T1 reads         oldRef=" + oldRef.val + " stamp=" + oldStamp);

        st.compareAndSet(a2, b2, 0, 1);
        st.compareAndSet(b2, c2, 1, 2);
        a2.next = st.getReference();
        st.compareAndSet(c2, a2, 2, 3);
        System.out.println("T2 does the same three steps  ->  top " + st.getReference().val + ", stamp = " + st.getStamp());

        boolean ok2 = st.compareAndSet(oldRef, newRef, oldStamp, oldStamp + 1);
        System.out.println("T1 CAS           " + ok2 + ", top still " + st.getReference().val + ", stamp = " + st.getStamp());
        System.out.println("same reference, different stamp: CAS must fail.");
    }

    // ------------------------------------------------------------------ adder

    private static void adder() throws Exception {
        final int threads = 8;
        final int perThread = 2000000;
        System.out.println("8 threads x 2,000,000 increments, two rounds on this machine:");
        for (int run = 1; run <= 2; run++) {
            System.out.println();
            System.out.println("-- round " + run + " --");
            long ms1 = runCounter(threads, perThread, false);
            System.out.println("AtomicLong   " + pad(ms1) + " ms   result = " + lastResult);
            long ms2 = runCounter(threads, perThread, true);
            System.out.println("LongAdder    " + pad(ms2) + " ms   result = " + lastResult);
        }
        System.out.println();
        System.out.println("AtomicLong: all threads CAS the same field, so they retry each other.");
        System.out.println("LongAdder : each thread hits its own Cell, sum() adds them up afterwards.");
    }

    private static long lastResult;

    private static long runCounter(int threads, final int perThread, final boolean useAdder) throws Exception {
        final AtomicLong atomic = new AtomicLong();
        final LongAdder adder = useAdder ? new LongAdder() : null;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException ignore) {
                    }
                    if (useAdder) {
                        for (int k = 0; k < perThread; k++) {
                            adder.increment();
                        }
                    } else {
                        for (int k = 0; k < perThread; k++) {
                            atomic.incrementAndGet();
                        }
                    }
                    done.countDown();
                }
            });
            t.start();
        }
        long t0 = System.currentTimeMillis();
        start.countDown();
        done.await();
        long cost = System.currentTimeMillis() - t0;
        lastResult = useAdder ? adder.sum() : atomic.get();
        return cost;
    }

    private static String pad(long v) {
        String s = String.valueOf(v);
        while (s.length() < 6) {
            s = " " + s;
        }
        return s;
    }

    // --------------------------------------------------------------- helpers

    private static Unsafe getUnsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignore) {
        }
    }

    private static Object fld(Object obj, String name) throws Exception {
        Class<?> c = obj.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static int stateOf(Object aqs) throws Exception {
        Method m = Class.forName("java.util.concurrent.locks.AbstractQueuedSynchronizer")
                .getDeclaredMethod("getState");
        m.setAccessible(true);
        return ((Integer) m.invoke(aqs)).intValue();
    }

    private static void dump(Object aqs) throws Exception {
        Object head = fld(aqs, "head");
        Object tail = fld(aqs, "tail");
        System.out.println("  head = " + nodeStr(head));
        Object cur = head;
        int guard = 0;
        while (cur != null && guard++ < 10) {
            Object next = fld(cur, "next");
            if (next == null) {
                break;
            }
            System.out.println("     -> " + nodeStr(next));
            cur = next;
        }
        System.out.println("  tail = " + nodeStr(tail));
        System.out.println("  (waitStatus: 0 = fresh, -1 = SIGNAL, 1 = CANCELLED, -2 = CONDITION, -3 = PROPAGATE)");
    }

    private static String nodeStr(Object node) throws Exception {
        if (node == null) {
            return "null";
        }
        Thread t = (Thread) fld(node, "thread");
        int ws = ((Integer) fld(node, "waitStatus")).intValue();
        return "Node{thread=" + (t == null ? "null <sentinel>" : t.getName()) + ", waitStatus=" + ws + " " + wsName(ws) + "}";
    }

    private static String wsName(int ws) {
        if (ws == 1) {
            return "CANCELLED";
        }
        if (ws == 0) {
            return "fresh";
        }
        if (ws == -1) {
            return "SIGNAL";
        }
        if (ws == -2) {
            return "CONDITION";
        }
        if (ws == -3) {
            return "PROPAGATE";
        }
        return "?";
    }

    private static String render(Node top) {
        StringBuilder sb = new StringBuilder();
        Node cur = top;
        int guard = 0;
        while (cur != null && guard++ < 8) {
            sb.append(cur.val);
            cur = cur.next;
            if (cur != null) {
                sb.append(" -> ");
            }
        }
        return sb.toString();
    }
}
