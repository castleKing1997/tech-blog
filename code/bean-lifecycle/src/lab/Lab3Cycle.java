package lab;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Lab 3: setter-injection cycle vs constructor-injection cycle, same two classes. */
public class Lab3Cycle {

    public static class A {
        private B b;

        @Autowired
        public void setB(B b) {
            this.b = b;
        }

        public B getB() {
            return b;
        }
    }

    public static class B {
        private A a;

        @Autowired
        public void setA(A a) {
            this.a = a;
        }

        public A getA() {
            return a;
        }
    }

    @Configuration
    static class SetterCfg {
        @Bean
        public A a() {
            return new A();
        }

        @Bean
        public B b() {
            return new B();
        }
    }

    public static class CtorA {
        private final CtorB b;

        public CtorA(CtorB b) {
            this.b = b;
        }
    }

    public static class CtorB {
        private final CtorA a;

        public CtorB(CtorA a) {
            this.a = a;
        }
    }

    @Configuration
    static class CtorCfg {
        @Bean
        public CtorA ctorA(CtorB ctorB) {
            return new CtorA(ctorB);
        }

        @Bean
        public CtorB ctorB(CtorA ctorA) {
            return new CtorB(ctorA);
        }
    }

    public static void run() {
        Lab.out("L3", "=== setter injection: A needs B, B needs A ===");
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(SetterCfg.class);
        A a = ctx.getBean(A.class);
        B b = ctx.getBean(B.class);
        Lab.out("L3", "b.getA() == ctx.getBean(a) ? " + (b.getA() == a));
        Lab.out("L3", "a.getB() == ctx.getBean(b) ? " + (a.getB() == b));
        ctx.close();

        Lab.out("L3", "=== constructor injection: same graph, only the injection style changed ===");
        try {
            new AnnotationConfigApplicationContext(CtorCfg.class);
            Lab.out("L3", "unexpected: context started");
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            Lab.out("L3", "rootCause=" + root.getClass().getName());
            Lab.out("L3", "message=" + root.getMessage());
        }
    }
}
