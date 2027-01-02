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
 * Lab 2: calling ctx.getBean(yourOwnName) inside @PostConstruct.
 * Round A has an aspect on the bean, round B has no aspect.
 */
public class Lab2Self {

    public static class SelfBean implements ApplicationContextAware {
        private ApplicationContext ctx;
        private String result = "not reached";

        @Override
        public void setApplicationContext(ApplicationContext applicationContext) {
            this.ctx = applicationContext;
        }

        @PostConstruct
        public void init() {
            Lab.caches(ctx, "L2-before", "selfBean");
            try {
                Object early = ctx.getBean("selfBean");
                result = "sameAsThis=" + (early == this)
                        + " isProxy=" + AopUtils.isAopProxy(early)
                        + " class=" + early.getClass().getName();
            } catch (Throwable t) {
                result = "threw " + t.getClass().getName() + " | " + t.getMessage();
            }
            Lab.out("L2", "getBean(self) inside @PostConstruct -> " + result);
            Lab.caches(ctx, "L2-after", "selfBean");
        }

        public void work() {
        }

        public String getResult() {
            return result;
        }
    }

    @Aspect
    static class Trace {
        @Around("execution(* lab.Lab2Self.SelfBean.work(..))")
        public Object around(ProceedingJoinPoint pjp) throws Throwable {
            return pjp.proceed();
        }
    }

    @Configuration
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class WithAop {
        @Bean
        public SelfBean selfBean() {
            return new SelfBean();
        }

        @Bean
        public Trace trace() {
            return new Trace();
        }
    }

    @Configuration
    static class NoAop {
        @Bean
        public SelfBean selfBean() {
            return new SelfBean();
        }
    }

    public static void run() {
        Lab.out("L2", "=== round A: aspect on the bean ===");
        AnnotationConfigApplicationContext a = new AnnotationConfigApplicationContext(WithAop.class);
        Object finalA = a.getBean("selfBean");
        Lab.out("L2", "after startup: getBean(selfBean) isProxy=" + AopUtils.isAopProxy(finalA)
                + " class=" + finalA.getClass().getName());
        a.close();

        Lab.out("L2", "=== round B: no aspect ===");
        AnnotationConfigApplicationContext b = new AnnotationConfigApplicationContext(NoAop.class);
        Object finalB = b.getBean("selfBean");
        Lab.out("L2", "after startup: getBean(selfBean) isProxy=" + AopUtils.isAopProxy(finalB)
                + " class=" + finalB.getClass().getName());
        b.close();
    }
}
