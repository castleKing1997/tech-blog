import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * JVM memory + GC lab. One knob per question.
 *
 * All console output is English on purpose: a GBK Windows console mangles
 * Chinese in captured logs, and these logs are pasted into the article.
 *
 *   java -Xmx64m -Xmn24m -cp out JvmLab env
 *   java -cp out JvmLab probe
 *   java -cp out JvmLab cycle
 *   java -Xmx64m -Xmn24m -cp out JvmLab minor        (add -Xloggc:gc.log -XX:+PrintGCDetails)
 *   java -Xmx64m -Xmn24m -cp out JvmLab promote
 *   java -Xmx64m -Xmn24m -XX:+UseSerialGC -XX:PretenureSizeThreshold=1m -cp out JvmLab bigobj
 *   java -Xmx64m -Xmn24m -cp out JvmLab full
 *   java -Xmx32m -cp out JvmLab oomheap
 *   java -Xss256k -cp out JvmLab oomstack
 *   java -XX:MaxMetaspaceSize=32m -cp out JvmLab oommeta
 *   java -Xmx64m -XX:MaxDirectMemorySize=32m -cp out JvmLab oomdirect
 *   java -Xmx64m -cp out JvmLab hold
 */
public class JvmLab {

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "env";
        System.out.println("[mode] " + mode);
        System.out.println("[flags] " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.println("-----------------------------------------------------------");

        if ("env".equals(mode)) env();
        else if ("probe".equals(mode)) probe();
        else if ("cycle".equals(mode)) cycle();
        else if ("minor".equals(mode)) minor();
        else if ("promote".equals(mode)) promote();
        else if ("bigobj".equals(mode)) bigobj();
        else if ("full".equals(mode)) full();
        else if ("oomheap".equals(mode)) oomheap();
        else if ("oomstack".equals(mode)) oomstack();
        else if ("oommeta".equals(mode)) oommeta();
        else if ("oomdirect".equals(mode)) oomdirect();
        else if ("hold".equals(mode)) hold();
        else System.out.println("unknown mode: env probe cycle minor promote bigobj full oomheap oomstack oommeta oomdirect hold");
    }

    /* =============== 1. env: who is collecting, how is the heap cut =============== */

