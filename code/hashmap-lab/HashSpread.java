import java.lang.reflect.Field;
import java.util.HashMap;

/**
 * 题眼三：扰动函数不是为了“让 hash 更随机”。
 *
 * 两件事：
 * 1) 1000 个只有高 16 位有区别的 int（i<<16），在容量 16 下：
 *    朴素下标 (n-1)&h 全部挤在 0 号桶；HashMap 的 hash() 扰动后铺满 16 个桶。
 * 2) 反射验证一对样本：1 与 65537，落桶分别是 1 号与 0 号。
 */
public class HashSpread {

    static int spread(int h) { return h ^ (h >>> 16); }

    static Object[] table(HashMap<?, ?> map) throws Exception {
        Field f = HashMap.class.getDeclaredField("table");
        f.setAccessible(true);
        return (Object[]) f.get(map);
    }

    public static void main(String[] args) throws Exception {
        int cap = 16, mask = cap - 1, n = 1000;
        int[] naive = new int[cap];
        int[] perturbed = new int[cap];
        for (int i = 1; i <= n; i++) {
            int h = i << 16;                 // 低 16 位全 0，只有高位有信息
            naive[h & mask]++;
            perturbed[spread(h) & mask]++;
        }
        System.out.println("keys = i<<16, i=1.." + n + ", table cap=" + cap);
        System.out.println("naive  (n-1)&h        : distinct buckets=" + distinct(naive)
                + ", max chain=" + max(naive));
        System.out.println("HashMap hash(h)^(h>>>16): distinct buckets=" + distinct(perturbed)
                + ", max chain=" + max(perturbed));
        System.out.println("naive  bucket load    : " + java.util.Arrays.toString(naive));
        System.out.println("spread bucket load    : " + java.util.Arrays.toString(perturbed));

        // 反射验证：1 与 65537 在容量 16 的实例里落在不同桶
        HashMap<Integer, Integer> map = new HashMap<>(16);
        map.put(1, 1);
        map.put(65537, 2);
        Object[] tab = table(map);
        System.out.println();
        System.out.println("table length = " + tab.length);
        System.out.println("bucket[0] = " + tab[0] + "   (key=65537, hashCode=65537, naive index=" + (65537 & mask) + ")");
        System.out.println("bucket[1] = " + tab[1] + "   (key=1,     hashCode=1,     naive index=" + (1 & mask) + ")");
    }

    static int distinct(int[] a) {
        int c = 0;
        for (int v : a) if (v > 0) c++;
        return c;
    }

    static int max(int[] a) {
        int m = 0;
        for (int v : a) m = Math.max(m, v);
        return m;
    }
}
