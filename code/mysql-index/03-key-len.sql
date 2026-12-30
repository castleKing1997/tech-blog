-- 03-key-len.sql  联合索引用到了第几列，全看 key_len
USE lab;
-- 67 = city(16*4+2=66) + age(1)，两列都定位
EXPLAIN SELECT * FROM t_user WHERE city='bj' AND age=25;
-- 66 = 只有 city，所以读 25 万行
EXPLAIN SELECT * FROM t_user WHERE city='bj';
-- ALL：跳过第一列，possible_keys 为空
EXPLAIN SELECT * FROM t_user WHERE age=25;
-- 131 + Using index condition：age 进了索引范围但只做过滤
EXPLAIN SELECT * FROM t_user WHERE name='u1234' AND age>30;
-- 130：同一个索引，没有范围条件
EXPLAIN SELECT * FROM t_user WHERE name='u1234';
-- 前缀匹配：range，130
EXPLAIN SELECT * FROM t_user WHERE name LIKE 'u1234%';
-- 前导通配符：ALL
EXPLAIN SELECT * FROM t_user WHERE name LIKE '%123';
