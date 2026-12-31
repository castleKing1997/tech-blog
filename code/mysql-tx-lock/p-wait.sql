-- 探针：谁在跑、谁在等，锁是 GRANTED 还是 WAITING
SELECT trx_id, trx_state, trx_rows_modified,
       TIMESTAMPDIFF(SECOND, trx_started, NOW()) AS age_s,
       trx_query
FROM information_schema.innodb_trx
ORDER BY trx_started;

SELECT ENGINE_TRANSACTION_ID AS trx, INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS, LOCK_DATA
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_account'
ORDER BY LOCK_STATUS, LOCK_DATA;
