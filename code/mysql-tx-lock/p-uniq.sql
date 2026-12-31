-- 探针：t_uniq 上的锁（唯一二级索引等值，看看是几条）
SELECT INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_DATA
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_uniq'
ORDER BY INDEX_NAME, LOCK_DATA;
