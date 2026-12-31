-- 06-e 插一个 35：落在 (30, 40) 这段没被锁的空档里，应该直接成功
SET SESSION innodb_lock_wait_timeout = 2;
INSERT INTO t_order (id, user_id, amount) VALUES (35, 2, 77);
SELECT ROW_COUNT() AS inserted;
