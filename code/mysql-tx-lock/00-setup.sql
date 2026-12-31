-- 00 建库建表：一张小账户表、一张小订单表、一张 2 万行的无索引表、一张带唯一索引的表
-- 用法：cmd /c "docker exec -i txlock-mysql mysql -uroot -ptxlock --table < 00-setup.sql"

CREATE DATABASE IF NOT EXISTS tx;
USE tx;

SELECT @@version             AS ver,
       @@innodb_page_size    AS page_size,
       @@transaction_isolation AS iso,
       @@innodb_lock_wait_timeout AS wait_timeout;

DROP TABLE IF EXISTS t_account;
CREATE TABLE t_account (
  id      INT PRIMARY KEY,
  owner   VARCHAR(16) NOT NULL,
  balance INT NOT NULL
) ENGINE=InnoDB;
INSERT INTO t_account VALUES (1,'A',1000),(2,'B',1000),(3,'C',1000);

-- 订单表：主键只有 5、10、30、40，(10,30) 之间没有任何行
DROP TABLE IF EXISTS t_order;
CREATE TABLE t_order (
  id      INT PRIMARY KEY,
  user_id INT NOT NULL,
  amount  INT NOT NULL
) ENGINE=InnoDB;
INSERT INTO t_order VALUES (5,1,10),(10,1,20),(30,2,30),(40,2,40);

-- 2 万行，k 上没有索引：k = id % 1000，所以 k = 500 命中 20 行
SET SESSION cte_max_recursion_depth = 100000;
DROP TABLE IF EXISTS t_big;
CREATE TABLE t_big (
  id  INT PRIMARY KEY,
  k   INT NOT NULL,
  pad VARCHAR(8) NOT NULL
) ENGINE=InnoDB;
INSERT INTO t_big (id, k, pad)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 20000
)
SELECT n, n % 1000, 'p' FROM seq;

-- 带唯一索引的表：code 上有 UNIQUE
DROP TABLE IF EXISTS t_uniq;
CREATE TABLE t_uniq (
  id   INT PRIMARY KEY,
  code VARCHAR(8) NOT NULL UNIQUE,
  v    INT NOT NULL
) ENGINE=InnoDB;
INSERT INTO t_uniq (id, code, v)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 100
)
SELECT n, CONCAT('c', LPAD(n, 3, '0')), 0 FROM seq;

SELECT (SELECT COUNT(*) FROM t_big)  AS big_rows,
       (SELECT COUNT(*) FROM t_big WHERE k = 500) AS big_hit_rows,
       (SELECT COUNT(*) FROM t_uniq) AS uniq_rows;

SHOW INDEX FROM t_big;
SHOW INDEX FROM t_uniq;
