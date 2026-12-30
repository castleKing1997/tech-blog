---
layout: default
title: 「同一个索引、同样 25 万行，一个 39 毫秒一个 919 毫秒：索引只做一件事，让数据库少读」
description: 200 万行的表上，用同一个索引查同一批行，只因为多要一列 name，耗时从 39 毫秒涨到 919 毫秒。这篇把「少读」拆成三层：少读行、少读树、少读列，每一层都在本机用 EXPLAIN ANALYZE 和 Handler 计数器量出来。
date: 2026-12-30 13:00:00 +0800
tags: [mysql, index, innodb, sql]
---

你觉得「加了索引就快」这句话，能解释下面这件事吗。

同一张 200 万行的表，同一个 `WHERE city='bj'`，走的是同一个索引 `idx_city_age`，命中的都是 250000 行。

一条 39.1 毫秒，一条 919 毫秒。差 23 倍。

```sql
SELECT SUM(age)                FROM t_user WHERE city='bj';  -- 39.1 ms
SELECT SUM(CHAR_LENGTH(name))  FROM t_user WHERE city='bj';  -- 919 ms
```

差别只有一个：第二句要 `name`，第一句不要。

问题来了：`name` 这个列上又没建索引，它凭什么贵 23 倍？贵在哪一步？今天就把这一步量出来。

今天所有读数来自本机 Docker 里的 MySQL 8.0.46，16 KB 页，`lab.t_user` 2 000 000 行，一条命令一次跑完（脚本在 `code/mysql-index/`）。换台机器、换个 MySQL 版本，数字会变，方法不变。

## 一、先把三条「同类现象」摆出来

<div class="plain">
<p>这一节只做一件事：让你相信「贵」不是玄学，每次都能被同样的三组读数抓住。</p>
</div>

第一条是上面那个 39 对 919。

第二条：只要 10 行，却读 100 万行。

```sql
SELECT * FROM t_user ORDER BY id LIMIT 10;              -- 0.05 ms
SELECT * FROM t_user ORDER BY id LIMIT 1000000,10;      -- 281 ms
```

`EXPLAIN ANALYZE` 的第二句写着 `Index scan on t_user using PRIMARY (actual time=0.0643..254 rows=1e+6)`。它认认真真读了 100 万行，然后扔掉前 999990 行，只给你 10 行。

第三条：同一个 `WHERE`，换个 `SELECT` 列表，优化器直接换了计划。

```sql
EXPLAIN SELECT *       FROM t_user WHERE city='bj' AND age>20;  -- type=ALL, key=NULL
EXPLAIN SELECT COUNT(*) FROM t_user WHERE city='bj' AND age>20; -- type=range, key=idx_city_age
```

第一句 `possible_keys` 有值、`key` 是 NULL；第二句老老实实走了 `idx_city_age`。

**三条现象，一条根：读得多的那条慢。索引的全部价值就是把「读」变少。** 少在哪一层，得一层一层看。

## 二、三句话框架

1. **索引不是「加速器」，是「少读器」**：等值查一次跳三层，不扫全表；叶子页里只有索引列和主键，能覆盖就不回表。
2. **「读」有三种账单**：读键（`Handler_read_key`、`Handler_read_next`）、读行（`Handler_read_rnd_next`）、回表（`EXPLAIN ANALYZE` 里 `Index lookup` 与 `Covering index lookup` 那两句话）。
3. **判断一条 SQL 慢在哪，先看它读了多少，再看它读的是什么页**：读 100 万个索引项和读 100 万行整行，代价不是一回事。

后面按这三点往下拆。

## 三、这张表长什么样：两棵树，三层页

<div class="plain">
<p>这一节给你算账的底数：200 万行到底占多少页、树有多高。没有这组数，后面所有「读了多少」都没有参照物。</p>
</div>

`mysql.innodb_index_stats` 里直接能读到索引的页数：

```sql
SELECT index_name, stat_name, stat_value FROM mysql.innodb_index_stats
WHERE database_name='lab' AND table_name='t_user'
  AND stat_name IN ('size','n_leaf_pages');
```

实测：

| 索引 | 总页数 size | 叶子页 n_leaf_pages | 非叶页 |
| --- | --- | --- | --- |
| PRIMARY | 7208 | 7157 | 51 |
| idx_email | 6189 | 5402 | 787 |
| idx_city_age | 2019 | 1719 | 300 |

