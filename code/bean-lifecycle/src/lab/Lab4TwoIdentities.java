package lab;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

import javax.annotation.PostConstruct;

/**
 * Lab 4: one bean, two identities.
 * A is entangled with B (setter cycle) and also matched by an aspect.
 */
public class Lab4TwoIdentities {

    public static class A implements ApplicationContextAware {
        private ApplicationContext ctx;
        private B b;

        @Override
        public void setApplicationContext(ApplicationContext applicationContext) {
            this.ctx = applicationContext;
        }

        @PostConstruct
        public void init() {
            Object fromCtx = ctx.getBean("a");
            Lab.out("L4", "@PostConstruct: isAopProxy(this)=" + AopUtils.isAopProxy(this)
                    + " this.class=" + this.getClass().getName());
            Lab.out("L4", "@PostConstruct: ctx.getBean(\"a\") == this ? " + (fromCtx == this)
                    + " | its class=" + fromCtx.getClass().getName());
            Lab.caches(ctx, "L4-in-init", "a");
        }

        @Autowired
        public void setB(B b) {
            this.b = b;
        }

        public void hello() {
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
            Lab.out("L4", "B populated with A: isProxy=" + AopUtils.isAopProxy(a)
                    + " class=" + a.getClass().getName());
        }

        public A getA() {
            return a;
        }
    }

    @Aspect
    static class Trace {
        @Around("execution(* lab.Lab4TwoIdentities.A.hello(..))")
        public Object around(ProceedingJoinPoint pjp) throws Throwable {
            return pjp.proceed();
        }
    }

    @Configuration
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class Cfg {
        @Bean
        public A a() {
            return new A();
        }

        @Bean
        public B b() {
            return new B();
        }

        @Bean
        public Trace trace() {
            return new Trace();
        }
    }

    public static void run() {
        Lab.out("L4", "=== A <-> B setter cycle, A also matched by an aspect ===");
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(Cfg.class);
        Object pooledA = ctx.getBean("a");
        A aInB = ctx.getBean(B.class).getA();
        Lab.out("L4", "after startup: pooledA isProxy=" + AopUtils.isAopProxy(pooledA)
                + " class=" + pooledA.getClass().getName());
        Lab.out("L4", "after startup: aInB == pooledA ? " + (aInB == pooledA));
        Lab.caches(ctx, "L4-after", "a");
        ctx.close();
    }
}
