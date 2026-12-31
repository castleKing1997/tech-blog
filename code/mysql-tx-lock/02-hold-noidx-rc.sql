-- 02 同一句 UPDATE，持锁会话切到 READ-COMMITTED
-- 只改当前会话，不动全局；其余与 01 完全一样
SET SESSION transaction_isolation = 'READ-COMMITTED';
START TRANSACTION;
UPDATE t_big SET pad = 'x' WHERE k = 500;
SELECT SLEEP(6);
ROLLBACK;
