// 对象头第二格存的是「这个对象属于哪个类」的指针，指向方法区里的类元数据。
// 同一份类元数据，所有实例共用一个指针：这就是实例和类之间的那根线。
// javac -encoding UTF-8 KlassLink.java
// java -Dfile.encoding=UTF-8 KlassLink
// java -Dfile.encoding=UTF-8 -XX:-UseCompressedOops KlassLink
import java.lang.reflect.Field;

public class KlassLink {

    static final sun.misc.Unsafe U;
    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (sun.misc.Unsafe) f.get(null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static class A { int f; }

    static class B extends A { int g; }

    public static void main(String[] args) {
        int ref = U.arrayIndexScale(Object[].class);     // 4 = 压缩指针开着，8 = 关着
        System.out.println("JVM " + System.getProperty("java.version")
                + "，引用宽度 " + ref + " 字节，对象头 "
                + (ref == 4 ? "12" : "16") + " 字节");

        A a1 = new A();
        A a2 = new A();
        B b1 = new B();

        System.out.println("a1 的类指针 = 0x" + klass(a1, ref));
        System.out.println("a2 的类指针 = 0x" + klass(a2, ref) + "   a1 与 a2 一样吗 = "
                + klass(a1, ref).equals(klass(a2, ref)));
        System.out.println("b1 的类指针 = 0x" + klass(b1, ref) + "   b1 与 a1 一样吗 = "
                + klass(b1, ref).equals(klass(a1, ref)));

        // 两格头：第一格 Mark Word，第二格类指针（压缩时只占 4 字节）
        System.out.printf("%n%-6s %-18s %-18s%n", "", "Mark Word(8B)", "类指针");
        System.out.printf("%-6s 0x%016X %s%n", "a1", U.getLong(a1, 0L), "0x" + klass(a1, ref));
        System.out.printf("%-6s 0x%016X %s%n", "b1", U.getLong(b1, 0L), "0x" + klass(b1, ref));
    }

    static String klass(Object o, int ref) {
        if (ref == 4) return String.format("%08X", U.getInt(o, 8L));
        return String.format("%016X", U.getLong(o, 8L));
    }
}
