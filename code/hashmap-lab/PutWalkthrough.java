import java.lang.reflect.Field;
import java.util.HashMap;

/**
 * 从头到尾跟一条 put 线：建表 → 落桶 → 冲突挂链 → 到阈值扩容 → 扩容后链怎么拆。
 *
 * 每一步都反射读真实的 table.length / threshold / 桶内节点类型与链长，
 * 不靠推理、不靠背，只把对象当前的内部状态打出来。
 *
 * 场景脚本（hash 全部手工指定，保证落桶可预测）：
 *   1) 第一个 put：懒加载建表，容量 16、阈值 12
 *   2) 两个 hash 也落 1 号桶的 key：同一个桶里挂链，尾插，顺序与插入一致
 *   3) 十个互不冲突的填充 key：size 从 3 推到 13，跨过阈值触发扩容 16 → 32
 *   4) 扩容后原来的 1 号桶被拆成 1 号和 17 号两条链，相对顺序不变
 *
 * 输出用英文标签，避免 Windows 控制台按 GBK 解码出现乱码；注释和文章正文是中文。
 */
public class PutWalkthrough {

    static final class Key {
        final int h;
        final int id;
        Key(int h, int id) { this.h = h; this.id = id; }
        @Override public int hashCode() { return h; }
        @Override public boolean equals(Object o) {
            return o instanceof Key && ((Key) o).h == h && ((Key) o).id == id;
        }
        @Override public String toString() { return "h" + h + "#" + id; }
    }

    static HashMap<Key, Integer> map = new HashMap<>();

    static Object[] table(HashMap<?, ?> m) throws Exception {
        Field f = HashMap.class.getDeclaredField("table");
        f.setAccessible(true);
        return (Object[]) f.get(m);
    }

    static int intField(Object target, String name) throws Exception {
        Field f = HashMap.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(target);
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

    /** 画出一个槽里的链表，同时给出节点数与节点类型 */
    static String bucket(int idx) throws Exception {
        Object[] tab = table(map);
        if (tab == null || idx >= tab.length) return "(no table)";
        Object n = tab[idx];
        if (n == null) return "(empty)";
        StringBuilder sb = new StringBuilder();
        int len = 0;
        String type = n.getClass().getSimpleName();
        while (n != null) {
            if (len > 0) sb.append(" -> ");
            sb.append(nodeField(n, "key"));
            len++;
            n = nodeField(n, "next");
        }
        return type + " len=" + len + ": " + sb;
    }

    static int capacity() throws Exception {
        Object[] tab = table(map);
        return tab == null ? 0 : tab.length;
    }

    static void put(Key k, String note) throws Exception {
        int beforeCap = capacity();
        int beforeSize = map.size();
        map.put(k, k.id);
        int afterCap = capacity();
        Object[] tab = table(map);
        int hash = k.h ^ (k.h >>> 16);
        int idx = (tab.length - 1) & hash;
        StringBuilder ev = new StringBuilder();
        if (beforeCap == 0) ev.append("   <== table created (lazy)");
        if (afterCap != beforeCap && beforeCap != 0)
            ev.append("   <== resize ").append(beforeCap).append(" -> ").append(afterCap);
        System.out.printf("put %-8s hash=%-5d idx=%-3d size %d->%d  table=%-3d thr=%-3d  %s%s%n",
                k, hash, idx, beforeSize, map.size(), afterCap, intField(map, "threshold"),
                bucket(idx), ev);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== phase 1: first put, the table is built lazily ==");
        put(new Key(1, 1), "");

        System.out.println();
        System.out.println("== phase 2: two more keys land in bucket 1, appended at the tail ==");
        put(new Key(17, 2), "");
        put(new Key(33, 3), "");

        System.out.println();
        System.out.println("== phase 3: fillers push size past threshold 12 ==");
        for (int h = 3; h <= 12; h++) {
            put(new Key(h, 100 + h), "");
        }

        System.out.println();
        System.out.println("== phase 4: the old bucket 1 is split into two chains ==");
        System.out.println("bucket[1]  : " + bucket(1));
        System.out.println("bucket[17] : " + bucket(17));
        System.out.println("table=" + capacity() + " threshold=" + intField(map, "threshold"));
    }
}
