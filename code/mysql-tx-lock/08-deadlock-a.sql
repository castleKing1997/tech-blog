-- 08-a 死锁的一半：先改 id = 1，睡 1 秒，再去改 id = 2
START TRANSACTION;
UPDATE t_account SET balance = balance + 1 WHERE id = 1;
SELECT SLEEP(1);
UPDATE t_account SET balance = balance + 1 WHERE id = 2;
COMMIT;
SELECT id, balance FROM t_account WHERE id IN (1, 2) ORDER BY id;
