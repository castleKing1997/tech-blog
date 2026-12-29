import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Two ways to keep data safe across threads:
 *   - share one copy  (ConcurrentHashMap)
 *   - keep one copy per thread (ThreadLocal)
 *
 * Modes:
 *   read  - bucket layout, and get / put cost while one bucket head is held
 *   grow  - constructor trap, concurrent put count, baseCount + CounterCell dump
 *   own   - ThreadLocalMap slots: key collected by GC, value still reachable
 *   spill - single-thread pool reuses the thread, value leaks into the next task
 *   slots - threadLocalHashCode walk: 0x61c88647 steps and final slot index
 *
 * All console output is English on purpose: a Windows console decoding UTF-8
 * as GBK turns Chinese output into mojibake.
 */
public class SharedOrOwn {

    static final int HASH_BITS = 0x7fffffff;
    static final int MB8 = 8 * 1024 * 1024;

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "read";
        System.out.println("=== SharedOrOwn | mode=" + mode + " | JDK " + System.getProperty("java.version")
                + " | cores=" + Runtime.getRuntime().availableProcessors() + " ===");
        System.out.println();
        if ("read".equals(mode)) {
            read();
        } else if ("grow".equals(mode)) {
            grow();
        } else if ("own".equals(mode)) {
            own();
        } else if ("spill".equals(mode)) {
            spill();
        } else if ("slots".equals(mode)) {
            slots();
        } else if ("resize".equals(mode)) {
            resize();
        } else if ("readgrow".equals(mode)) {
            readgrow();
        } else {
            System.out.println("usage: SharedOrOwn read|grow|own|spill|slots");
        }
    }

    /* ==================== read ==================== */

    static void read() throws Exception {
        System.out.println("[1] layout: one Node[] table, each slot holds a chain");
        ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<Integer, String>(64);
        map.put(0, "init");                      // table is lazy, force allocation
        int len = tableOf(map).length;
        int mask = len - 1;
        System.out.println("    new ConcurrentHashMap<>(64) -> table length = " + len);

        // Pick a bucket inside the first 12 that collects 4 colliding keys.
        Map<Integer, List<Integer>> byBucket = new LinkedHashMap<Integer, List<Integer>>();
        int target = -1;
        List<Integer> group = null;
        for (int v = 1; v < 400000 && target < 0; v++) {
            int b = spread(Integer.valueOf(v).hashCode()) & mask;
            if (b >= 12) continue;
            List<Integer> l = byBucket.get(Integer.valueOf(b));
            if (l == null) {
                l = new ArrayList<Integer>();
                byBucket.put(Integer.valueOf(b), l);
            }
            l.add(Integer.valueOf(v));
            if (l.size() >= 4) {
                target = b;
                group = l;
            }
        }
        for (int i = 0; i < group.size(); i++) {
            map.put(group.get(i), "g" + i);
        }
        // Some extra keys spread around, so the "used buckets / longest chain" stats mean something.
        for (int i = 0; i < 40; i++) {
            map.put(100000 + i * 7, "v" + i);
        }

        Object[] tab = tableOf(map);
        int used = 0, maxChain = 0;
        for (int i = 0; i < len; i++) {
            if (tab[i] == null) continue;
            used++;
            maxChain = Math.max(maxChain, chainLength(tab[i]));
        }
        System.out.println("    keys=" + map.size() + "  non-empty buckets=" + used + "  longest chain=" + maxChain);
        System.out.println();
        System.out.println("    first 12 buckets (o = node, -> = next):");
        for (int i = 0; i < Math.min(12, len); i++) {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("      %02d ", Integer.valueOf(i)));
            int n = tab[i] == null ? 0 : chainLength(tab[i]);
            if (n == 0) {
                sb.append("-");
            } else if (n == 1) {
                sb.append("o k=").append(nodeKey(tab[i]));
            } else {
                sb.append("o");
                for (int j = 1; j < n; j++) {
                    sb.append(" -> o");
                }
                sb.append("   (chain of ").append(n).append(", head k=").append(nodeKey(tab[i])).append(")");
            }
            System.out.println(sb.toString());
        }

        Object head = tab[target];
        System.out.println();
        System.out.println("[2] hold the head node of bucket " + target + " (head k=" + nodeKey(head)
                + ") under synchronized for 900 ms");

        final Object f = head;
        CountDownLatch locked = new CountDownLatch(1);
        Thread holder = new Thread(new Runnable() {
            public void run() {
                synchronized (f) {
                    locked.countDown();
                    try {
                        Thread.sleep(900);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }, "bucket-holder");
        holder.start();
        locked.await();

        Integer readKey = group.get(0);
        long t0 = System.nanoTime();
        String got = map.get(readKey);
        long getNs = System.nanoTime() - t0;

        Integer sameKey = null;
        for (int v = 200000; v < 1200000; v++) {
            int b = spread(Integer.valueOf(v).hashCode()) & mask;
            if (b == target && !map.containsKey(Integer.valueOf(v))) {
                sameKey = Integer.valueOf(v);
                break;
            }
        }
        long t1 = System.nanoTime();
        map.put(sameKey, "new-in-same-bucket");
        long putSameNs = System.nanoTime() - t1;

        Integer otherKey = null;
        for (int v = 200000; v < 1200000; v++) {
            int b = spread(Integer.valueOf(v).hashCode()) & mask;
            if (b != target && b >= 12 && !map.containsKey(Integer.valueOf(v))) {
                otherKey = Integer.valueOf(v);
                break;
            }
        }
        long t2 = System.nanoTime();
        map.put(otherKey, "new-in-other-bucket");
        long putOtherNs = System.nanoTime() - t2;

        holder.join();
        System.out.println("    get  (same bucket, key=" + readKey + ")        = " + (getNs / 1000) + " us ("
                + (getNs / 1000000) + " ms), value=" + got);
        System.out.println("    put  (same bucket, key=" + sameKey + ")        = " + (putSameNs / 1000000)
                + " ms (" + (putSameNs / 1000) + " us)");
        System.out.println("    put  (bucket " + (spread(otherKey.hashCode()) & mask) + ", key=" + otherKey
                + ")             = " + (putOtherNs / 1000) + " us (" + (putOtherNs / 1000000) + " ms)");
        System.out.println();
        System.out.println("    table length after these puts = " + tableOf(map).length + ", size = " + map.size());
    }

    /* ==================== grow ==================== */

    static void grow() throws Exception {
        System.out.println("[1] constructor argument vs real table length (table is allocated on first put)");
        ConcurrentHashMap<Integer, String> def = new ConcurrentHashMap<Integer, String>();
        def.put(0, "x");
        System.out.println("    new ConcurrentHashMap<>()      -> " + tableOf(def).length);
        int[] args = new int[] { 1, 16, 64, 100 };
        for (int c : args) {
            ConcurrentHashMap<Integer, String> m = new ConcurrentHashMap<Integer, String>(c);
            m.put(0, "x");
            System.out.println("    new ConcurrentHashMap<>(" + c + ")" + pad(c) + " -> " + tableOf(m).length);
        }

        System.out.println();
        System.out.println("[2] 10 threads, 1000 put each, no external lock");
        final ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<Integer, String>();
        int threads = 10, perThread = 1000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            final int base = t * perThread;
            pool.submit(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    for (int i = 0; i < perThread; i++) {
                        map.put(Integer.valueOf(base + i), "v");
                    }
                }
            });
        }
        long t0 = System.nanoTime();
        start.countDown();
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        long ms = (System.nanoTime() - t0) / 1000000;

        int baseCount = intField(map, "baseCount");
        Object[] cells = cellsOf(map);
        long cellSum = 0;
        StringBuilder cellLine = new StringBuilder();
        if (cells != null) {
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] == null) continue;
                long v = longField(cells[i], "value");
                cellSum += v;
                if (cellLine.length() > 0) cellLine.append(", ");
                cellLine.append("cell[").append(i).append("]=").append(v);
            }
        }
        long sum = baseCount + cellSum;
        System.out.println("    expected puts = " + (threads * perThread) + ", map.size() = " + map.size());
        System.out.println("    sumCount()    = " + sum + "   (baseCount=" + baseCount + ", cells=" + cellSum + ")");
        System.out.println("    counterCells: " + (cells == null ? "null" : "length " + cells.length + " -> " + cellLine));
        System.out.println("    table length  = " + tableOf(map).length + ", sizeCtl = " + intField(map, "sizeCtl"));
        System.out.println("    elapsed       = " + ms + " ms");

        System.out.println();
        System.out.println("[3] one more put after all worker threads are done");
        map.put(Integer.valueOf(-1), "extra");
        System.out.println("    table length  = " + tableOf(map).length + ", sizeCtl = " + intField(map, "sizeCtl")
                + ", size = " + map.size());
    }

    /* ==================== own ==================== */

    static void own() throws Exception {
        Thread owner = new Thread(new Runnable() {
            public void run() {
                try {
                    body();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }

            void body() throws Exception {
                Thread self = Thread.currentThread();
                System.out.println("[1] thread [" + self.getName() + "] set a ThreadLocal to byte[8 MB]");
                ThreadLocal<byte[]> leak = new ThreadLocal<byte[]>();
                leak.set(new byte[MB8]);
                dump(self, "after set");

                System.out.println();
                System.out.println("[2] drop the only strong ref to the ThreadLocal, then System.gc() three times");
                leak = null;
                for (int i = 0; i < 3; i++) {
                    System.gc();
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                dump(self, "after 3 GC");

                System.out.println();
                System.out.println("[3] another ThreadLocal: set then remove");
                ThreadLocal<byte[]> gone = new ThreadLocal<byte[]>();
                gone.set(new byte[MB8]);
                dump(self, "before remove");
                gone.remove();
                dump(self, "after remove");
            }
        }, "tl-owner");
        owner.start();
        owner.join();

        System.out.println();
        System.out.println("[4] references on a heap dump would look like:");
        System.out.println("    Thread -> threadLocals -> Entry -> value   (all strong)");
        System.out.println("    Entry -> referent (the ThreadLocal)        (weak)");
    }

    /* ==================== spill ==================== */

    static void spill() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        final ThreadLocal<String> ctx = new ThreadLocal<String>();

        pool.submit(new Runnable() {
            public void run() {
                ctx.set("task-A-value");
                System.out.println("task A on [" + Thread.currentThread().getName() + "] set value, no remove");
            }
        }).get();

        pool.submit(new Runnable() {
            public void run() {
                System.out.println("task B on [" + Thread.currentThread().getName() + "] reads = " + ctx.get());
            }
        }).get();

        pool.submit(new Runnable() {
            public void run() {
                ctx.set("task-C-value");
                try {
                    System.out.println("task C on [" + Thread.currentThread().getName() + "] set value");
                } finally {
                    ctx.remove();
                    System.out.println("task C on [" + Thread.currentThread().getName() + "] removed in finally");
                }
            }
        }).get();

        pool.submit(new Runnable() {
            public void run() {
                System.out.println("task D on [" + Thread.currentThread().getName() + "] reads = " + ctx.get());
            }
        }).get();

        pool.shutdown();
        System.out.println();
        System.out.println("    pool kept one worker thread; threadLocals live on the Thread, not on the task");
    }

    /* ==================== resize ==================== */

    static void resize() throws Exception {
        final ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<Integer, String>();
        final int threads = 16, per = 20000;
        final java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(false);
        final Object lock = new Object();
        final Map<Integer, Integer> lenSamples = new LinkedHashMap<Integer, Integer>();
        final List<Integer> negatives = new ArrayList<Integer>();

        Thread sampler = new Thread(new Runnable() {
            public void run() {
                long spins = 0;
                while (!stop.get()) {
                    try {
                        int sc = intField(map, "sizeCtl");
                        Object[] tab = tableOf(map);
                        int len = tab == null ? 0 : tab.length;
                        synchronized (lock) {
                            Integer c = lenSamples.get(Integer.valueOf(len));
                            lenSamples.put(Integer.valueOf(len), Integer.valueOf(c == null ? 1 : c.intValue() + 1));
                            if (sc < 0) negatives.add(Integer.valueOf(sc));
                        }
                    } catch (Exception ignored) {
                        // table can be swapped under us; just skip this sample
                    }
                    if ((spins++ & 63) == 0) Thread.yield();
                }
            }
        }, "sizeCtl-sampler");
        sampler.start();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            final int base = t * per;
            pool.submit(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    for (int i = 0; i < per; i++) {
                        map.put(Integer.valueOf(base + i), "v");
                    }
                }
            });
        }
        long t0 = System.nanoTime();
        start.countDown();
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        long ms = (System.nanoTime() - t0) / 1000000;
        stop.set(true);
        sampler.join();

        System.out.println("[1] " + threads + " threads x " + per + " put = " + (threads * per) + " keys in " + ms
                + " ms, size = " + map.size());
        System.out.println();
        System.out.println("[2] table length sampled by a parkNanos(1us) loop (length -> samples)");
        StringBuilder sb = new StringBuilder();
        List<Integer> keys = new ArrayList<Integer>(lenSamples.keySet());
        java.util.Collections.sort(keys);
        for (Integer k : keys) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(k).append(" -> ").append(lenSamples.get(k));
        }
        System.out.println("    " + sb);
        System.out.println();
        System.out.println("[3] samples where sizeCtl was negative (a resize was in progress): " + negatives.size()
                + " of " + totalSamples(lenSamples));
        Map<Integer, Integer> distinct = new LinkedHashMap<Integer, Integer>();
        for (Integer v : negatives) {
            Integer c = distinct.get(v);
            distinct.put(v, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
        }
        for (Map.Entry<Integer, Integer> e : distinct.entrySet()) {
            int v = e.getKey().intValue();
            System.out.println(String.format("    sizeCtl = 0x%08x  low16 = %d  seen %d times",
                    Integer.valueOf(v), Integer.valueOf(v & 0xffff), e.getValue()));
        }
        System.out.println();
        System.out.println("[4] final: table length = " + tableOf(map).length + ", sizeCtl = " + intField(map, "sizeCtl"));
    }

    static int totalSamples(Map<Integer, Integer> lenSamples) {
        int n = 0;
        for (Integer v : lenSamples.values()) n += v.intValue();
        return n;
    }

    /* ==================== readgrow ==================== */

    static void readgrow() throws Exception {
        final ConcurrentHashMap<Integer, String> map = new ConcurrentHashMap<Integer, String>();
        final int hot = 1000;
        for (int i = 0; i < hot; i++) {
            map.put(Integer.valueOf(i), "hot-" + i);
        }
        System.out.println("[1] preloaded " + hot + " keys, table length = " + tableOf(map).length);

        final int writers = 8, writesEach = 20000, readers = 4, getsEach = 50000;
        final java.util.concurrent.atomic.AtomicLong misses = new java.util.concurrent.atomic.AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(writers + readers);
        CountDownLatch start = new CountDownLatch(1);

        for (int w = 0; w < writers; w++) {
            final int base = hot + w * writesEach;
            pool.submit(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    for (int i = 0; i < writesEach; i++) {
                        map.put(Integer.valueOf(base + i), "v");
                    }
                }
            });
        }
        for (int r = 0; r < readers; r++) {
            final int seed = r;
            pool.submit(new Runnable() {
                public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    java.util.Random rnd = new java.util.Random(seed * 7919L + 1);
                    for (int i = 0; i < getsEach; i++) {
                        Integer k = Integer.valueOf(rnd.nextInt(hot));
                        if (map.get(k) == null) {
                            misses.incrementAndGet();
                        }
                    }
                }
            });
        }

        long t0 = System.nanoTime();
        start.countDown();
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        long ms = (System.nanoTime() - t0) / 1000000;

        System.out.println("[2] " + writers + " writers x " + writesEach + " put, " + readers + " readers x "
                + getsEach + " get (on the preloaded keys)");
        System.out.println("    total gets   = " + (readers * getsEach));
        System.out.println("    get returned null = " + misses.get());
        System.out.println("    elapsed      = " + ms + " ms");
        System.out.println("    final: size = " + map.size() + ", table length = " + tableOf(map).length);
    }

    /* ==================== slots ==================== */
    static void slots() throws Exception {
        System.out.println("[1] threadLocalHashCode: each new ThreadLocal adds 0x61c88647");
        int n = 6;
        @SuppressWarnings("unchecked")
        ThreadLocal<Object>[] tls = new ThreadLocal[n];
        for (int i = 0; i < n; i++) {
            tls[i] = new ThreadLocal<Object>();
            tls[i].set("v" + i);
        }
        Object[] tab = tlTable(Thread.currentThread());
        System.out.println("    ThreadLocalMap table length = " + tab.length);
        for (int i = 0; i < n; i++) {
            int hash = intField(tls[i], "threadLocalHashCode");
            int wanted = hash & (tab.length - 1);
            int actual = -1;
            for (int s = 0; s < tab.length; s++) {
                Object e = tab[s];
                if (e == null) continue;
                if (((Reference<?>) e).get() == tls[i]) {
                    actual = s;
                    break;
                }
            }
            System.out.println(String.format("    tl%d  hash=0x%08x  hash & 15 = %2d  actual slot = %2d%s",
                    Integer.valueOf(i), Integer.valueOf(hash), Integer.valueOf(wanted), Integer.valueOf(actual),
                    actual != wanted ? "  (probed past occupied slots)" : ""));
            tls[i].remove();
        }
        System.out.println();
        System.out.println("[2] after remove, this thread's map again");
        dump(Thread.currentThread(), "after 6 removes");
    }

    /* ==================== reflection helpers ==================== */

    static int spread(int h) {
        return (h ^ (h >>> 16)) & HASH_BITS;
    }

    static String pad(int c) {
        StringBuilder sb = new StringBuilder();
        for (int i = String.valueOf(c).length(); i < 4; i++) sb.append(' ');
        return sb.toString();
    }

    static Field field(Class<?> c, String name) throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    static Object[] tableOf(ConcurrentHashMap<?, ?> m) throws Exception {
        return (Object[]) field(ConcurrentHashMap.class, "table").get(m);
    }

    static int intField(Object o, String name) throws Exception {
        return ((Number) field(o.getClass(), name).get(o)).intValue();
    }

    static long longField(Object o, String name) throws Exception {
        return ((Long) field(o.getClass(), name).get(o)).longValue();
    }

    static Object[] cellsOf(ConcurrentHashMap<?, ?> m) throws Exception {
        return (Object[]) field(ConcurrentHashMap.class, "counterCells").get(m);
    }

    static Object nodeNext(Object node) throws Exception {
        return field(node.getClass(), "next").get(node);
    }

    static Object nodeVal(Object node) throws Exception {
        return field(node.getClass(), "val").get(node);
    }

    static Object nodeKey(Object node) throws Exception {
        Field f = node.getClass().getDeclaredField("key");
        f.setAccessible(true);
        return f.get(node);
    }

    static int chainLength(Object node) throws Exception {
        int n = 0;
        Object cur = node;
        while (cur != null && n < 64) {
            n++;
            cur = nodeNext(cur);
        }
        return n;
    }

    static Object[] tlTable(Thread t) throws Exception {
        Object map = field(Thread.class, "threadLocals").get(t);
        if (map == null) return new Object[0];
        return (Object[]) field(map.getClass(), "table").get(map);
    }

    static int countEntries(Thread t) throws Exception {
        Object[] tab = tlTable(t);
        int n = 0;
        for (int i = 0; i < tab.length; i++) {
            if (tab[i] != null) n++;
        }
        return n;
    }

    static void dump(Thread t, String label) throws Exception {
        Object[] tab = tlTable(t);
        System.out.println("    [" + label + "] thread [" + t.getName() + "] ThreadLocalMap: table length = "
                + tab.length);
        int shown = 0;
        for (int i = 0; i < tab.length; i++) {
            Object e = tab[i];
            if (e == null) continue;
            Object key = ((Reference<?>) e).get();
            Object value = field(e.getClass(), "value").get(e);
            String desc;
            if (value instanceof byte[]) {
                desc = "byte[" + ((byte[]) value).length + "] (" + (((byte[]) value).length / (1024 * 1024)) + " MB)";
            } else if (value == null) {
                desc = "null";
            } else {
                desc = value.getClass().getSimpleName();
            }
            System.out.println("      slot " + i + ": key = " + (key == null ? "null (weak ref cleared)" : "ThreadLocal alive")
                    + ", value = " + desc);
            shown++;
        }
        if (shown == 0) System.out.println("      (no live entries)");
    }
}
