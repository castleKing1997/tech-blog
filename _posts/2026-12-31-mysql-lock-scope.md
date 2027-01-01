---
layout: default
title: 「同一条 UPDATE，一条留下 21 把锁，一条留下 20039 把锁：锁是加在索引条目上的」
description: 一张 2 万行的表，k 列没有索引，UPDATE 命中 20 行。RR 下这 6 秒里 performance_schema.data_locks 有 20039 条，切到 RC 只剩 21 条；另一张 4 行的表上，一个不存在的 id=15 被挡住 3.14 秒。这篇用 data_locks、innodb_trx 和死锁日志，把「锁按什么铺开」量出来；末尾补一组：多出来的 38 条锁等于聚簇索引的叶子页数，行宽从 8 拉到 400 就变成 572 条。
date: 2026-12-31 13:20:00 +0800
tags: [mysql, innodb, transaction, lock, sql]
---

你觉得「锁一行就锁一行」这句话，能解释下面两个读数吗。

一张 2 万行的表，`k` 列上没有索引，`UPDATE t_big SET pad = 'x' WHERE k = 500` 命中 20 行。默认的 RR 下，这 6 秒里 `performance_schema.data_locks` 里数出 20039 条锁；把同一个会话切成 RC，同一句 UPDATE 只剩 21 条。

另一张只有 4 行的订单表，主键是 5、10、30、40。一个事务执行 `SELECT * FROM t_order WHERE id BETWEEN 10 AND 20 FOR UPDATE`，另一个连接想插一行 id=15 —— 这一行根本不存在，却被挡住 3.14 秒，报 1205。把持锁的那个会话换成 RC，同样的插入 135 毫秒就进去了。

**两个读数指向同一件事：锁不是按你的 WHERE 匹配结果铺开的，是按索引条目铺开的。**

这篇就把「铺开」这件事量出来。全部读数来自本机同一个 Docker 里的 MySQL 8.0.46、页大小 16384、默认隔离级别 REPEATABLE-READ，2 万行表是我自己造的。

## 一、先把三条同类现象摆出来

还是这张 2 万行的表，把 WHERE 换个写法，锁的条数立刻换量级：

- `WHERE id = 2`（主键等值）：1 条记录锁。
- `WHERE code = 'c050'`（唯一二级索引等值）：2 条记录锁。
- `WHERE id BETWEEN 10 AND 20 FOR UPDATE`（范围，表里 4 行）：2 条锁，其中一条锁的是空档。

再叠上隔离级别，同一个无索引 UPDATE 是 20039 条对 21 条；同样的范围查，RR 会挡住别人插入，RC 不会。

三次都是「你以为锁 1 行，实际锁了 N 条索引条目」的不同变体。差别只在索引长什么样、隔离级别是哪一档。

## 二、三句话框架

第一句：**锁加在索引条目上，不加在匹配结果上。** 扫描走过多少个索引条目，就要在多少个条目上留下锁记录。

第二句：**加什么模式，由「隔离级别 + 索引是否唯一」决定。** RR 默认给每个条目一把 next-key 锁（记录本身 + 它前面的空档），RC 只锁记录；等值命中唯一索引时，InnoDB 知道最多一行，退化成记录锁。

第三句：**锁只挡写和加锁读，不挡普通 SELECT。** 普通 SELECT 走 MVCC 的旧版本，不加锁；`FOR UPDATE`、`UPDATE`、`DELETE` 这种当前读才去排队。

下面按这三点，一步一步把读数跑出来。

## 三、把锁变成能数的东西

锁这件事麻烦在于肉眼看不见。MySQL 8.0 给了两张表：`performance_schema.data_locks` 记锁本身，`information_schema.innodb_trx` 记事务。锁有几条、是 GRANTED 还是 WAITING、锁在哪个索引的哪个值上，`data_locks` 都写着。

老办法是 `SHOW ENGINE INNODB STATUS` 里翻 `TRANSACTIONS` 那一段，一屏几十行文本，还得自己数。`data_locks` 是把同一批信息摊成表：一行一条锁记录，能 `GROUP BY`、能 `COUNT(*)`，所以这篇的锁条数都是数出来的，不是估的。

先造两张表。`t_big` 2 万行，`k = id % 1000`，所以 `k = 500` 命中 20 行（500、1500……19500），`k` 上没有索引，只有主键：

```sql
SET SESSION cte_max_recursion_depth = 100000;
CREATE TABLE t_big (
  id  INT PRIMARY KEY,
  k   INT NOT NULL,
  pad VARCHAR(8) NOT NULL
) ENGINE=InnoDB;
INSERT INTO t_big (id, k, pad)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 20000)
SELECT n, n % 1000, 'p' FROM seq;
```

跑完确认一下：`big_rows = 20000`，`big_hit_rows = 20`。另一个 `t_order` 只有 5、10、30、40 四行，`(10, 30)` 之间没有任何行，专门留给后面演空档。

数锁的查询长这样，按索引、锁类型、锁模式分组：

