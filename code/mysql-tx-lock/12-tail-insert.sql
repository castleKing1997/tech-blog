-- 12 组：持锁方在跑的时候，往表尾插一行，看会不会被 supremum 上的间隙锁挡住
-- 只改 20 行，但扫过的页尾都在锁里，表尾插入也得等
SET SESSION innodb_lock_wait_timeout = 2;
SET @t0 = NOW(6);
INSERT INTO t_big (id, k, pad) VALUES (30000, 0, 'tail');
SELECT ROUND(TIMESTAMPDIFF(MICROSECOND, @t0, NOW(6)) / 1000, 1) AS ms_waited, ROW_COUNT() AS inserted;
