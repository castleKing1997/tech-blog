package lab;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Lab 1b: one extra BeanPostProcessor means one extra pass per bean; measure the scaling. */
public class Lab1Scale {

    public static class Counter {
        public Counter() {
        }
    }

    static class CountingBpp implements BeanPostProcessor {
        static int before;
        static int after;

        @Override
        public Object postProcessBeforeInitialization(Object bean, String beanName) {
            if (bean instanceof Counter) {
                before++;
            }
            return bean;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof Counter) {
                after++;
            }
            return bean;
        }
    }

    static void oneRound(int n) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.registerBean("countingBpp", CountingBpp.class);
        for (int i = 0; i < n; i++) {
            ctx.registerBean("counter" + i, Counter.class);
        }
        CountingBpp.before = 0;
        CountingBpp.after = 0;
        long t0 = System.nanoTime();
        ctx.refresh();
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        int bpp = ((AbstractBeanFactory) ctx.getBeanFactory()).getBeanPostProcessors().size();
        Lab.out("SCALE", "beans=" + n
                + " bpp=" + bpp
                + " bppCallsSeenByMyOwnBpp=" + CountingBpp.before + "/" + CountingBpp.after
                + " refreshMs=" + ms);
        ctx.close();
    }

    public static void run() {
        Lab.out("SCALE", "=== startup cost vs bean count ===");
        oneRound(1);
        oneRound(200);
        oneRound(200);
    }
}
