package lab;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.BeanNameAware;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;

/** Lab 1: the twelve callbacks of one bean, in the order the container actually invokes them. */
public class Lab1Order {

    public static class Dep {
        public Dep() {
            Lab.out("L1", "dependency Dep is created first (Probe needs it)");
        }
    }

    public static class Probe implements BeanNameAware, BeanFactoryAware, ApplicationContextAware,
            InitializingBean, DisposableBean {

        public Probe() {
            Lab.out("L1", "01 createBeanInstance (constructor)");
        }

        @Autowired
        public void setDep(Dep dep) {
            Lab.out("L1", "02 populateBean (@Autowired setter)");
        }

        @Override
        public void setBeanName(String name) {
            Lab.out("L1", "03 Aware: BeanNameAware");
        }

        @Override
        public void setBeanFactory(BeanFactory beanFactory) {
            Lab.out("L1", "03 Aware: BeanFactoryAware");
        }

        @Override
        public void setApplicationContext(ApplicationContext ctx) {
            Lab.out("L1", "03 Aware: ApplicationContextAware");
        }

        @PostConstruct
        public void postConstruct() {
            Lab.out("L1", "05 @PostConstruct");
        }

        @Override
        public void afterPropertiesSet() {
            Lab.out("L1", "06 afterPropertiesSet");
        }

        public void customInit() {
            Lab.out("L1", "07 init-method");
        }

        @PreDestroy
        public void preDestroy() {
            Lab.out("L1", "10 @PreDestroy");
        }

        @Override
        public void destroy() {
            Lab.out("L1", "11 DisposableBean.destroy");
        }

        public void customDestroy() {
            Lab.out("L1", "12 destroy-method");
        }
    }

    static class TraceBpp implements BeanPostProcessor {
        @Override
        public Object postProcessBeforeInitialization(Object bean, String beanName) {
            if ("probe".equals(beanName)) {
                Lab.out("L1", "04 BPP.postProcessBeforeInitialization");
            }
            return bean;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if ("probe".equals(beanName)) {
                Lab.out("L1", "08 BPP.postProcessAfterInitialization");
            }
            return bean;
        }
    }

    @Configuration
    static class Cfg {
        @Bean
        public Dep dep() {
            return new Dep();
        }

        @Bean(initMethod = "customInit", destroyMethod = "customDestroy")
        public Probe probe() {
            return new Probe();
        }

        @Bean
        public static BeanPostProcessor traceBpp() {
            return new TraceBpp();
        }
    }

    public static void run() {
        Lab.out("L1", "=== twelve steps of one bean ===");
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(Cfg.class);
        AbstractBeanFactory bf = (AbstractBeanFactory) ctx.getBeanFactory();
        Lab.out("L1", "BPP_COUNT=" + bf.getBeanPostProcessors().size());
        for (BeanPostProcessor bpp : bf.getBeanPostProcessors()) {
            Lab.out("L1", "  bpp -> " + bpp.getClass().getName());
        }
        Lab.out("L1", "singletons in context before close=" + ctx.getBeanFactory().getSingletonNames().length);
        ctx.close();
        Lab.out("L1", "=== closed ===");
    }
}
