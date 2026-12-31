-- 06-d 往 (10, 30) 这段空档里再插一个 20：应该和 15 一样被挡住
SET SESSION innodb_lock_wait_timeout = 2;
INSERT INTO t_order (id, user_id, amount) VALUES (20, 1, 88);
SELECT ROW_COUNT() AS inserted;
