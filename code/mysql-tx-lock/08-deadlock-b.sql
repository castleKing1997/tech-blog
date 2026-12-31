-- 08-b 死锁的另一半：反着来，先 id = 2 再去 id = 1，环就闭合
-- 期望：ERROR 1213，被 InnoDB 挑成牺牲者；下面的耗时是「撞上到被回滚」的全程
SET SESSION innodb_lock_wait_timeout = 10;
SET @t0 = NOW(6);
START TRANSACTION;
UPDATE t_account SET balance = balance + 1 WHERE id = 2;
UPDATE t_account SET balance = balance + 1 WHERE id = 1;
COMMIT;
SELECT ROUND(TIMESTAMPDIFF(MICROSECOND, @t0, NOW(6)) / 1000, 1) AS ms_until_victim;
