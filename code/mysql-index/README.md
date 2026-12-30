# mysql-index：索引到底省了什么

配套文章 `_posts/2026-12-30-mysql-index-read-less.md`。全部是 SQL，不用 Java。库跑在 Docker 里，端口 13307，不碰本机任何已有 MySQL 实例。

## 起库

```powershell
docker run -d --name lesson11-mysql -e MYSQL_ROOT_PASSWORD=lesson11 -p 13307:3306 mysql:8.0 --character-set-server=utf8mb4
```

等容器起来（约 15 秒），按顺序灌：

```powershell
cmd /c "docker exec -i lesson11-mysql mysql -uroot -plesson11 --table --default-character-set=utf8mb4 < 00-setup.sql"
cmd /c "docker exec -i lesson11-mysql mysql -uroot -plesson11 -B --default-character-set=utf8mb4 < 01-covering.sql"
cmd /c "docker exec -i lesson11-mysql mysql -uroot -plesson11 -B --default-character-set=utf8mb4 < 02-deep-page.sql"
cmd /c "docker exec -i lesson11-mysql mysql -uroot -plesson11 -B --default-character-set=utf8mb4 < 03-key-len.sql"
cmd /c "docker exec -i lesson11-mysql mysql -uroot -plesson11 -B --default-character-set=utf8mb4 < 04-estimate.sql"
```

PowerShell 不支持 `<` 重定向，必须走 `cmd /c`。`00-setup.sql` 要灌 200 万行，本机约 45 秒。

用完清掉：

```powershell
docker rm -f lesson11-mysql
```

## 四个脚本各看什么

| 文件 | 看什么 | 今天的主要读数 |
| --- | --- | --- |
| `00-setup.sql` | 造 200 万行，读索引页数 | PRIMARY 7208 页 / 叶子 7157 / 非叶 51 |
| `01-covering.sql` | 覆盖索引 vs 回表；单行 vs 25 万行 | 39.1 ms / 919 ms |
| `02-deep-page.sql` | 深分页四写法与计数器 | 0.05 / 281 / 205 / 208 ms |
| `03-key-len.sql` | 联合索引走到第几列 | 66 / 67 / 130 / 131 |
| `04-estimate.sql` | 估算与实际、放弃索引与换计划 | 536486 vs 250000；ALL vs range |

## 本机实测快照（2026-12-30，MySQL 8.0.46，16 KB 页，2 000 000 行）

```
PRIMARY      n_leaf_pages 7157   size 7208
idx_email    n_leaf_pages 5402   size 6189
idx_city_age n_leaf_pages 1719   size 2019
```

01-covering：

```
A1 Covering index lookup  (city='bj')   actual 0.177..39.1 ms  rows=250000
   Handler_read_next = 250000   Handler_read_rnd = 0
A2 Index lookup           (city='bj')   actual 1.02..919 ms    rows=250000
   Handler_read_next = 250000   Handler_read_rnd = 0
A3 id=1234567  Rows fetched before execution, read_key=1
A4 email=… 取 *   Index lookup 0.0196..0.0207 ms
A5 email=… 只取 email  Covering index lookup 0.0404..0.042 ms
```

02-deep-page：

```
B1 LIMIT 10                 0.0439..0.0459 ms   read_next = 9
B2 LIMIT 1000000,10         281 ms  Index scan 254 ms  rows=1e+6  read_next = 1000009
B3 只取 id 同 offset         205 ms  Covering index scan 177 ms  read_next = 1000009
B4 延迟关联                  208 ms  Covering 181 ms + 10 次 lookup × 0.00287 ms
```

另测一条游标翻页（没进脚本，手跑）：

```
SELECT * FROM t_user WHERE id > 1000123 ORDER BY id LIMIT 10
0.105 ms   read_next = 9   Index range scan (1000123 < id)
```

03-key-len：

```
city='bj' AND age=25   ref    idx_city_age  67   const,const   rows 1
city='bj'              ref    idx_city_age  66   const         rows 536486
age=25                 ALL    NULL          NULL               rows 1990003
name='u1234' AND age>30 range idx_name_age  131                Using index condition
name='u1234'           ref    idx_name_age  130  const
name LIKE 'u1234%'     range  idx_name_age  130                Using index condition, rows 1111
name LIKE '%123'       ALL    NULL          NULL
```

04-estimate：

```
C1 EXPLAIN rows = 536486   EXPLAIN ANALYZE actual rows = 250000
C2 SELECT *                type ALL  possible_keys idx_city_age  key NULL  rows 1990003
C3 COUNT(*) 同 WHERE        type range key idx_city_age key_len 67 Using index  54.7 ms rows 200000
C4 SUM(CHAR_LENGTH(name))  Table scan rows 2e+6  533 ms  Handler_read_rnd_next = 2000001
```

## 几个坑

- `EXPLAIN ANALYZE` 的 `actual time` 单位是毫秒，`rows=1e+6` 是科学记数法，别当秒读。
- `Handler_read_*` 是会话级计数，测之前必须 `FLUSH STATUS`。而且它只数「读了多少索引项」，分不出回表：01 里 A1 与 A2 的 `Handler_read_next` 都是 250000，`Handler_read_rnd` 都是 0。
- `rows` 与 `filtered` 都是采样估算，实测这里估 536486、实际 250000。
- 造数时 `city` 按 `seq % 8`、`age` 按 `seq % 40` 算，18 岁那批人必然全在 `bj`。想用「city + age」筛出小结果集做对照，会拿到 50000 行而不是 6250。
- 冷启动第一次跑会偏大，同一条建议连跑两遍取第二遍；文中数字是同一轮脚本一次跑完的，换机器或换 `innodb_buffer_pool_size` 都要重跑。
