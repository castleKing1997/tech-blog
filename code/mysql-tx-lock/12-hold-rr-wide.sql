-- 12 组的持锁会话（RR）：t_wide 同样 20000 行、命中 20 行，只是行更宽
START TRANSACTION;
UPDATE t_wide SET pad = 'x' WHERE k = 500;
SELECT SLEEP(9);
ROLLBACK;
