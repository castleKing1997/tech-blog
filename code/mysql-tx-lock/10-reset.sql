-- 10 收尾：把账户余额改回 1000，方便整套实验重复跑
UPDATE t_account SET balance = 1000 WHERE id IN (1, 2, 3);
SELECT id, balance FROM t_account ORDER BY id;