主键索引 7208 页 × 16 KB = 112.6 MB，装 2 000 000 行，一页平均 279.4 行。

非叶页 51 = 根 1 页 + 中间 50 页，所以树高正好三层。这个「三层」不是背下来的，是减出来的。

再看一眼容量账：一个 16 KB 的非叶页，装 4 字节主键 + 6 字节子页指针，一页约 1638 个指针；两层非叶页理论能指到 1638 × 1638 ≈ 268 万个叶子页。今天实测只需要 50 个中间页就能指完 7157 个叶子页，所以真的只有三层。

<figure>
<img src="{{ '/assets/img/btree-three-levels.svg' | relative_url }}" alt="B+ 树三层结构与页数账" width="900">
<figcaption>图 1：主键索引 7208 页、叶子 7157 页、非叶 51 页。一次等值查是 3 次页读，全表扫是 7157 次。</figcaption>
</figure>

**记住这两个数：一次等值查 3 次页读，全表扫 7157 次页读。** 后面每条 SQL 的耗时，都能对到这两档之间。

## 四、39 毫秒与 919 毫秒：差的是 25 万次回表

<div class="plain">
<p>这一节回答开场那个问题：为什么多要一列 name 就贵 23 倍。</p>
</div>

先看两句话的 `EXPLAIN ANALYZE`：

```text
-> Covering index lookup on t_user using idx_city_age (city='bj')
     (actual time=0.177..39.1 rows=250000 loops=1)

-> Index lookup on t_user using idx_city_age (city='bj')
     (actual time=1.02..919 rows=250000 loops=1)
```

行数一样，都是 250000。差别在第一行字：`Covering`（覆盖）和没有 `Covering`。

InnoDB 的主键索引和其他索引不是并列的两棵树：

- **聚簇索引**：叶子页里就是整行，拿到主键就拿到所有列。
- **二级索引**：叶子页里只有「索引列 + 主键」。`idx_city_age` 的叶子里只有 `city`、`age` 和 `id`，没有 `name`。

所以 `SUM(age)` 只要在索引页上走一遍就够了，25 万行，39.1 毫秒。

`SUM(CHAR_LENGTH(name))` 不行，`name` 不在索引里。它得对每一行拿着主键跳回聚簇索引再取一次 `name`——25 万次回表。

<figure>
<img src="{{ '/assets/img/index-two-trees.svg' | relative_url }}" alt="二级索引叶子与聚簇索引叶子，回表 25 万次" width="900">
<figcaption>图 2：同一个索引、同样 250000 行，一个只读索引页 39.1 ms，一个每行回表 919 ms。</figcaption>
</figure>

顺手说一句计数器的坑。这两句我都用 `FLUSH STATUS` 清零后读了 `Handler_read_next`，两句都是 **250000**，`Handler_read_rnd` 都是 **0**。

也就是说，**`Handler_read_*` 分不出「只读索引」和「回表」**。它数的是「读了多少索引项」，不是「跳了几棵树」。要判断有没有回表，只能看 `EXPLAIN ANALYZE` 的 `Covering` 那个词，或者看 `Extra` 里的 `Using index`。

25 万次回表，值 880 毫秒，一次约 3.5 微秒。单行看不出差别——另一组对照里，按 `email` 查一行，`SELECT *` 0.0207 ms、只取 `email` 0.0420 ms，覆盖索引反而「慢」了 0.02 毫秒，全是噪声。**回表的代价要乘以行数才显形。**

那就乘一次看看。我把条件收窄，让命中行数从 250000 降到 50000：

```text
WHERE city='bj' AND age=18   Covering index lookup   7.96 ms  rows=50000
                            Index lookup          321 ms     rows=50000
```

这里有个自己挖的坑：造数时 `city` 按 `seq % 8` 取、`age` 按 `seq % 40` 取，`seq % 40 == 0` 的行必然 `seq % 8 == 0`，也就是 18 岁那批人全在 `bj`，所以命中 50000 行，不是我预想的 6250。**造数时的相关性会让「按条件筛小表」这种想法落空，读到 `rows=50000` 才发现。**

| 命中行数 | 只读索引 | 每行回表 | 单行成本 |
| --- | --- | --- | --- |
| 50000 | 7.96 ms | 321 ms | 6.4 微秒 |
| 250000 | 39.1 ms | 919 ms | 3.7 微秒 |

