-- 12 组的持锁会话（RR）：t_tiny 只有 100 行，且 k = 500 一行都不命中
-- 一行没改，只要扫过，页尾那批间隙锁照样加上
START TRANSACTION;
UPDATE t_tiny SET pad = 'x' WHERE k = 500;
SELECT SLEEP(9);
ROLLBACK;
