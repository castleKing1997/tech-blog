-- 12 组探针：锁条数 + 索引页数，按同一张表对起来
SELECT OBJECT_NAME AS t,
       COUNT(*) AS lock_structs,
       SUM(LOCK_DATA = 'supremum pseudo-record') AS supremum_locks,
       COUNT(DISTINCT LOCK_DATA) AS distinct_records
FROM performance_schema.data_locks
WHERE OBJECT_NAME IN ('t_big', 't_wide', 't_w400', 't_small', 't_tiny')
GROUP BY OBJECT_NAME;

SELECT TABLE_NAME AS t, PAGE_TYPE, COUNT(*) AS pages
FROM information_schema.INNODB_BUFFER_PAGE
WHERE TABLE_NAME REGEXP 't_big|t_wide|t_w400|t_small|t_tiny'
GROUP BY TABLE_NAME, PAGE_TYPE
ORDER BY TABLE_NAME;

SELECT trx_id AS trx, trx_rows_modified AS modified, trx_isolation_level AS iso
FROM information_schema.innodb_trx
ORDER BY trx_started DESC LIMIT 1;