行数翻 5 倍，回表耗时只翻 2.9 倍，单行成本从 6.4 微秒掉到 3.7 微秒。**别拿一次读数去反推「回表一次多少钱」，缓存和页命中会把后面那批行摊薄。**

## 五、深分页：为 10 行读 100 万行

<div class="plain">
<p>这一节把「少读」的第一层（少读行）量给你看，也顺手纠正一个流传很广的对比数字。</p>
</div>

`LIMIT m, n` 的语义是「先凑出前 m+n 行，再扔掉前 m 行」。所以 offset 越大，白读的行越多。

三条语句，同样取 10 行：

```text
LIMIT 10                          0.05 ms   Handler_read_next = 9
LIMIT 1000000, 10                 281 ms    Handler_read_next = 1 000 009
只取 id，同 offset                205 ms    Handler_read_next = 1 000 009
延迟关联                           208 ms
```

`9` 和 `1 000 009` 是同一件事的两头。**你只要 10 行，数据库却点了 100 万零 9 个索引项。**

第三句是「只取 id」：`Handler_read_next` 还是 1 000 009，但 `EXPLAIN ANALYZE` 从 `Index scan` 变成了 `Covering index scan`，索引段耗时 177 毫秒，整句 205 毫秒。读的项一样多，少的是 100 万次回表。

第四句延迟关联：子查询先只在索引里数出那 10 个主键（`Covering index scan` 181 毫秒），再回表 10 次，每次 0.00287 毫秒。

<figure>
<img src="{{ '/assets/img/deep-page-offset.svg' | relative_url }}" alt="深分页 offset 读放大与四条语句的读项数" width="900">
<figcaption>图 3：offset 1000000 要数 100 万个索引项；延迟关联省掉的是回表那一层，不是 offset。</figcaption>
</figure>

注意这组数字：281 → 208，只快了 1.35 倍。**深分页的主要成本是 offset 本身要数的那 100 万个项，不是回表。**

所以你如果只背「延迟关联能快一倍」，在这张表上会算错账。**offset 深到百万级时，换写法只能省回表那一层；要真快，得换「记住上一页最后的主键」这种按 `WHERE id > ?` 翻页的写法，让 offset 直接归零。**

这种写法我也量了一次，还是取第 100 万行之后的 10 行：

```text
SELECT * FROM t_user WHERE id > 1000123 ORDER BY id LIMIT 10
  0.105 ms   Handler_read_next = 9   Index range scan (1000123 < id)
```

0.105 毫秒，`read_next` 只有 9。跟 281 毫秒那句比，读的行数差 11 万倍，因为索引范围直接从 `id=1000123` 开始，前面那些行根本不用点。

代价是它要求你手里有「上一页最后一个 id」。前端按页码跳的场景用不了，后台按游标翻的场景（消息流、订单流水）就是它。

## 六、`key_len` 66 与 67：联合索引走到第几列

<div class="plain">
<p>这一节讲一个现场最好验证的手艺：不用背最左前缀，看 <code>key_len</code> 就知道用到了第几列。</p>
</div>

```sql
EXPLAIN SELECT * FROM t_user WHERE city='bj' AND age=25;  -- key_len 67, ref const,const, rows 1
EXPLAIN SELECT * FROM t_user WHERE city='bj';             -- key_len 66, ref const,      rows 536486
EXPLAIN SELECT * FROM t_user WHERE age=25;                -- type ALL, possible_keys NULL
```

`city` 是 `varchar(16)`、utf8mb4，`16 × 4 = 64` 字节，加 2 字节变长前缀，正好 66。`age` 是 `tinyint`，1 字节。所以：

```text
67 = 66（city） + 1（age）   两列都用上
66 = 66（city）             只用上第一列
```

**`key_len` 不是索引总长度，是这条 SQL 实际用到的那一段。** 看到 66 就知道第二列没参与定位，读多少行得看 `rows`（这里估 536486）。

只给 `age` 的那句，`possible_keys` 直接是 NULL——不是「索引没生效」，是「这个索引对这个 WHERE 根本不可用」。B+ 树先按 `city` 排序，`city` 相同才按 `age` 排，你跳过 `city`，树就没法跳。

