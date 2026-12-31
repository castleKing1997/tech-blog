-- 06-c 收尾：把插进去的 15、20、35 都删掉，恢复成 5/10/30/40
DELETE FROM t_order WHERE id IN (15, 20, 35);
SELECT id, user_id, amount FROM t_order ORDER BY id;
