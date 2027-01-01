-- 12 组的持锁会话（RR）：t_small 只有 1000 行，命中 1 行
START TRANSACTION;
UPDATE t_small SET pad = 'x' WHERE k = 500;
SELECT SLEEP(9);
ROLLBACK;
