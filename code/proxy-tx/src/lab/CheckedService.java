package lab;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class CheckedService {

    @Autowired
    private JdbcTemplate jdbc;

    @Transactional
    public void plainChecked() throws Exception {
        jdbc.update("insert into t_order(note) values (?)", "checked-plain");
        System.out.println("[L4] plainChecked, txActive=" + TransactionSynchronizationManager.isActualTransactionActive());
        throw new Exception("checked-boom-plain");
    }

    @Transactional(rollbackFor = Exception.class)
    public void rollbackChecked() throws Exception {
        jdbc.update("insert into t_order(note) values (?)", "checked-rb");
        System.out.println("[L4] rollbackChecked, txActive=" + TransactionSynchronizationManager.isActualTransactionActive());
        throw new Exception("checked-boom-rb");
    }
}
