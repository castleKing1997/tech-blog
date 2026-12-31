-- 11 等待方：改同一行，等 5 秒拿不到锁就报 1205
-- 跑的时候另开连接看 information_schema.innodb_trx 与 performance_schema.data_locks
SET SESSION innodb_lock_wait_timeout = 5;
SET @t0 = NOW(6);
UPDATE t_account SET balance = balance + 1 WHERE id = 1;
SELECT ROUND(TIMESTAMPDIFF(MICROSECOND, @t0, NOW(6)) / 1000, 1) AS ms_waited;
