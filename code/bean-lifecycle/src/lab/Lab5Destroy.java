package lab;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

/** Lab 5: creation order vs destruction order. */
public class Lab5Destroy {

    static class Node implements DisposableBean {
        private final String name;

        Node(String name) {
            this.name = name;
            Lab.out("L5", "created " + name);
        }

        @Override
        public void destroy() {
            Lab.out("L5", "destroyed " + name);
        }
    }

    @Configuration
    static class Cfg {
        @Bean
        public Node first() {
            return new Node("first");
        }

        @Bean
        public Node second() {
            return new Node("second");
        }

        @Bean
        @DependsOn({"first", "second"})
        public Node third() {
            return new Node("third");
        }
    }

    public static void run() {
        Lab.out("L5", "=== creation order then destroy order ===");
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(Cfg.class);
        Lab.out("L5", "bean names in registration order: " + String.join(",", ctx.getBeanFactory().getSingletonNames()));
        ctx.close();
    }
}
