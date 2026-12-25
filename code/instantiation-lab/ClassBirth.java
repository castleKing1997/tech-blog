// 一个类从「被初始化」到「对象装好字段」的顺序，全部靠打印出来看。
// javac -encoding UTF-8 ClassBirth.java && java -Dfile.encoding=UTF-8 ClassBirth
public class ClassBirth {

    static void p(String s) { System.out.println(s); }

    static class A {
        static int sx = v("A 静态字段 sx");
        static { p("A 静态块"); }
        int f = v("A 字段 f 初始化");
        A() { p("A 构造器体"); }
        static int v(String t) { p(t); return 1; }
    }

    static class B extends A {
        static int sy = v("B 静态字段 sy");
        static { p("B 静态块"); }
        int g = v("B 字段 g 初始化");
        B() { p("B 构造器体"); }
    }

    static class C {
        static final int CONST = 42;                        // 编译期常量，会被内联进 main
        static final int NOT_CONST = Integer.parseInt("42"); // 运行期才算得出来
        static { p("C 静态块"); }
    }

    public static void main(String[] args) {
        p("== main 开始：B 这个类还没被初始化");
        new B();
        p("== 第二次 new B：类的部分不再出现");
        new B();
        p("== 读 C.CONST（编译期常量）");
        int c = C.CONST;
        p("== 读 C.NOT_CONST（运行期常量）");
        int nc = C.NOT_CONST;
        p("== new A[3]（只建数组，不初始化元素类型）");
        A[] arr = new A[3];
        p("== 结束：" + c + " / " + nc + " / " + arr.length);
    }
}
