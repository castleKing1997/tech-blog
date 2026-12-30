-- 02-deep-page.sql  LIMIT 的偏移量到底白读了多少
USE lab;

SELECT '--- B1 only 10 rows ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT * FROM t_user ORDER BY id LIMIT 10;
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- B2 offset 1000000, still 10 rows ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT * FROM t_user ORDER BY id LIMIT 1000000,10;
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- B3 same offset, only the key ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT id FROM t_user ORDER BY id LIMIT 1000000,10;
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');

SELECT '--- B4 delayed join ---' AS step;
FLUSH STATUS;
EXPLAIN ANALYZE SELECT u.* FROM t_user u
  JOIN (SELECT id FROM t_user ORDER BY id LIMIT 1000000,10) x ON u.id = x.id;
SHOW SESSION STATUS WHERE Variable_name IN
  ('Handler_read_key','Handler_read_next','Handler_read_rnd','Handler_read_rnd_next');
