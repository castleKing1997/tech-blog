package lab;

import java.util.logging.LogManager;

import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

public class Main {

    private static AnnotationConfigApplicationContext ctx;
    private static JdbcTemplate jdbc;

    public static void main(String[] args) throws Exception {
        LogManager.getLogManager().reset();

        ctx = new AnnotationConfigApplicationContext(TxConfig.class);
        jdbc = ctx.getBean(JdbcTemplate.class);
        jdbc.execute("create table t_order(id bigint auto_increment primary key, note varchar(64))");
        System.out.println("spring=" + org.springframework.core.SpringVersion.getVersion()
                + " jdk=" + System.getProperty("java.version"));

        lab1SelfCall();
        lab2ProxyCall();
        lab3WhoIsInThePool();
        lab4Checked();
        lab5Modifier();
        lab6Boundary();

        ctx.close();
    }

    private static void truncate() {
        jdbc.execute("truncate table t_order");
    }

    private static void rows(String tag) {
        System.out.println("[rows] " + tag + " = " + jdbc.queryForObject("select count(*) from t_order", Integer.class));
    }

    private static void head(String title) {
        System.out.println();
        System.out.println("==== " + title + " ====");
    }

    private static void lab1SelfCall() {
        head("L1 this.inner() : annotated, but no proxy on the way");
        truncate();
        SelfCallService s = ctx.getBean(SelfCallService.class);
        s.outerCatchesSelf();
        rows("L1 after outer returned");
    }

    private static void lab2ProxyCall() {
        head("L2 same body, inner called through the proxy");
        truncate();
        SelfCallService s = ctx.getBean(SelfCallService.class);
        try {
            s.outerCatchesProxy();
            System.out.println("[L2] outer returned without exception");
        } catch (Throwable t) {
            System.out.println("[L2] outer threw: " + t.getClass().getName());
            System.out.println("[L2] message: " + t.getMessage());
        }
        rows("L2 after outer returned");
    }

    private static void lab3WhoIsInThePool() {
        head("L3 what the container hands you");
        Object byInterface = ctx.getBean(OrderApi.class);
        Object byClass = ctx.getBean(SelfCallService.class);
        System.out.println("[L3] bean(OrderApi).class = " + byInterface.getClass().getName());
        System.out.println("[L3] bean(OrderApi): isAopProxy=" + AopUtils.isAopProxy(byInterface)
                + " isJdkDynamicProxy=" + AopUtils.isJdkDynamicProxy(byInterface)
                + " isCglibProxy=" + AopUtils.isCglibProxy(byInterface));
        System.out.println("[L3] bean(SelfCallService).class = " + byClass.getClass().getName());
        System.out.println("[L3] bean(SelfCallService): isAopProxy=" + AopUtils.isAopProxy(byClass)
                + " isJdkDynamicProxy=" + AopUtils.isJdkDynamicProxy(byClass)
                + " isCglibProxy=" + AopUtils.isCglibProxy(byClass)
                + " superclass=" + byClass.getClass().getSuperclass().getName());
    }

    private static void lab4Checked() {
        head("L4 checked exception, with and without rollbackFor");
        CheckedService s = ctx.getBean(CheckedService.class);

        truncate();
        try {
            s.plainChecked();
        } catch (Exception e) {
            System.out.println("[L4] plain caught: " + e.getClass().getName());
        }
        rows("L4 plainChecked (no rollbackFor)");

        truncate();
        try {
            s.rollbackChecked();
        } catch (Exception e) {
            System.out.println("[L4] rollbackFor caught: " + e.getClass().getName());
        }
        rows("L4 rollbackChecked (rollbackFor=Exception)");
    }

    private static void lab5Modifier() {
        head("L5 protected vs public, same bean, same annotation");
        AccessService s = ctx.getBean(AccessService.class);
        System.out.println("[L5] bean class = " + s.getClass().getName());

        truncate();
        try {
            s.protectedTx("protected");
        } catch (RuntimeException e) {
            System.out.println("[L5] protected call threw: " + e.getClass().getSimpleName());
        }
        rows("L5 protectedTx");

        truncate();
        try {
            s.publicTx("public");
        } catch (RuntimeException e) {
            System.out.println("[L5] public call threw: " + e.getClass().getSimpleName());
        }
        rows("L5 publicTx");
    }

    private static void lab6Boundary() throws Exception {
        head("L6 where the transaction boundary actually is");
        truncate();
        TxBoundaryService s = ctx.getBean(TxBoundaryService.class);
        s.twoReadsInOneTx();
        System.out.println("[L6] bean class = " + s.getClass().getName());
        s.sameAsTxConnection();
        rows("L6 after commit");
    }
}
