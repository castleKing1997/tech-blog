-- 06-b 插入一行不存在的 id = 15（隔离级别不动，就是默认 RR）
-- 对面持锁会话是 RR 时：等 3 秒，报 1205
-- 对面持锁会话是 RC 时：立刻成功
SET SESSION innodb_lock_wait_timeout = 3;
INSERT INTO t_order (id, user_id, amount) VALUES (15, 1, 99);
-- 插进去没有：RR 那组报 1205 之后这里会是 0，RC 那组是 1
SELECT ROW_COUNT() AS inserted, @@transaction_isolation AS isol;