## 七、131 与 130：索引下推是「过滤」不是「定位」

<div class="plain">
<p>这一节解释 <code>type</code> 为什么从 <code>ref</code> 掉到 <code>range</code>：多出来的 1 字节，换的是过滤位置。</p>
</div>

```sql
EXPLAIN SELECT * FROM t_user WHERE name='u1234';          -- key_len 130, ref,  rows 1
EXPLAIN SELECT * FROM t_user WHERE name='u1234' AND age>30; -- key_len 131, range, Using index condition
EXPLAIN SELECT * FROM t_user WHERE name LIKE 'u1234%';    -- key_len 130, range, Using index condition
```

`name varchar(32)` utf8mb4 = 128 + 2 = 130，加 `age` 的 1 字节就是 131。

`age>30` 是范围条件，不能像等值那样直接跳，只能「过滤」。老做法是按 `name` 找到候选行后逐行回表再判 `age`；索引下推改成先在索引里把不合格的行筛掉，剩下的才回表。

**`key_len=131` 说明 `age` 进了索引的用法范围，`type=range` 说明它是过滤而不是定位。** 两个读数要一起看，只看一个会误判成「索引用满了」。

同一列再换个通配位置，结论就翻过来：

```text
name LIKE 'u1234%'   range  key_len 130  rows 1111   Using index condition
name LIKE '%123'     ALL    key NULL    rows 1990003
```

前导 `%` 让范围的起点不可知，B+ 树只能按前缀跳，起点都不知道就没法跳。**不是 `LIKE` 本身失效，是「前缀」这两个字失效**；`'u1234%'` 有前缀，`'%123'` 没有。

## 八、`possible_keys` 有值、`key` 是 NULL：优化器算完账放弃了

<div class="plain">
<p>这一节把「索引坏了」和「优化器不划算」分开，顺便量一次它放弃之后到底多读了多少。</p>
</div>

```sql
EXPLAIN SELECT * FROM t_user WHERE city='bj' AND age>20;
```

实测：

| 字段 | 值 |
| --- | --- |
| type | ALL |
| possible_keys | idx_city_age |
| key | NULL |
| rows | 1990003 |
| filtered | 17.65 |

索引明明在候选列表里，优化器还是选了顺扫。这个决定在 `EXPLAIN` 里只留下三个证据：`possible_keys` 有它、`key` 是 NULL、`rows` 约 199 万。代价模型内部怎么权衡的，从这几列看不出来，我不猜；能确定的是，这条 `SELECT *` 要 `name`、`email`、`created`，光靠 `idx_city_age` 拿不到。

同一句 `WHERE`，换成 `COUNT(*)`（只要计数、不要整行），计划立刻变：

```text
type=range, key=idx_city_age, key_len=67, Extra=Using index
-> Covering index range scan ... (actual time=0.07..31.3 rows=200000)
```

我把「必须读整行」的版本也量了一次，用 `SUM(CHAR_LENGTH(name))` 逼它读 `name`：

```text
-> Table scan on t_user (actual time=0.0945..410 rows=2e+6)
Handler_read_rnd_next = 2 000 001
```

| 写法 | 计划 | 读的行 | 耗时 |
| --- | --- | --- | --- |
| `COUNT(*)` | range + `Using index` | 200000 | 54.7 ms |
| `SUM(CHAR_LENGTH(name))` | 全表扫 | 2 000 000 | 533 ms |

**同一个 `WHERE`，一个读 20 万行索引项，一个读 200 万行整行，差 9.7 倍。** 「索引失效」这个词太粗，这里根本没失效——是「要的列」让计划变了。

## 九、估算 536486，实际 250000

<div class="plain">
<p>这一节提醒你：<code>rows</code> 是采样估出来的，不是数出来的，别拿它当精确值做判断。</p>
</div>

```text
EXPLAIN       WHERE city='bj'  ->  rows = 536486
EXPLAIN ANALYZE WHERE city='bj' ->  actual rows = 250000
```

`city` 只有 8 个值（`ELT` 造的），200 万 ÷ 8 = 25 万，实际就是 250000。优化器估了 536486，高了 2.1 倍。

这不是 bug，是索引统计的采样误差。**所以 `rows` 只能用来比大小（谁比谁多一个量级），不能用来算账。** 要真读了多少行，`EXPLAIN ANALYZE` 的 `rows` 才是实测，`Handler_read_*` 才是计数器。

