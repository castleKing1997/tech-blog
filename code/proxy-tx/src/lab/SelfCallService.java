package lab;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class SelfCallService {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext ctx;

    @Transactional
    public void outerCatchesSelf() {
        jdbc.update("insert into t_order(note) values (?)", "outer-self");
        System.out.println("[L1] outer entry, txActive=" + TransactionSynchronizationManager.isActualTransactionActive()
                + " txName=" + TransactionSynchronizationManager.getCurrentTransactionName());
        System.out.println("[L1] this == beanInPool ? " + (this == ctx.getBean(SelfCallService.class))
                + " isAopProxy(this)=" + org.springframework.aop.support.AopUtils.isAopProxy(this));
        try {
            this.inner("self");
        } catch (RuntimeException e) {
            System.out.println("[L1] outer caught: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
        System.out.println("[L1] outer about to return normally");
    }

    @Transactional
    public void outerCatchesProxy() {
        jdbc.update("insert into t_order(note) values (?)", "outer-proxy");
        System.out.println("[L2] outer entry, txActive=" + TransactionSynchronizationManager.isActualTransactionActive()
                + " txName=" + TransactionSynchronizationManager.getCurrentTransactionName());
        try {
            ctx.getBean(SelfCallService.class).inner("proxy");
        } catch (RuntimeException e) {
            System.out.println("[L2] outer caught: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
        System.out.println("[L2] outer about to return normally");
    }

    @Transactional
    public void inner(String who) {
        jdbc.update("insert into t_order(note) values (?)", "inner-" + who);
        System.out.println("[" + who + "] inner body, txActive=" + TransactionSynchronizationManager.isActualTransactionActive()
                + " txName=" + TransactionSynchronizationManager.getCurrentTransactionName());
        throw new IllegalStateException("boom-" + who);
    }
}