    static void env() {
        System.out.println("collectors reported by the JVM:");
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            System.out.printf("  %-24s count=%d  time=%d ms%n",
                    gc.getName(), gc.getCollectionCount(), gc.getCollectionTime());
        }
        System.out.println();
        Snapshot s = Snapshot.take();
        long young = 0, old = 0;
        for (Snapshot.Line l : s.heap) {
            String n = l.name;
            boolean isOld = n.contains("Old") || n.contains("Tenured");
            long max = l.usage.getMax();
            System.out.printf("  %-22s used=%12s  committed=%12s  max=%12s%n",
                    n, kb(l.usage.getUsed()), kb(l.usage.getCommitted()), max(kb(max)));
            if (isOld) old += max > 0 ? max : l.usage.getCommitted();
            else young += max > 0 ? max : l.usage.getCommitted();
        }
        System.out.printf("  %-22s used=%12s  committed=%12s  max=%12s%n",
                "[heap total]", kb(s.used(true)), kb(s.committed(true)), kb(s.heapMax));
        System.out.printf("  young=%s  old=%s  ratio=1:%.2f%n",
                kb(young), kb(old), old / (double) young);
    }

    /* =============== 2. probe: where does an 8 MB array go =============== */

    static void probe() {
        printPools("before allocation");
        byte[] ballast = new byte[8 * 1024 * 1024];
        ballast[0] = 1;
        printPools("after 8,192 KB array, no GC yet");
        ballast = null;
        System.gc();
        sleep(300);
        printPools("after nulling it and System.gc()");
        System.out.println("read three things:");
        System.out.println("  1) the 8,192 KB lands in Eden, Old does not move");
        System.out.println("  2) Metaspace / Compressed Class Space / Code Cache are non-heap: -Xmx does not cap them");
        System.out.println("  3) used drops back, committed barely moves: collected != returned to the OS");
    }

    /* =============== 3. cycle: reachability, not refcount =============== */

    static class Node {
        Node peer;
        byte[] pad = new byte[1024];
    }

    static void cycle() {
        System.out.println("a and b point at each other, no other reference to them.");
        printPools("before");
        Node a = new Node();
        Node b = new Node();
        a.peer = b;
        b.peer = a;
        WeakReference<Node> wa = new WeakReference<Node>(a);
        WeakReference<Node> wb = new WeakReference<Node>(b);
        a = null;
        b = null;
        System.gc();
        sleep(300);
        System.out.println("after System.gc():");
        System.out.println("  weak ref to a cleared = " + (wa.get() == null));
        System.out.println("  weak ref to b cleared = " + (wb.get() == null));
        printPools("after");
        System.out.println("both died: a refcount would keep them alive at 1 each.");
    }

    /* =============== 4. minor: fill Eden, watch who is collecting =============== */

    static volatile int sink;

    static void minor() {
        System.out.println("each round allocates 300 x 100 KB short-lived arrays = 30,000 KB.");
        for (int round = 1; round <= 4; round++) {
            for (int i = 0; i < 300; i++) {
                byte[] garbage = new byte[100 * 1024];
                garbage[0] = 1;
                sink ^= garbage[0];
            }
            printPools("end of round " + round + ", garbage so far " + String.format("%,d", round * 30000) + " KB");
        }
    }

    /* =============== 5. promote: live set bigger than Survivor =============== */

    static void promote() {
        System.out.println("each round keeps one 3,072 KB array alive, then makes 20,000 KB of garbage.");
        List<byte[]> live = new ArrayList<byte[]>();
        for (int round = 1; round <= 6; round++) {
            byte[] keep = new byte[3 * 1024 * 1024];
            keep[0] = 1;
            live.add(keep);
            for (int i = 0; i < 200; i++) {
                byte[] garbage = new byte[100 * 1024];
                garbage[0] = 1;
                sink ^= garbage[0];
            }
            printPools("end of round " + round + ", live " + String.format("%,d", round * 3072) + " KB");
        }
        System.out.println("live at the end: " + live.size() + " arrays, " + String.format("%,d", live.size() * 3072) + " KB");
    }

    /* =============== 6. bigobj: -XX:PretenureSizeThreshold =============== */

    static void bigobj() {
        System.out.println("needs -XX:+UseSerialGC -XX:PretenureSizeThreshold=1m");
        printPools("before");
        byte[] big = new byte[2 * 1024 * 1024];
        big[0] = 1;
        printPools("after one 2,048 KB array");
        for (int i = 0; i < 30; i++) {
            byte[] small = new byte[100 * 1024];
            small[0] = 1;
            sink ^= small[0];
        }
        printPools("after 3,000 KB of small arrays");
    }

    /* =============== 7. full: the expensive one =============== */

    static void full() {
        List<byte[]> live = new ArrayList<byte[]>();
        for (int i = 0; i < 5; i++) {
            byte[] keep = new byte[1024 * 1024];
            keep[0] = 1;
            live.add(keep);
        }
        printPools("before System.gc()");
        System.gc();
        sleep(300);
        printPools("after System.gc()");
        System.out.println("nobody calls System.gc() in production, but a full old gen walks the same path.");
    }

    /* =============== 8. four OOMs =============== */

    static void oomheap() {
        List<byte[]> keep = new ArrayList<byte[]>();
        long held = 0;
        try {
            while (true) {
                keep.add(new byte[1024 * 1024]);
                held += 1024 * 1024;
                if (held % (5L * 1024 * 1024) == 0) {
                    System.out.println("holding " + kb(held) + " / max " + kb(Runtime.getRuntime().maxMemory()));
                }
            }
        } catch (OutOfMemoryError e) {
            System.out.println();
            System.out.println("[error] " + e);
            System.out.println("[owner] heap, capped by -Xmx");
            System.out.println("[held ] " + kb(held) + " still reachable, GC cannot free it");
            throw e;
        }
    }

    static int depth;

    static void oomstack() {
        try {
            dig(0);
        } catch (StackOverflowError e) {
            System.out.println();
            System.out.println("[error] " + e);
            System.out.println("[owner] VM stack, capped per thread by -Xss");
            System.out.println("[depth] " + depth);
            throw e;
        }
    }

    static void dig(int n) {
        depth = n;
        dig(n + 1);
    }

    static void oommeta() throws Exception {
        byte[] classBytes = readClassBytes("JvmLab$Tiny.class");
        System.out.println("class file used for repeated definition: " + classBytes.length + " bytes");
        List<ClassLoader> keep = new ArrayList<ClassLoader>();
        int n = 0;
        try {
            while (true) {
                TinyLoader loader = new TinyLoader();
                loader.def("JvmLab$Tiny", classBytes);
                keep.add(loader);
                n++;
                if (n % 500 == 0) System.out.println("defined " + n + " classes, " + briefLine(Snapshot.take()));
            }
        } catch (OutOfMemoryError e) {
            System.out.println();
            System.out.println("[error] " + e);
            System.out.println("[owner] Metaspace, capped by -XX:MaxMetaspaceSize");
            System.out.println("[count] " + n + " classes defined, each in its own ClassLoader");
            throw e;
        }
    }

    static class Tiny {
        int a;
        long b;
        String c;
    }

    static class TinyLoader extends ClassLoader {
        Class<?> def(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    static byte[] readClassBytes(String name) throws Exception {
        InputStream in = JvmLab.class.getResourceAsStream(name);
        if (in == null) in = JvmLab.class.getResourceAsStream("/" + name);
        if (in == null) throw new IllegalStateException("cannot read class file: " + name);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        in.close();
        return out.toByteArray();
    }

    static void oomdirect() {
        List<ByteBuffer> keep = new ArrayList<ByteBuffer>();
        long held = 0;
        try {
            while (true) {
                keep.add(ByteBuffer.allocateDirect(1024 * 1024));
                held += 1024 * 1024;
                if (held % (4L * 1024 * 1024) == 0) System.out.println("direct memory held " + kb(held));
            }
        } catch (OutOfMemoryError e) {
            System.out.println();
            System.out.println("[error] " + e);
            System.out.println("[owner] direct memory, off-heap, capped by -XX:MaxDirectMemorySize (defaults to -Xmx)");
            System.out.println("[held ] " + kb(held));
            throw e;
        }
    }

    /* =============== 9. hold: for jstat / jmap from another window =============== */

    static void hold() throws Exception {
        List<byte[]> keep = new ArrayList<byte[]>();
        for (int i = 0; i < 20; i++) keep.add(new byte[1024 * 1024]);
        String pid = ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
        System.out.println("pid = " + pid + ", holding 20,480 KB");
        System.out.println("  jstat -gcutil " + pid + " 1000");
        System.out.println("  jmap -histo:live " + pid);
        for (int round = 1; ; round++) {
            Runtime rt = Runtime.getRuntime();
            long used = rt.totalMemory() - rt.freeMemory();
            System.out.println("sample " + round + ": heap used " + kb(used) + " / max " + kb(rt.maxMemory()));
            Thread.sleep(2000);
        }
    }

    /* =============== printing: one snapshot per block =============== */

    static final class Snapshot {
        static final class Line {
            final String name;
            final MemoryUsage usage;
            Line(String name, MemoryUsage usage) { this.name = name; this.usage = usage; }
        }
        final long heapMax;
        final List<Line> heap = new ArrayList<Line>();
        final List<Line> nonHeap = new ArrayList<Line>();

        private Snapshot(long heapMax) { this.heapMax = heapMax; }

        static Snapshot take() {
            Snapshot s = new Snapshot(Runtime.getRuntime().maxMemory());
            for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                MemoryUsage u = p.getUsage();
                if (u == null) continue;
                (p.getType() == MemoryType.HEAP ? s.heap : s.nonHeap).add(new Line(p.getName(), u));
            }
            return s;
        }

        MemoryUsage find(String poolName) {
            for (Line l : heap) if (l.name.equals(poolName)) return l.usage;
            for (Line l : nonHeap) if (l.name.equals(poolName)) return l.usage;
            return null;
        }

        long used(boolean heapSide) { return sum(heapSide, true); }
        long committed(boolean heapSide) { return sum(heapSide, false); }

        private long sum(boolean heapSide, boolean wantUsed) {
            long total = 0;
            for (Line l : heapSide ? heap : nonHeap) {
                total += wantUsed ? l.usage.getUsed() : l.usage.getCommitted();
            }
            return total;
        }
    }

    static void printPools(String title) {
        Snapshot s = Snapshot.take();
        System.out.println("=== " + title + " ===");
        System.out.println(briefLine(s));
        System.out.println("  " + pad("pool", 24) + pad("kind", 9) + "  " + align("used", 12) + "  " + align("committed", 12) + "  " + align("max", 12));
        System.out.println("  " + pad("[heap] total", 24) + pad("HEAP", 9) + "  " + align(kb(s.used(true)), 12)
                + "  " + align(kb(s.committed(true)), 12) + "  " + align(kb(s.heapMax), 12));
        for (Snapshot.Line l : s.heap) printRow("  " + l.name, "HEAP", l.usage);
        System.out.println("  " + pad("[non-heap] total", 24) + pad("NON_HEAP", 9) + "  " + align(kb(s.used(false)), 12)
                + "  " + align(kb(s.committed(false)), 12) + "  " + align("-", 12));
        for (Snapshot.Line l : s.nonHeap) printRow("  " + l.name, "NON_HEAP", l.usage);
        System.out.println();
    }

    static String briefLine(Snapshot s) {
        MemoryUsage meta = s.find("Metaspace");
        MemoryUsage ccs = s.find("Compressed Class Space");
        long metaUsed = meta == null ? 0 : meta.getUsed();
        long ccsUsed = ccs == null ? 0 : ccs.getUsed();
        return "  meta(non-class)=" + kb(metaUsed) + "  ccs=" + kb(ccsUsed) + "  meta total=" + kb(metaUsed + ccsUsed)
                + "  |  heap=" + kb(s.used(true)) + "  non-heap=" + kb(s.used(false));
    }

    static void printRow(String name, String kind, MemoryUsage u) {
        long max = u.getMax();
        System.out.println("  " + pad(name, 24) + pad(kind, 9) + "  " + align(kb(u.getUsed()), 12)
                + "  " + align(kb(u.getCommitted()), 12) + "  " + align(max(kb(max)), 12));
    }

    /** bytes -> "1,234 KB"; -1 means "no limit defined". */
    static String kb(long bytes) {
        return bytes < 0 ? "n/a" : String.format("%,d KB", bytes / 1024);
    }

    static String max(String s) { return s; }

    static String align(String s, int width) {
        StringBuilder sb = new StringBuilder();
        for (int i = displayWidth(s); i < width; i++) sb.append(' ');
        return sb.append(s).toString();
    }

    static String pad(String s, int width) {
        StringBuilder sb = new StringBuilder(s);
        for (int i = displayWidth(s); i < width; i++) sb.append(' ');
        return sb.toString();
    }

    static int displayWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) w += s.charAt(i) >= 0x2E80 ? 2 : 1;
        return w;
    }

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
