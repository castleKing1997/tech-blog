-- 00-setup.sql  造 200 万行，供后面四个脚本共用
-- 用法见同目录 README。MySQL 8.0 实测。
CREATE DATABASE IF NOT EXISTS lab DEFAULT CHARSET=utf8mb4;
USE lab;
DROP TABLE IF EXISTS t_user;
CREATE TABLE t_user(
  id INT UNSIGNED NOT NULL AUTO_INCREMENT,
  name VARCHAR(32) NOT NULL,
  age TINYINT UNSIGNED NOT NULL,
  city VARCHAR(16) NOT NULL,
  email VARCHAR(64) NOT NULL,
  created DATETIME NOT NULL,
  PRIMARY KEY(id),
  KEY idx_city_age(city, age),
  KEY idx_email(email),
  KEY idx_name_age(name, age),
  KEY idx_created(created)
) ENGINE=InnoDB;

SET SESSION sql_log_bin=0;
DROP PROCEDURE IF EXISTS fill;
DELIMITER $$
CREATE PROCEDURE fill(IN n INT)
BEGIN
  DECLARE i INT DEFAULT 0;
  SET autocommit = 0;
  WHILE i < n DO
    INSERT INTO t_user(name, age, city, email, created)
    SELECT CONCAT('u', seq), 18 + (seq % 40),
           ELT(1 + (seq % 8), 'bj','sh','gz','sz','hz','cd','wh','xa'),
           CONCAT('u', seq, '@x.com'), NOW()
    FROM (SELECT i*1000 + a.n + b.n*10 + c.n*100 AS seq
          FROM (SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) a,
               (SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) b,
               (SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) c) s;
    SET i = i + 1;
  END WHILE;
  COMMIT;
  SET autocommit = 1;
END$$
DELIMITER ;
CALL fill(2000);
DROP PROCEDURE fill;
ANALYZE TABLE t_user;

SELECT COUNT(*) AS total FROM t_user;

-- 索引页数。PRIMARY 的 size 减去 n_leaf_pages 就是非叶页数
SELECT index_name, stat_name, stat_value
FROM mysql.innodb_index_stats
WHERE database_name='lab' AND table_name='t_user'
  AND stat_name IN ('size','n_leaf_pages')
ORDER BY index_name, stat_name;
