-- 05-b 另一个连接上的普通 SELECT：不加锁、走快照读，读到的是 1000
-- 用 NOW(6) 前后夹一下，把这条语句自己的耗时量出来
SET @t0 = NOW(6);
SELECT balance AS plain_read FROM t_account WHERE id = 1;
SELECT ROUND(TIMESTAMPDIFF(MICROSECOND, @t0, NOW(6)) / 1000, 3) AS ms_plain_read;
