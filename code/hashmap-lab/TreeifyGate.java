import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * 题眼一：链表到 8 就树化？先看 table 长度够不够 64。
 *
 * 用 hashCode 恒为 1 的 key，让所有元素落进同一个桶，
 * 逐个 put 并反射读出 table 长度与桶首节点的真实类型。
 *
 * JDK 8u171 预期：9 个元素时只扩容到 32，10 个扩到 64，11 个才变 TreeNode。
 */
public class TreeifyGate {

    static final class Key {
        final int id;
        Key(int id) { this.id = id; }
        @Override public int hashCode() { return 1; }
        @Override public boolean equals(Object o) { return o instanceof Key && ((Key) o).id == id; }
        @Override public String toString() { return "K" + id; }
    }

    static Object[] table(HashMap<?, ?> map) throws Exception {
        Field f = HashMap.class.getDeclaredField("table");
        f.setAccessible(true);
        return (Object[]) f.get(map);
    }

    public static void main(String[] args) throws Exception {
        HashMap<Key, Integer> map = new HashMap<>(16);
        System.out.printf("%-4s %-6s %-7s %-12s %-8s%n",
                "put", "size", "table", "bucket[1]", "chainLen");

        for (int i = 1; i <= 12; i++) {
            map.put(new Key(i), i);
            Object[] tab = table(map);
            int idx = (tab.length - 1) & 1;          // hash(Key)=1，扰动后仍是 1
            Object head = tab[idx];
            int len = 0;
            for (Object n = head; n != null; n = next(n)) len++;
            String cls = head == null ? "-" : head.getClass().getSimpleName();
            System.out.printf("%-4d %-6d %-7d %-12s %-8d%n", i, map.size(), tab.length, cls, len);
        }

        System.out.println();
        System.out.println("thresholds: TREEIFY_THRESHOLD=8, UNTREEIFY_THRESHOLD=6, MIN_TREEIFY_CAPACITY=64");

        System.out.println();
        System.out.println("== 反向：树化之后再 remove，什么时候退回链表 ==");
        System.out.printf("%-6s %-6s %-7s %-12s %-8s%n", "remove", "size", "table", "bucket[1]", "len");
        for (int i = 12; i >= 1; i--) {
            map.remove(new Key(i));
            Object[] tab = table(map);
            Object head = tab[1];
            int len = 0;
            for (Object n = head; n != null; n = next(n)) len++;
            String cls = head == null ? "-" : head.getClass().getSimpleName();
            System.out.printf("%-6d %-6d %-7d %-12s %-8d%n", i, map.size(), tab.length, cls, len);
        }
    }

    static Object next(Object node) throws Exception {
        Class<?> c = node.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField("next");
                f.setAccessible(true);
                return f.get(node);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException("next");
    }
}
