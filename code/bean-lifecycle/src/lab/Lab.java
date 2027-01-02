package lab;

import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * Print helper + reflection probe for the three singleton caches.
 * Console output is English only, so Windows GBK consoles do not garble it.
 */
public final class Lab {

    private Lab() {
    }

    public static void out(String tag, String msg) {
        System.out.println("[" + tag + "] " + msg);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cacheField(Object registry, String field) {
        try {
            Field f = DefaultSingletonBeanRegistry.class.getDeclaredField(field);
            f.setAccessible(true);
            return (Map<String, Object>) f.get(registry);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read " + field, e);
        }
    }

    /** Snapshot of level-1 / level-2 / level-3 cache for one bean name, plus total sizes. */
    public static void caches(ApplicationContext ctx, String tag, String beanName) {
        Object registry = ((ConfigurableApplicationContext) ctx).getBeanFactory();
        Map<String, Object> l1 = cacheField(registry, "singletonObjects");
        Map<String, Object> l2 = cacheField(registry, "earlySingletonObjects");
        Map<String, Object> l3 = cacheField(registry, "singletonFactories");
        out(tag, "caches for '" + beanName + "' -> level1(singletonObjects)=" + l1.containsKey(beanName)
                + " level2(earlySingletonObjects)=" + l2.containsKey(beanName)
                + " level3(singletonFactories)=" + l3.containsKey(beanName)
                + " | sizes=" + l1.size() + "/" + l2.size() + "/" + l3.size());
    }

    public static void env() {
        out("ENV", "java.version=" + System.getProperty("java.version")
                + " spring-context=" + ApplicationContext.class.getPackage().getImplementationVersion()
                + " os=" + System.getProperty("os.name"));
    }
}