```sql
SELECT INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS, COUNT(*) AS n
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_big'
GROUP BY INDEX_NAME, LOCK_TYPE, LOCK_MODE, LOCK_STATUS
ORDER BY n DESC;
```

注意 `LOCK_TYPE = 'TABLE'` 那条是表级意向锁，每个改表的事务都会有一条 IX，它不是行锁。数「锁了几行」的时候要把它摘出去，不然永远多 1。

## 四、一条改 20 行的 UPDATE，为什么留下两万条锁

持锁会话很简单：开事务、改、睡 6 秒、回滚。睡的那 6 秒里，另一条连接去数锁。

```sql
START TRANSACTION;
UPDATE t_big SET pad = 'x' WHERE k = 500;
SELECT SLEEP(6);
ROLLBACK;
```

RR 下数出来的原始结果：

```text
+------------+-----------+-----------+-------------+-------+
| INDEX_NAME | LOCK_TYPE | LOCK_MODE | LOCK_STATUS | n     |
+------------+-----------+-----------+-------------+-------+
| PRIMARY    | RECORD    | X         | GRANTED     | 20038 |
| NULL       | TABLE     | IX        | GRANTED     |     1 |
+------------+-----------+-----------+-------------+-------+

total_locks = 20039
```

同一个事务在 `innodb_trx` 里是 `trx_state = RUNNING`、`trx_rows_modified = 20`。改了 20 行，留了 20038 条记录锁。

多出来的那些锁在哪里，再切一刀看 `LOCK_DATA`：20000 个主键值上各一条，剩下 38 条全部挂在 `supremum pseudo-record`（索引末尾的伪记录）上。**这 38 条当天没追成因，只当作「整张表的条目都被扫过」的证据。原因后来补上了，在下一节。**

换成 RC，同一句 UPDATE：

```sql
SET SESSION transaction_isolation = 'READ-COMMITTED';
START TRANSACTION;
UPDATE t_big SET pad = 'x' WHERE k = 500;
SELECT SLEEP(6);
ROLLBACK;
```

```text
+------------+-----------+---------------+-------------+----+
| INDEX_NAME | LOCK_TYPE | LOCK_MODE     | LOCK_STATUS | n  |
+------------+-----------+---------------+-------------+----+
| PRIMARY    | RECORD    | X,REC_NOT_GAP | GRANTED     | 20 |
| NULL       | TABLE     | IX            | GRANTED     |  1 |
+------------+-----------+---------------+-------------+----+
```

21 条。锁模式也变了：RR 是 `X`（next-key，记录带前面的空档），RC 是 `X,REC_NOT_GAP`（只要记录本身，不要空档）。而且 RC 下不匹配的行锁拿了又放掉，最后只剩命中的 20 行留着锁。

这是今天最值钱的一组对照。**同一句 SQL、同一张表、同样 20 行结果，RR 留下 20039 条锁，RC 留下 21 条。差的不是行数，是「扫过的条目」和「要不要连空档一起锁」。**

