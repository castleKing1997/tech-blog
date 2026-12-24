import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 题眼二：扩容到底会不会打乱顺序？
 *
 * 三个 hashCode 分别为 1 / 17 / 33 的 key，在容量 16 下同落 1 号桶；
 * 插入顺序故意与大小顺序相反（33、1、17），然后塞入填充元素触发扩容到 32。
 * 依次打印：插入顺序、扩容前遍历顺序、扩容后遍历顺序、扩容后 1 号与 17 号桶的链。
 *
 * 另外按 JDK 7 的 transfer（头插）复现同一条链的搬迁结果，作为对照。
 */
public class ResizeOrder {

    static final class Key {
        final int h;
        Key(int h) { this.h = h; }
        @Override public int hashCode() { return h; }
        @Override public boolean equals(Object o) { return o instanceof Key && ((Key) o).h == h; }
        @Override public String toString() { return "h" + h; }
    }

    static Object[] table(HashMap<?, ?> map) throws Exception {
        Field f = HashMap.class.getDeclaredField("table");
        f.setAccessible(true);
        return (Object[]) f.get(map);
    }

    static Object nodeField(Object node, String name) throws Exception {
        Class<?> c = node.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(node);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    static String chainAt(Object[] tab, int idx) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Object n = tab[idx]; n != null; n = nodeField(n, "next")) {
            sb.append(n.getClass().getSimpleName()).append('(');
            Object k = nodeField(n, "key");
            sb.append(k).append(") -> ");
        }
        return sb.length() == 0 ? "(empty)" : sb.append("null").toString();
    }

    static List<Key> order(HashMap<Key, Integer> map) {
        List<Key> keys = new ArrayList<>();
        for (Map.Entry<Key, Integer> e : map.entrySet()) keys.add(e.getKey());
        return keys;
    }

    /** 只保留我们关心的三个 key，按遍历出现顺序输出 */
    static List<Key> pick(List<Key> all, int[] hs) {
        List<Key> out = new ArrayList<>();
        for (Key k : all) for (int h : hs) if (k.h == h) out.add(k);
        return out;
    }

    /** JDK 7 transfer 的头插：对一条链反复头插，结果就是逆序 */
    static List<Integer> jdk7Transfer(List<Integer> chain) {
        List<Integer> newTableBucket = new ArrayList<>();  // 模拟 newTable[i] 这个槽
        for (Integer e : chain) {
            newTableBucket.add(0, e);                      // e.next = newTable[i]; newTable[i] = e;
        }
        return newTableBucket;
    }

    public static void main(String[] args) throws Exception {
        HashMap<Key, Integer> map = new HashMap<>(16);
        int[] hs = {33, 1, 17};
        for (int h : hs) map.put(new Key(h), h);

        System.out.println("insert order      : " + hs[0] + ", " + hs[1] + ", " + hs[2]);
        Object[] tab = table(map);
        System.out.println("table before resize: " + tab.length);
        System.out.println("bucket[1] chain    : " + chainAt(tab, 1));
        System.out.println("iteration before   : " + pick(order(map), hs));

        // 塞填充元素把 size 推过 12，触发一次扩容到 32
        // 填充 hash 取 16*i+2：在容量 16 落 2 号桶、容量 32 落 2 或 18 号桶，不污染 1/17 号桶
        int i = 1;
        while (table(map).length == 16) map.put(new Key(16 * i++ + 2), 0);

        tab = table(map);
        System.out.println();
        System.out.println("table after resize : " + tab.length);
        System.out.println("bucket[1] chain    : " + chainAt(tab, 1));
        System.out.println("bucket[17] chain   : " + chainAt(tab, 17));
        System.out.println("iteration after    : " + pick(order(map), hs));

        System.out.println();
        System.out.println("JDK7 transfer(head-insert) on chain [33, 1]: " + jdk7Transfer(java.util.Arrays.asList(33, 1)));
        System.out.println("JDK8 split    (tail-insert) on chain [33, 1]: [33, 1]");
    }
}
