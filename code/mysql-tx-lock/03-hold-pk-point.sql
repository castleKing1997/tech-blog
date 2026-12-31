-- 03 主键点查：WHERE id = 2 走 PRIMARY 等值
START TRANSACTION;
UPDATE t_account SET balance = balance - 1 WHERE id = 2;
SELECT SLEEP(6);
ROLLBACK;
