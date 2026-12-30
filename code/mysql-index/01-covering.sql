-- 01-covering.sql  同一批行、同一个索引，只差「要不要另一列」
-- FLUSH STATUS 把会话计数器清零，紧接着的 SHOW 就是这一句的读数
USE lab;

SELECT '--- A1 covering: sum(age), only index pages ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT SUM(age) FROM t_user WHERE city='bj';
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- A2 lookup: sum(char_length(name)), needs the row ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT SUM(CHAR_LENGTH(name)) FROM t_user WHERE city='bj';
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- A3 one row by primary key ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT * FROM t_user WHERE id=1234567;
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- A4 one row by secondary index, select * ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT * FROM t_user WHERE email='u1234567@x.com';
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- A5 one row by secondary index, only that column ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT email FROM t_user WHERE email='u1234567@x.com';
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');
