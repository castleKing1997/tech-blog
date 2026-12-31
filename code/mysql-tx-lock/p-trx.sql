-- 探针：当前活着的事务
SELECT trx_id, trx_state, trx_isolation_level, trx_rows_modified,
       TIMESTAMPDIFF(SECOND, trx_started, NOW()) AS age_s
FROM information_schema.innodb_trx
ORDER BY trx_started;
