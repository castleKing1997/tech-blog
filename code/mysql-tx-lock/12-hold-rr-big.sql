-- 12 组的持锁会话（RR）：同样命中 20 行，但表宽不同
-- 用 docker exec -d 起，另开连接在 2.5 秒后跑 p-pages.sql
START TRANSACTION;
UPDATE t_big SET pad = 'x' WHERE k = 500;
SELECT SLEEP(9);
ROLLBACK;
