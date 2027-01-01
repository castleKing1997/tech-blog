-- 12 组：把「多出来的 supremum 锁」按索引页数对齐
-- 建对照表：行数不同、行宽不同的四张表，看 supremum 锁条数跟谁走
DROP TABLE IF EXISTS t_wide;
DROP TABLE IF EXISTS t_w400;
DROP TABLE IF EXISTS t_small;
DROP TABLE IF EXISTS t_tiny;

CREATE TABLE t_wide (
  id  INT NOT NULL,
  k   INT NOT NULL,
  pad VARCHAR(200) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB;
INSERT INTO t_wide SELECT id, k, REPEAT('w', 200) FROM t_big;

CREATE TABLE t_w400 (
  id  INT NOT NULL,
  k   INT NOT NULL,
  pad VARCHAR(400) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB;
INSERT INTO t_w400 SELECT id, k, REPEAT('w', 400) FROM t_big;

CREATE TABLE t_small (
  id  INT NOT NULL,
  k   INT NOT NULL,
  pad VARCHAR(8) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB;
INSERT INTO t_small SELECT id, k, pad FROM t_big WHERE id <= 1000;

CREATE TABLE t_tiny (
  id  INT NOT NULL,
  k   INT NOT NULL,
  pad VARCHAR(8) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB;
INSERT INTO t_tiny SELECT id, k, pad FROM t_big WHERE id <= 100;

ANALYZE TABLE t_big, t_wide, t_w400, t_small, t_tiny;
SELECT 't_big'   AS t, COUNT(*) AS rows_ FROM t_big
UNION ALL SELECT 't_wide',  COUNT(*) FROM t_wide
UNION ALL SELECT 't_w400',  COUNT(*) FROM t_w400
UNION ALL SELECT 't_small', COUNT(*) FROM t_small
UNION ALL SELECT 't_tiny',  COUNT(*) FROM t_tiny;
