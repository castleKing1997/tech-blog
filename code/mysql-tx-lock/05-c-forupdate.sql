-- 05-c 同一个连接上换成加锁读：要排队，等满 3 秒报 1205
-- 注意 --force：报错后脚本继续跑，后面的语句还能出结果
SET SESSION innodb_lock_wait_timeout = 3;
START TRANSACTION;
SELECT balance AS for_update_read FROM t_account WHERE id = 1 FOR UPDATE;
ROLLBACK;
