-- 01 持锁会话（RR，默认隔离级别）：改 20 行，睡 6 秒，回滚
-- 预期：这 6 秒里 t_big 上会出现大量锁，另开连接数 performance_schema.data_locks
START TRANSACTION;
UPDATE t_big SET pad = 'x' WHERE k = 500;
SELECT SLEEP(6);
ROLLBACK;
