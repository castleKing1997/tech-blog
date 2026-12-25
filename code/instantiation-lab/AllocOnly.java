// 分配和装配是两件事：allocateInstance 只分配、不跑构造器。
// javac -encoding UTF-8 AllocOnly.java && java -Dfile.encoding=UTF-8 AllocOnly
import java.lang.reflect.Field;

public class AllocOnly {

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

    static class Account {
        static int created;                 // 每跑一次构造器加 1
        final String owner;
        long balance;
        boolean frozen = true;              // 字段初始化器

        Account(String owner, long balance) {
            created++;
            this.owner = owner;
            this.balance = balance;
            System.out.println("  [构造器执行] owner=" + owner + " balance=" + balance);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== 正常 new 一个");
        Account a = new Account("张三", 100);
        System.out.println("  created=" + Account.created + " frozen=" + a.frozen);

        System.out.println("== Unsafe.allocateInstance：只分配，不装配");
        Account b = (Account) U.allocateInstance(Account.class);
        System.out.println("  owner=" + b.owner + "  balance=" + b.balance
                + "  frozen=" + b.frozen + "  created=" + Account.created);
        System.out.println("  类指针还在吗 = " + (b.getClass() == Account.class));
    }
}
