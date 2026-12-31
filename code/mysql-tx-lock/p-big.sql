-- 探针：t_big 上的锁，按索引/锁类型/模式分组计数
SELECT INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS, COUNT(*) AS n
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_big'
GROUP BY INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS
ORDER BY n DESC;

SELECT COUNT(*) AS total_locks
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_big';

SELECT LOCK_MODE, LOCK_DATA
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_big' AND INDEX_NAME = 'PRIMARY' AND LOCK_TYPE = 'RECORD'
ORDER BY LOCK_DATA LIMIT 5;
