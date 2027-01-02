package lab;

import java.sql.Connection;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class TxBoundaryService {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource ds;

    private static Connection connSeenInTx;

    @Transactional
    public void twoReadsInOneTx() throws Exception {
        Connection c1 = DataSourceUtils.getConnection(ds);
        Connection c2 = DataSourceUtils.getConnection(ds);
        connSeenInTx = c1;
        System.out.println("[L6] in tx, sameConnection=" + (c1 == c2)
                + " autoCommit=" + c1.getAutoCommit()
                + " txName=" + TransactionSynchronizationManager.getCurrentTransactionName());
        jdbc.update("insert into t_order(note) values (?)", "boundary");
    }

    public boolean sameAsTxConnection() throws Exception {
        Connection after = DataSourceUtils.getConnection(ds);
        boolean same = (after == connSeenInTx);
        System.out.println("[L6] after tx, sameConnection=" + same + " autoCommit=" + after.getAutoCommit());
        DataSourceUtils.releaseConnection(after, ds);
        return same;
    }
}
