-- 探针：t_account 上的锁（主键点查应该只剩很少几条）
SELECT INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS, COUNT(*) AS n
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_account'
GROUP BY INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS
ORDER BY n DESC;
SELECT INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_DATA
FROM performance_schema.data_locks WHERE OBJECT_NAME = 't_account';
