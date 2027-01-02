package lab;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class AccessService {

    @Autowired
    private JdbcTemplate jdbc;

    @Transactional
    protected void protectedTx(String note) {
        jdbc.update("insert into t_order(note) values (?)", note);
        System.out.println("[L5] protectedTx body, txActive=" + TransactionSynchronizationManager.isActualTransactionActive()
                + " txName=" + TransactionSynchronizationManager.getCurrentTransactionName());
        throw new IllegalStateException("boom-protected");
    }

    @Transactional
    public void publicTx(String note) {
        jdbc.update("insert into t_order(note) values (?)", note);
        System.out.println("[L5] publicTx body, txActive=" + TransactionSynchronizationManager.isActualTransactionActive()
                + " txName=" + TransactionSynchronizationManager.getCurrentTransactionName());
        throw new IllegalStateException("boom-public");
    }
}