同样的偏差在第八节那句 `city='bj' AND age>20` 上也有：估 1990003、实际扫 2000000，这次反而挺准；但 `filtered=17.65` 说明它还估了过滤后剩多少，这个数就纯属猜了。

## 十、一条时间线：从一条慢 SQL 到一组读数

把今天做过的事按顺序排一遍，你可以照着复现：

0. 起库、造 200 万行、`ANALYZE TABLE`，读 `size` / `n_leaf_pages` 得到 7208 / 7157 / 51。
1. 跑 `SUM(age)` 与 `SUM(CHAR_LENGTH(name))`，拿到 39.1 与 919，看 `Covering` 那个词。
2. `FLUSH STATUS` 读 `Handler_read_next`，两句都是 250000，确认计数器分不出回表。
3. 跑 `LIMIT 10` 与 `LIMIT 1000000,10`，拿到 `read_next` 9 与 1 000 009。
4. 只取 id、再延迟关联，拿到 205 与 208，确认瓶颈在 offset。
5. 跑三条 `key_len`，拿到 66 / 67 / 全表。
6. 跑 130 / 131，拿到 `ref` 与 `range` + `Using index condition`。
7. 跑 `SELECT *` 与 `COUNT(*)` 的同一个 `WHERE`，拿到 ALL 与 range，再读 2 000 001 与 200000。
8. 对一遍 `rows` 估算与 actual rows，记住 536486 和 250000。

三句话收尾：

**第一，索引省的是「读」，不是「算」。** 39 毫秒和 919 毫秒的差别不在 SQL 写得多漂亮，在有没有多跳 25 万次树。
**第二，判断慢在哪，看两个地方：`EXPLAIN ANALYZE` 里是 `Index` 还是 `Covering index`，`Handler_read_next` 数了多少项。** 前者管「回不回表」，后者管「读多少行」。
**第三，`EXPLAIN` 的四列要连起来读：`type` 管走没走，`key` 管走了哪条，`key_len` 管用到第几列，`Extra` 管回不回表、在索引里过不过滤。**

配套脚本在 `code/mysql-index/`，五个文件照顺序跑：

| 文件 | 干什么 | 今天的主要读数 |
| --- | --- | --- |
| `00-setup.sql` | 造 200 万行，读索引页数 | 7208 / 7157 / 51 |
| `01-covering.sql` | 覆盖索引 vs 回表，单行 vs 25 万行 | 39.1 ms / 919 ms |
| `02-deep-page.sql` | 深分页四种写法 + 计数器 | 0.05 / 281 / 205 / 208 ms |
| `03-key-len.sql` | 联合索引走到第几列 | 66 / 67 / 130 / 131 |
| `04-estimate.sql` | 估算与实际，放弃索引与换计划 | 536486 / 250000，ALL vs range |

还有一页可以点着玩：{{ '/demo/mysql-index/' | relative_url }}。选「要读整行还是要的列都在索引里」「offset 多深」，它按本仓库这组读数给你算读了多少项、跳了几棵树、大概多少毫秒。

## 边界

- 所有读数来自 MySQL 8.0.46、InnoDB、16 KB 页、单机 Docker、冷数据第一次跑偏慢，所以文中数字是同一轮脚本一次跑完的。换版本、换机器、换 `innodb_buffer_pool_size` 都要重跑。
- `EXPLAIN ANALYZE` 的 `actual time` 单位是毫秒，`rows=1e+6` 是科学记数法。别把它当秒读。
- `Handler_read_*` 是会话级计数器，测之前必须 `FLUSH STATUS`，否则会把前面语句的读数累加进来。
- `rows` 是估算，`filtered` 也是估算，两者都可能和实际差一倍以上。真值看 `EXPLAIN ANALYZE` 的 rows 和 `Handler` 计数器。
- 回表次数今天没找到能直接读的计数器：`Handler_read_rnd` 在这两句话里都是 0。要判断回表只能看 `Covering` / `Using index`。这一条我只写观察到的，不往下推引擎内部怎么记。
- `t_user.created` 这一列上的索引今天没进正文：造数时 `created` 全是同一个 `NOW()`，选择性接近 0，拿它举例会得到一个「索引在但没用」的结论，而这个结论跟今天其他组的读数不是一回事。