<figure>
<svg viewBox="0 0 900 470" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="同一条无索引 UPDATE 在 RR 与 RC 下的锁范围对比">
  <style>
    .t{font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
    .h{font-size:17px;font-weight:600;fill:#1a1a1a}
    .s{font-size:13px;fill:#4a4a4a}
    .n{font-size:12px;fill:#6b6b6b}
    .b{fill:#f5f2ea;stroke:#c9c4b6}
    .b2{fill:#fdf3f2;stroke:#b3261e}
    .g{fill:#eef6f0;stroke:#1d6f42}
  </style>
  <text class="t h" x="30" y="34">一条 UPDATE：WHERE k = 500，命中 20 行</text>
  <text class="t n" x="30" y="58">表 20000 行，k 上没有索引，所以只能顺着主键从头扫到尾</text>

  <text class="t s" x="30" y="104">RC：只留命中行的记录锁　21 条（含 1 条表级 IX）</text>
  <g>
    <rect class="b" x="30" y="118" width="52" height="26"/>
    <rect class="b" x="90" y="118" width="52" height="26"/>
    <rect class="b" x="150" y="118" width="52" height="26"/>
    <rect class="b2" x="210" y="118" width="52" height="26"/>
    <rect class="b" x="270" y="118" width="52" height="26"/>
    <rect class="b" x="330" y="118" width="52" height="26"/>
    <rect class="b" x="390" y="118" width="52" height="26"/>
    <text class="t n" x="450" y="135">……2 万个条目，20 个命中</text>
  </g>
  <text class="t n" x="212" y="162">X,REC_NOT_GAP</text>

  <text class="t s" x="30" y="212">RR：扫过的每个条目都留下一把 next-key 锁　20039 条</text>
  <g>
    <rect class="b2" x="30" y="226" width="52" height="26"/>
    <rect class="b2" x="90" y="226" width="52" height="26"/>
    <rect class="b2" x="150" y="226" width="52" height="26"/>
    <rect class="b2" x="210" y="226" width="52" height="26"/>
    <rect class="b2" x="270" y="226" width="52" height="26"/>
    <rect class="b2" x="330" y="226" width="52" height="26"/>
    <rect class="b2" x="390" y="226" width="52" height="26"/>
    <text class="t n" x="450" y="243">……每一格都红</text>
  </g>
  <text class="t n" x="30" y="272">LOCK_MODE = X（记录 + 前面的空档），行数只改了 20 行</text>

  <line x1="30" y1="300" x2="870" y2="300" stroke="#d8d5cc"/>
  <text class="t s" x="30" y="330">数锁的查询，两条连接各跑一次：</text>
  <text class="t n" x="30" y="356">SELECT INDEX_NAME, LOCK_MODE, COUNT(*) FROM performance_schema.data_locks</text>
  <text class="t n" x="30" y="378"> WHERE OBJECT_NAME = 't_big' GROUP BY 1,2;</text>
  <g>
    <rect class="g" x="30" y="398" width="240" height="46"/>
    <text class="t s" x="46" y="419">RR：20038 + 1 条 IX = 20039</text>
    <text class="t n" x="46" y="437">trx_rows_modified 只写了 20</text>
    <rect class="g" x="290" y="398" width="240" height="46"/>
    <text class="t s" x="306" y="419">RC：20 + 1 条 IX = 21</text>
    <text class="t n" x="306" y="437">不匹配行的锁拿了就放</text>
  </g>
</svg>
</figure>

## 五、那 38 条不是 bug，是叶子页数

这一节是 2027-01-01 补的：上一篇在这里留了「38 条没追成因」，今天把它追完，全部读数重跑了一遍。

先排除最省事的解释：这 38 条不是同一条记录被数了 38 遍。把「锁条数」和「锁结构数」一起数：

```sql
SELECT OBJECT_NAME AS t,
       COUNT(*) AS lock_structs,
       SUM(LOCK_DATA = 'supremum pseudo-record') AS supremum_locks,
       COUNT(DISTINCT LOCK_DATA) AS distinct_records
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 't_big'
GROUP BY OBJECT_NAME;
```

```text
+-------+-------------+----------------+------------------+
| t     | lock_structs| supremum_locks | distinct_records |
+-------+-------------+----------------+------------------+
| t_big | 20039       | 38             | 20001            |
+-------+-------------+----------------+------------------+
```

20039 条锁对应 20039 条不同的行（`COUNT(DISTINCT LOCK_DATA)` 是 20001，因为 38 条共享同一个 `supremum pseudo-record` 的值），而且全挂在同一个事务、同一个线程上。**38 个独立的锁结构压在同一条伪记录上，说明扫描过程中它被反复锁了 38 次，不是计数出了问题。**

接着排除「跟改了多少行有关」。把 WHERE 换成 `1 = 1`，同一张表、2 万行全改：

```text
WHERE k = 500 ：20039 条，supremum 38 条
WHERE 1 = 1   ：20039 条，supremum 38 条
```

改 20 行和改 20000 行，锁条数一模一样。所以这批锁不是跟着「改了多少」走的。

那就只剩表结构这一维。把同一批数据抄成行宽不同的表，同一条无索引 UPDATE 各跑一遍：

| 表 | 行数 | pad 长度 | 索引页数 | supremum 锁 | 总锁数 |
|---|---|---|---|---|---|
| t_tiny | 100 | 8 | 1 | 1 | 102 |
| t_small | 1000 | 8 | 4 | 3 | 1004 |
| t_big | 20000 | 8 | 39 | 38 | 20039 |
| t_wide | 20000 | 200 | 305 | 304 | 20305 |
| t_w400 | 20000 | 400 | 573 | 572 | 20573 |

索引页数是从缓冲池里数出来的：

```sql
SELECT TABLE_NAME AS t, PAGE_TYPE, COUNT(*) AS pages
FROM information_schema.INNODB_BUFFER_PAGE
WHERE TABLE_NAME REGEXP 't_big|t_wide|t_w400|t_small|t_tiny'
GROUP BY TABLE_NAME, PAGE_TYPE;
```

**五张表，supremum 锁条数都等于索引页数减一：39→38、305→304、573→572、4→3；只有一页的小表不减，1→1。**

说白了，RR 拿的是 next-key 锁，锁记录本身加它前面的空档。扫到一页最后一条记录时，它的「下一条」已经不在这一页上了，那格就是页尾的 supremum，于是每跨过一个叶子页，就多锁一把 supremum。行越宽，一页装得越少，页数越多，这把锁越多：同样 2 万行，pad 8 是 38 把，pad 200 是 304 把，pad 400 是 572 把。

顺带说一句，「减一」那一步是按五张表一致的表现推的：`INNODB_BUFFER_PAGE` 只按 `INDEX` 类型计页，不区分叶子页和非叶层，我没有把非叶页数单独数出来，所以只写「页数减一」，不写「非叶层正好一页」。

<figure>
<svg viewBox="0 0 900 430" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="五张表的索引页数与 supremum 锁条数对比">
  <style>
    .t{font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
    .h{font-size:17px;font-weight:600;fill:#1a1a1a}
    .s{font-size:13px;fill:#4a4a4a}
    .n{font-size:12px;fill:#6b6b6b}
    .pg{fill:#e8e3d6;stroke:#b9b3a3}
    .sp{fill:#fdf3f2;stroke:#b3261e}
  </style>
  <text class="t h" x="30" y="34">supremum 锁条数 = 索引页数 − 1</text>
  <text class="t s" x="30" y="58">同一条无索引 UPDATE，行数一样也能差出十几倍的锁</text>

  <text class="t n" x="210" y="92">灰：索引页数　　红：挂 supremum 的锁条数</text>

  <text class="t s" x="30" y="122">t_tiny　100 行</text>
  <rect class="pg" x="210" y="106" width="3" height="20"/>
  <rect class="sp" x="210" y="128" width="3" height="20"/>
  <text class="t n" x="221" y="121">1 页</text>
  <text class="t n" x="221" y="143">1 条</text>

  <text class="t s" x="30" y="186">t_small　1000 行</text>
  <rect class="pg" x="210" y="170" width="4" height="20"/>
  <rect class="sp" x="210" y="192" width="3" height="20"/>
  <text class="t n" x="222" y="185">4 页</text>
  <text class="t n" x="221" y="207">3 条</text>

  <text class="t s" x="30" y="250">t_big　20000 行</text>
  <rect class="pg" x="210" y="234" width="35" height="20"/>
  <rect class="sp" x="210" y="256" width="34" height="20"/>
  <text class="t n" x="253" y="249">39 页</text>
  <text class="t n" x="252" y="271">38 条</text>

  <text class="t s" x="30" y="314">t_wide　20000 行</text>
  <rect class="pg" x="210" y="298" width="277" height="20"/>
  <rect class="sp" x="210" y="320" width="276" height="20"/>
  <text class="t n" x="495" y="313">305 页</text>
  <text class="t n" x="494" y="335">304 条</text>

  <text class="t s" x="30" y="378">t_w400　20000 行</text>
  <rect class="pg" x="210" y="362" width="520" height="20"/>
  <rect class="sp" x="210" y="384" width="519" height="20"/>
  <text class="t n" x="738" y="377">573 页</text>
  <text class="t n" x="737" y="399">572 条</text>
</svg>
</figure>

两个后果值得记。

第一，一行都没命中，也照样锁。`t_tiny` 只有 100 行，`WHERE k = 500` 一行都不匹配，`trx_rows_modified` 是 0，`data_locks` 里却有 102 条：100 个主键各一条，加 1 条 supremum，加 1 条表级 IX。

第二，表尾插入照样被挡。持锁方在 RR 下扫 `t_big`（只改 20 行），另开一条连接插 `id = 30000`，这一行与 `k = 500` 毫无关系：

```text
ERROR 1205 (HY000) at line 5: Lock wait timeout exceeded; try restarting transaction
+-----------+----------+
| ms_waited | inserted |
+-----------+----------+
|    2000.8 |       -1 |
+-----------+----------+
```

外部计时 2110.6 ms，超时设的是 2 秒。同一条语句把持锁会话换成 RC：21 条锁、supremum 0 条，一条都不剩。

所以上一篇那 20039 的正确读法是三段相加：**2 万个扫过的记录锁，加 38 个页尾间隙锁，加 1 个表级 IX。**

## 六、换成点查：1 条和 2 条

锁的大小跟着索引走，最能说明问题的是两种「都只命中一行」的写法。

主键等值，`WHERE id = 2`：

```text
+------------+-----------+---------------+-------------+
| INDEX_NAME | LOCK_TYPE | LOCK_MODE     | LOCK_DATA   |
+------------+-----------+---------------+-------------+
| NULL       | TABLE     | IX            | NULL        |
| PRIMARY    | RECORD    | X,REC_NOT_GAP | 2           |
+------------+-----------+---------------+-------------+
```

1 条记录锁，锁在 `2` 上。注意这里 RR 下也是 `X,REC_NOT_GAP`，不带空档 —— 等值命中唯一索引，InnoDB 知道不会再有第二行。

唯一二级索引等值，`WHERE code = 'c050'`：

```text
+------------+-----------+---------------+------------+
| INDEX_NAME | LOCK_TYPE | LOCK_MODE     | LOCK_DATA  |
+------------+-----------+---------------+------------+
| NULL       | TABLE     | IX            | NULL       |
| code       | RECORD    | X,REC_NOT_GAP | 'c050', 50 |
| PRIMARY    | RECORD    | X,REC_NOT_GAP | 50         |
+------------+-----------+---------------+------------+
```

2 条。一条锁在 `code` 索引的 `'c050', 50` 上（二级索引叶子存的是索引列 + 主键），一条锁在聚簇索引的 `50` 上。

**这就是「锁加在索引条目上」的最直接证据：同一条 UPDATE，命中的都是一行，走主键 1 条锁，走二级唯一索引 2 条锁 —— 因为要动两个索引里的条目。**

## 七、范围查的空档：挡住一个根本不存在的 15

`t_order` 只有 4 行，主键 5、10、30、40。持锁方 RR 下执行：

```sql
START TRANSACTION;
SELECT * FROM t_order WHERE id BETWEEN 10 AND 20 FOR UPDATE;
SELECT SLEEP(8);
ROLLBACK;
```

这 8 秒里 `data_locks` 里关于 `t_order` 的全部内容，原样贴：

```text
+------+------------+-----------+---------------+-------------+-----------+
| trx  | INDEX_NAME | LOCK_TYPE | LOCK_MODE     | LOCK_STATUS | LOCK_DATA |
+------+------------+-----------+---------------+-------------+-----------+
| 2683 | NULL       | TABLE     | IX            | GRANTED     | NULL      |
| 2683 | PRIMARY    | RECORD    | X,REC_NOT_GAP | GRANTED     | 10        |
| 2683 | PRIMARY    | RECORD    | X,GAP         | GRANTED     | 30        |
+------+------------+-----------+---------------+-------------+-----------+
```

只有 2 条记录锁，但模式不是一回事：`10` 上那条是 `X,REC_NOT_GAP`，只锁这行记录；`30` 上那条是 `X,GAP`，锁的是 30 **前面**那段空档，也就是 (10, 30)。

问题来了：15 这一行根本不存在，凭什么被挡住。因为插 15 要拿的插入意向锁，正好落在 (10, 30) 这段空档里，而这段空档已经被 `X,GAP` 攥住了。

```sql
SET SESSION innodb_lock_wait_timeout = 3;
INSERT INTO t_order (id, user_id, amount) VALUES (15, 1, 99);
```

```text
ERROR 1205 (HY000) at line 5: Lock wait timeout exceeded; try restarting transaction
```

外部计时 3140.5 ms —— 就是 3 秒超时加上一次连接的启动开销。`ROW_COUNT()` 是 -1，没插进去。

把持锁的那个会话换成 RC，同一个范围查：

```text
+------+------------+-----------+---------------+-------------+-----------+
| trx  | INDEX_NAME | LOCK_TYPE | LOCK_MODE     | LOCK_STATUS | LOCK_DATA |
+------+------------+-----------+---------------+-------------+-----------+
| 2685 | NULL       | TABLE     | IX            | GRANTED     | NULL      |
| 2685 | PRIMARY    | RECORD    | X,REC_NOT_GAP | GRANTED     | 10        |
+------+------------+-----------+---------------+-------------+-----------+
```

`30` 上那条 `X,GAP` 没了。插入方我故意没改隔离级别，还是默认 RR：

```text
---- [timed] 06-b-insert.sql : 135.3 ms
+----------+-----------------+
| inserted | isol            |
+----------+-----------------+
|        1 | REPEATABLE-READ |
+----------+-----------------+
```

135 毫秒进去，`inserted = 1`。

**挡住你的是持锁方的隔离级别，不是你的。** 这一点很容易搞反：很多人只把自己的会话调成 RC，发现还是插不进去，因为空档锁在对面手里。

空档到哪儿结束，也能测。还是持锁方 RR 锁着 (10, 30) 的时候，换两个不同的值往里插：

```text
--- 插 20（还在 (10, 30) 里）---
ERROR 1205 (HY000) at line 3: Lock wait timeout exceeded; try restarting transaction
+----------+
| inserted |
+----------+
|       -1 |
+----------+
wall = 2151.5 ms
--- 插 35（落在 (30, 40) 这段没被锁的空档）---
+----------+
| inserted |
+----------+
|        1 |
+----------+
wall = 145.4 ms
```

插 20 等到 2 秒超时报 1205，插 35 用 145.4 毫秒就进去了。**锁住的是 (10, 30) 这一段，不是「10 以后全锁死」；换句话说，`X,GAP` 那条锁记录的 `LOCK_DATA = 30` 是这段空档的右边界，不是「30 及以后」。**

<figure>
<svg viewBox="0 0 900 420" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="范围查在 RR 下锁住 10 到 30 之间的空档，插入 15 被挡；RC 下空档不锁">
  <style>
    .t2{font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
    .h2{font-size:17px;font-weight:600;fill:#1a1a1a}
    .s2{font-size:13px;fill:#4a4a4a}
    .n2{font-size:12px;fill:#6b6b6b}
    .rec{fill:#f5f2ea;stroke:#c9c4b6}
    .gap{fill:#fdf3f2;stroke:#b3261e;stroke-dasharray:5 4}
    .ok{fill:#eef6f0;stroke:#1d6f42}
  </style>
  <text class="t2 h2" x="30" y="32">t_order：主键 5、10、30、40，(10, 30) 之间没有行</text>

  <text class="t2 s2" x="30" y="76">持锁方 RR：SELECT * WHERE id BETWEEN 10 AND 20 FOR UPDATE</text>
  <g>
    <rect class="rec" x="30" y="92" width="80" height="34"/>
    <text class="t2 s2" x="62" y="115">5</text>
    <rect class="rec" x="120" y="92" width="80" height="34"/>
    <text class="t2 s2" x="150" y="115">10</text>
    <rect class="gap" x="210" y="92" width="200" height="34"/>
    <text class="t2 n2" x="272" y="115">空档 (10, 30)</text>
    <rect class="rec" x="420" y="92" width="80" height="34"/>
    <text class="t2 s2" x="450" y="115">30</text>
    <rect class="rec" x="510" y="92" width="80" height="34"/>
    <text class="t2 s2" x="540" y="115">40</text>
  </g>
  <text class="t2 n2" x="120" y="146">X,REC_NOT_GAP 只锁这行</text>
  <text class="t2 n2" x="316" y="146">X,GAP 记在 30 上（右边界）</text>
  <text class="t2 n2" x="610" y="106">插入 15 落在空档里</text>
  <text class="t2 n2" x="610" y="124">等 3.14 秒，报 1205</text>

  <text class="t2 s2" x="30" y="206">持锁方 RC：同一句 FOR UPDATE</text>
  <g>
    <rect class="rec" x="30" y="222" width="80" height="34"/>
    <text class="t2 s2" x="62" y="245">5</text>
    <rect class="rec" x="120" y="222" width="80" height="34"/>
    <text class="t2 s2" x="150" y="245">10</text>
    <rect class="ok" x="210" y="222" width="200" height="34"/>
    <text class="t2 n2" x="240" y="244">空档不锁，随便插</text>
    <rect class="rec" x="420" y="222" width="80" height="34"/>
    <text class="t2 s2" x="450" y="245">30</text>
    <rect class="rec" x="510" y="222" width="80" height="34"/>
    <text class="t2 s2" x="540" y="245">40</text>
  </g>
  <text class="t2 n2" x="610" y="245">插入 15 → 135 毫秒成功</text>

  <line x1="30" y1="292" x2="870" y2="292" stroke="#d8d5cc"/>
  <text class="t2 s2" x="30" y="322">两组的记录锁条数：RR 是 2 条（10 上一条、30 上一条 gap），RC 是 1 条（只有 10）</text>
  <text class="t2 n2" x="30" y="346">插入方两次都是默认 RR，没改过 —— 决定能不能插进去的是持锁方</text>
  <text class="t2 n2" x="30" y="368">读数来自 code/mysql-tx-lock/06-hold-gap-rr.sql、06-hold-gap-rc.sql、06-b-insert.sql</text>
</svg>
</figure>

## 八、锁挡写，不挡普通 SELECT

同一行上，一个事务改了不提交，另一个连接做两件事：

```text
---- [plain] 普通 SELECT 读到什么、花多久 ----
+------------+
| plain_read |
+------------+
|       1000 |
+------------+
+---------------+
| ms_plain_read |
+---------------+
|         0.428 |
+---------------+
```

对面已经把余额改成 900 了，普通 SELECT 还是 1000，0.428 毫秒返回，一点都不等。

同一个连接换成加锁读：

```text
ERROR 1205 (HY000) at line 5: Lock wait timeout exceeded; try restarting transaction
---- [timed] 05-c-forupdate.sql : 3141.2 ms
```

等满 3 秒，报 1205。

**锁挡的是「当前读」：`FOR UPDATE`、`UPDATE`、`DELETE` 都要摸最新版本，所以必须排队；普通 SELECT 走 MVCC，读自己那个 Read View 里的旧版本，根本不碰锁。**

顺带说一句，这也是为什么「加锁读」能读到别人刚提交的值，而普通 SELECT 读到的是自己事务开始时的样子。

## 九、谁在等谁：两张表拼起来看

线上卡住的时候，你要回答的不是「有没有锁」，是「谁攥着、谁在等、等的是哪一行」。

一个事务改 id=1 后睡 8 秒，另一个连接 1.2 秒后去改同一行，超时设 5 秒。中间拍一张快照：

```text
+--------+-----------+-------------------+-------+---------------------------------------------------------+
| trx_id | trx_state | trx_rows_modified | age_s | trx_query                                               |
+--------+-----------+-------------------+-------+---------------------------------------------------------+
|   2693 | RUNNING   |                 1 |     2 | SELECT SLEEP(8)                                         |
|   2694 | LOCK WAIT |                 0 |     1 | UPDATE t_account SET balance = balance + 1 WHERE id = 1  |
+--------+-----------+-------------------+-------+---------------------------------------------------------+
```

`trx_state` 一个 RUNNING、一个 LOCK WAIT，`trx_query` 直接把卡的 SQL 摊开。再看 `data_locks`：

```text
+------+------------+-----------+---------------+-------------+-----------+
| trx  | INDEX_NAME | LOCK_TYPE | LOCK_MODE     | LOCK_STATUS | LOCK_DATA |
+------+------------+-----------+---------------+-------------+-----------+
| 2693 | NULL       | TABLE     | IX            | GRANTED     | NULL      |
| 2694 | NULL       | TABLE     | IX            | GRANTED     | NULL      |
| 2693 | PRIMARY    | RECORD    | X,REC_NOT_GAP | GRANTED     | 1         |
| 2694 | PRIMARY    | RECORD    | X,REC_NOT_GAP | WAITING     | 1         |
+------+------------+-----------+---------------+-------------+-----------+
```

同一个 `LOCK_DATA = 1`，2693 那条是 `GRANTED`，2694 那条是 `WAITING`。

**等锁的那一方也占着一条锁记录，状态是 WAITING。** 数锁的时候要意识到这点：`data_locks` 的行数里，既有已经拿到的，也有还没拿到的。

等待方最后的读数：

```text
ERROR 1205 (HY000) at line 5: Lock wait timeout exceeded; try restarting transaction
+-----------+
| ms_waited |
+-----------+
|    5001.2 |
+-----------+
```

设 5 秒，等 5001.2 毫秒，一分不多一分不少。

排查的时候有个顺序，今天这张快照三步都能对上：先在 `innodb_trx` 里找 `trx_state = LOCK WAIT` 的那行，拿到它卡的 SQL；再拿这个 `trx_id` 去 `data_locks` 里找 `LOCK_STATUS = WAITING` 那条，看它等的 `LOCK_DATA` 是哪个值；最后拿这个值回头看持有方，为什么攥着不提交。

2694 在等，等的值是 1；攥着 1 的是 2693，它的 `trx_query` 是 `SELECT SLEEP(8)`，`age_s` 才 2 秒。三步走完，卡在哪一行、被谁卡的、卡了多久，都是现成的。

## 十、死锁：0.47 秒成环，没等超时

两个事务反着改两行，环就闭合。A 先改 id=1、睡 1 秒、再改 id=2；B 隔 350 毫秒动手，先改 id=2、再改 id=1。

B 的脚本从头到尾 470.1 毫秒（外部计时 614.9 毫秒），它提交成功了。A 的第二句被回滚：

```text
ERROR 1213 (40001) at line 5: Deadlock found when trying to get lock; try restarting transaction
```

`SHOW ENGINE INNODB STATUS` 里那一段，关键行原样贴：

```text
LATEST DETECTED DEADLOCK
------------------------
*** (1) TRANSACTION:
TRANSACTION 2697, ACTIVE 1 sec starting index read
LOCK WAIT 3 lock struct(s), heap size 1128, 2 row lock(s), undo log entries 1
UPDATE t_account SET balance = balance + 1 WHERE id = 1

*** (1) HOLDS THE LOCK(S):
... trx id 2697 lock_mode X locks rec but not gap
*** (1) WAITING FOR THIS LOCK TO BE GRANTED:
... trx id 2697 lock_mode X locks rec but not gap waiting

*** (2) TRANSACTION:
TRANSACTION 2696, ACTIVE 1 sec starting index read
LOCK WAIT 3 lock struct(s), heap size 1128, 2 row lock(s), undo log entries 1
UPDATE t_account SET balance = balance + 1 WHERE id = 2

*** (2) HOLDS THE LOCK(S):
... trx id 2696 lock_mode X locks rec but not gap
*** (2) WAITING FOR THIS LOCK TO BE GRANTED:
... trx id 2696 lock_mode X locks rec but not gap waiting

*** WE ROLL BACK TRANSACTION (2)
```

`WE ROLL BACK TRANSACTION (2)` 就是 2696，也就是先动手的 A。B 那边设的 `innodb_lock_wait_timeout` 是 10 秒，一次都没用上 —— 环一闭合，InnoDB 直接挑一个牺牲者回滚，不等超时。

**等锁和死锁是两回事：等锁是排队，等到超时；死锁是环，环一闭合就有人被砍。日志里 `(1)`、`(2)` 的顺序按发现顺序编，不是按谁先开始。**

## 十一、一条时间线：从一条 UPDATE 到一组锁读数

把今天这套实验按时间排一下，你要复现就照着走：

1. t=0：`00-setup.sql` 造 2 万行 `t_big`、4 行 `t_order`、100 行 `t_uniq`，记下版本 8.0.46、页 16384、默认 RR。
2. t+1：持锁方 RR 跑 `01-hold-noidx-rr.sql`（改 20 行，睡 6 秒），1.2 秒后数锁 —— 20038 条记录锁，`trx_rows_modified = 20`。
3. t+8：持锁方换 RC，跑 `02-hold-noidx-rc.sql`，再数 —— 20 条 `X,REC_NOT_GAP`，共 21 条。
4. t+15：主键点查 `03-hold-pk-point.sql`，1 条；唯一索引点查 `04-hold-uniq-point.sql`，2 条。
5. t+22：`05-hold-account.sql` 改余额不提交，另一连接普通 SELECT 0.428 ms 读到 1000，`FOR UPDATE` 3.14 秒报 1205。
6. t+30：`06-hold-gap-rr.sql` 锁住 (10, 30)，插 15 被挡 3.14 秒；持锁方换 RC 后，同样的插入 135 毫秒成功。
7. t+46：`05-hold-account.sql` + `11-blocker.sql`，`innodb_trx` 拍到 RUNNING 与 LOCK WAIT 两行，`data_locks` 拍到 GRANTED 与 WAITING 各一条，等待方 5001.2 毫秒超时。
8. t+60：交叉更新，470.1 毫秒内成环，A 报 1213，日志落在 `WE ROLL BACK TRANSACTION (2)`。
9. t+70：`10-reset.sql` 复位，整套可以重跑。
10. 次日补跑：`run-pages.ps1` 只跑页数那一组 —— 造 5 张行数/行宽不同的表，各持锁 9 秒、2.5 秒后打探针，最后用 1205 验一次表尾插入；`12-reset.sql` 收尾，`t_big` 回到 20000 行。

全部脚本在 `code/mysql-tx-lock/`，`run-all.ps1` 一条命令跑完，日志一次成型。想自己推演「不同 WHERE 会留多少锁」，可以玩这个[锁范围账本]({{ '/demo/mysql-lock/' | relative_url }})。

## 三句话收尾

第一句：**锁的条数由扫过多少个索引条目决定，不由命中多少行决定。** 20 行的结果、2 万行的表、没有索引，就是 20039 条锁。

第二句：**锁的模式由隔离级别和索引唯一性决定。** RR 默认连空档一起锁，RC 只锁记录，等值命中唯一索引退化成记录锁 —— 所以范围查在 RR 下能挡住一个不存在的 15。

第三句：**锁挡写，不挡普通 SELECT。** 普通 SELECT 读 MVCC 的旧版本，0.428 毫秒就返回；`FOR UPDATE` 和 `UPDATE` 才去排队，排不上就 1205，成环就 1213。

## 配套代码

- `00-setup.sql`：造 `t_big`（20000 行）、`t_order`（4 行）、`t_uniq`（100 行），打印版本与隔离级别。
- `01-hold-noidx-rr.sql` / `02-hold-noidx-rc.sql`：同一条无索引 UPDATE，RR 与 RC 各一遍。
- `03-hold-pk-point.sql` / `04-hold-uniq-point.sql`：主键点查与唯一索引点查。
- `05-hold-account.sql` / `05-b-plain-read.sql` / `05-c-forupdate.sql`：锁挡写不挡读那一组。
- `06-hold-gap-rr.sql` / `06-hold-gap-rc.sql` / `06-b-insert.sql` / `06-c-clean.sql`：空档与插入。
- `11-blocker.sql`：等待方，超时 5 秒。
- `08-deadlock-a.sql` / `08-deadlock-b.sql` / `09-deadlock-log.sql`：交叉更新与死锁日志。
- `p-big.sql` / `p-account.sql` / `p-uniq.sql` / `p-order.sql` / `p-wait.sql` / `p-trx.sql`：数锁与看事务的探针。
- `12-pages-setup.sql` / `12-hold-rr-big.sql` / `12-hold-rr-wide.sql` / `12-hold-rr-w400.sql` / `12-hold-rr-small.sql` / `12-hold-rr-tiny.sql` / `12-hold-rc-big.sql` / `12-tail-insert.sql` / `12-reset.sql` / `p-pages.sql`：页数那一组，`supremum` 锁条数对索引页数。
- `run-all.ps1`：把前九组串成一次运行，日志一把出；`run-pages.ps1` 单独跑页数那一组。

## 边界

- 所有读数来自本机 Docker 里的 MySQL **8.0.46**、`innodb_page_size = 16384`、默认 `REPEATABLE-READ`、`innodb_lock_wait_timeout = 50`（单个脚本里改成 3 或 5）。换版本、换机器、换数据量都要重跑，别抄数字。
- `data_locks` 的行数是「锁记录」条数，不是锁住的字节数，也不是锁住的行数；表级 IX 每个改表的事务都有一条，统计时要摘掉。
- RR 那组 20038 条记录锁里，20000 条对应 20000 个主键值，剩下 38 条全挂在 `supremum pseudo-record` 上。这 38 条的解释见第五节：它随索引页数走，跟命中行数无关。
- 第五节那套页数是按缓冲池里 `PAGE_TYPE = 'INDEX'` 的页数数的，`INNODB_BUFFER_PAGE` 不区分叶子页和非叶层，所以「减一」那一步是按五张表一致的表现推的，没有单独数非叶页。换页大小（比如 8K）页数会变，supremum 条数跟着变，得重跑。
- 「RC 下不匹配行的锁拿了就放」是这次读数表现出来的现象（21 条 vs 20039 条），我没有在源码里逐行走一遍。
- 死锁那一组的 470.1 毫秒，是从 B 开事务到它提交的全程，其中大部分时间在等 A 走到第二句；我没有单独量「成环到判定」的那几毫秒，所以文中只说「没等 10 秒超时」。
- 这套实验要在 `performance_schema` 打开的前提下做；关掉的话 `data_locks` 是空的，别以为是没锁。
