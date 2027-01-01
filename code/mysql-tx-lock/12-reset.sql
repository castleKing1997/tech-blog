-- 12 组收尾：删掉可能插进表尾的那一行，t_big 行数回到 20000
DELETE FROM t_big WHERE id >= 30000;
SELECT COUNT(*) AS rows_ FROM t_big;
