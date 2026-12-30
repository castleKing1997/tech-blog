-- 04-estimate.sql  优化器估的行数，和它真读的行数
USE lab;

SELECT '--- C1 estimate says how many rows for city=bj ---' AS step;
EXPLAIN SELECT * FROM t_user WHERE city='bj';
EXPLAIN ANALYZE SELECT COUNT(*) FROM t_user WHERE city='bj';

SELECT '--- C2 give up: possible_keys has a value, key is NULL ---' AS step;
EXPLAIN SELECT * FROM t_user WHERE city='bj' AND age>20;

SELECT '--- C3 same WHERE, but count instead of select *, plan changes ---' AS step;
EXPLAIN SELECT COUNT(*) FROM t_user WHERE city='bj' AND age>20;
EXPLAIN ANALYZE SELECT COUNT(*) FROM t_user WHERE city='bj' AND age>20;

SELECT '--- C4 the give-up query actually reads every row ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT SUM(CHAR_LENGTH(name)) FROM t_user WHERE city='bj' AND age>20;
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');
