-- 05 持锁会话：把 id = 1 改成 900，不提交，撑 8 秒
-- 这 8 秒里：普通 SELECT 读得到旧值 1000；SELECT ... FOR UPDATE 会被挡住
START TRANSACTION;
UPDATE t_account SET balance = 900 WHERE id = 1;
SELECT SLEEP(8);
ROLLBACK;
