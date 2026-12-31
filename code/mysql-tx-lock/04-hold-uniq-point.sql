-- 04 唯一二级索引点查：WHERE code = 'c050' 走 UNIQUE(code)
START TRANSACTION;
UPDATE t_uniq SET v = v + 1 WHERE code = 'c050';
SELECT SLEEP(6);
ROLLBACK;
