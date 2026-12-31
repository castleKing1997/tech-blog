# mysql-tx-lock：锁到底加在几条索引条目上

配套文章：`_posts/2026-12-31-mysql-lock-scope.md`。这里把「一条 UPDATE 留多少把锁」量成数字：
`performance_schema.data_locks` 数锁、`information_schema.innodb_trx` 看谁在等、`SHOW ENGINE INNODB STATUS` 读死锁。

## 起库

Docker Desktop 要先开着（`docker version` 能打出 Server 版本）。然后：

```powershell
docker run -d --name txlock-mysql -p 13308:3306 -e MYSQL_ROOT_PASSWORD=txlock mysql:8.0
# 等 5~15 秒
docker exec txlock-mysql mysqladmin ping -uroot -ptxlock --silent
```

## 跑一套

```powershell
cd code\mysql-tx-lock
.\run-all.ps1 *>&1 | Tee-Object -FilePath C:\temp\txlock\run.log
```

脚本会先把 `*.sql` 复制到 `%TEMP%\txlock-sql`，再用 `cmd /c "... < file"` 喂给 `docker exec -i ... mysql`。
持锁会话、等待方都用 `Start-Process` 起隐藏的 cmd 跑，主脚本隔 1.2 秒去数锁。
整套大约 70 秒，日志一次成型。

只想跑一组的话，`run-two` 那套不需要：直接用 `Start-Process` 起 `05-hold-account.sql`，再在前台跑 `05-c-forupdate.sql` 就行。

## 本机实测快照（MySQL 8.0.46，页 16384，默认 RR，2026-12-31）

环境：`ver 8.0.46`、`page_size 16384`、`iso REPEATABLE-READ`、`innodb_lock_wait_timeout 50`；`t_big` 20000 行、`k = 500` 命中 20 行；`t_order` 只有 5/10/30/40；`t_uniq` 100 行。

| 实验 | 读数 |
| --- | --- |
| 无索引 UPDATE `k = 500`，RR | 记录锁 20038 条（20000 个主键 + 38 条挂 supremum）+ 表级 IX 1 条 = 20039；`trx_rows_modified = 20` |
| 同一句，RC | `X,REC_NOT_GAP` 20 条 + IX 1 条 = 21 |
| 主键等值 `id = 2` | 1 条 `X,REC_NOT_GAP`，`LOCK_DATA = 2` |
| 唯一索引等值 `code = 'c050'` | 2 条：`'c050', 50` 与 `50` |
| 范围 `id BETWEEN 10 AND 20`，持锁方 RR | 2 条：`10` 上 `X,REC_NOT_GAP`，`30` 上 `X,GAP` |
| 同上，持锁方 RC | 1 条：只有 `10` 上 `X,REC_NOT_GAP` |
| 插 15（持锁方 RR） | 3140.5 ms 报 1205，`ROW_COUNT() = -1` |
| 插 15（持锁方 RC） | 135.3 ms，`inserted = 1` |
| 插 20 / 插 35（持锁方 RR，超时 2 秒） | 2151.5 ms 报 1205 / 145.4 ms 成功 |
| 普通 SELECT vs `FOR UPDATE` | 0.428 ms 读到 1000 / 3141.2 ms 报 1205 |
| 谁在等谁 | `trx_state` RUNNING + LOCK WAIT；`data_locks` 同 `LOCK_DATA = 1` 上 GRANTED 一条、WAITING 一条；等待方 5001.2 ms |
| 死锁 | B 470.1 ms 走完并提交（外部 614.9 ms），A 的第二句报 1213；日志 `WE ROLL BACK TRANSACTION (2)` = 2696 |

## 踩过的坑

1. Docker Desktop 默认没起，`docker version` 报 npipe 连不上，先 `Start-Process` 起它再等 15 秒左右。
2. PowerShell 不支持 `<` 重定向，SQL 必须 `cmd /c "docker exec -i ... mysql ... < x.sql"`；中文路径先在脚本里复制到 `%TEMP%` 更稳。
3. `mysql` 批量模式不打印「x row in set (0.00 sec)」，每条语句的耗时要用 `NOW(6)` 前后夹（`TIMESTAMPDIFF(MICROSECOND,...)/1000`）。
4. 要故意撞 1205/1213，脚本必须带 `--force`，否则报错就停，后面的语句不出结果。
5. `data_locks` 里既有表级 IX（`LOCK_TYPE = 'TABLE'`），也有 `LOCK_STATUS = 'WAITING'` 的等待行；数「锁了几行」时这两类都要摘掉。
6. 判断能不能插进去，看的是**持锁方**的隔离级别。只把自己的会话切成 RC，对面 RR 握着空档锁，照样 1205。
7. RR 那 20038 条记录锁里有 38 条挂在 `supremum pseudo-record` 上，我没有追出成因，README 和文章都只把它当作「整张表被扫过」的证据。
8. `.\run-all.ps1 *>&1 | Tee-Object ... | Select-Object -First 200` 会把上游提前掐断，实验跑到一半就没了 —— 要 `Out-Null` 或直接写日志文件。

## 文件

- `00-setup.sql` 建库建表（含 20000 行 `t_big`）
- `01-hold-noidx-rr.sql` / `02-hold-noidx-rc.sql` 无索引 UPDATE，RR 与 RC
- `03-hold-pk-point.sql` / `04-hold-uniq-point.sql` 主键点查 / 唯一索引点查
- `05-hold-account.sql`、`05-b-plain-read.sql`、`05-c-forupdate.sql` 锁挡写不挡读
- `06-hold-gap-rr.sql`、`06-hold-gap-rc.sql` 范围查，两种隔离级别
- `06-b-insert.sql`、`06-d-insert-20.sql`、`06-e-insert-35.sql`、`06-c-clean.sql` 插入空档与收尾
- `11-blocker.sql` 等待方（超时 5 秒）
- `08-deadlock-a.sql`、`08-deadlock-b.sql`、`09-deadlock-log.sql` 交叉更新与死锁日志
- `p-big.sql`、`p-account.sql`、`p-uniq.sql`、`p-order.sql`、`p-wait.sql`、`p-trx.sql` 探针
- `10-reset.sql` 复位余额
