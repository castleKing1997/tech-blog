package lab;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OrderApiImpl implements OrderApi {

    @Autowired
    private JdbcTemplate jdbc;

    @Override
    @Transactional
    public void place(String note) {
        jdbc.update("insert into t_order(note) values (?)", note);
    }
}
