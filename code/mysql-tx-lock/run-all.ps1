# 一次跑完整套实验：两个会话掐着时间跑，读数全部落在同一次运行里
#
# 用法（在本目录下，Docker Desktop 已启动、容器 txlock-mysql 已在跑）：
#   .\run-all.ps1 *>&1 | Tee-Object -FilePath C:\temp\txlock\run.log
#
# 说明：
# - sql 文件先复制到 %TEMP%\txlock-sql，用 cmd 的 < 重定向喂给 mysql，
#   这样中文路径和编码都不会搅进来。
# - 「持锁会话」「等待方」都用 Start-Process 起一个隐藏的 cmd 跑，主脚本隔一会儿去数锁。
# - 语句耗时用 NOW(6) 前后夹出来；报错的语句（1205/1213）脚本加了 --force，后面的语句照样出结果。
# - 不要在管道后面接 Select-Object -First，它会把上游提前掐断，实验跑不完。

param(
  [string]$Container = 'txlock-mysql',
  [string]$Password  = 'txlock',
  [string]$Database  = 'tx'
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$work = Join-Path $env:TEMP 'txlock-sql'
New-Item -ItemType Directory -Force -Path $work | Out-Null
Copy-Item (Join-Path $here '*.sql') $work -Force

$base = "docker exec -i $Container mysql -uroot -p$Password --table --force --default-character-set=utf8mb4 $Database"
# 取状态用纯文本模式（--batch -N），一行里换行被写成 \n，方便切段
$baseText = "docker exec -i $Container mysql -uroot -p$Password --batch -N --default-character-set=utf8mb4 $Database"

function Banner([string]$text) {
  Write-Output ''
  Write-Output "################ $text ################"
}

function Sql([string]$name) {
  $f = Join-Path $work $name
  & cmd.exe /c "$base < `"$f`"" 2>&1 | Where-Object { $_ -notmatch 'Using a password' }
}

function SqlTimed([string]$name) {
  $sw = [Diagnostics.Stopwatch]::StartNew()
  $out = Sql $name
  $sw.Stop()
  Write-Output "---- [timed] $name : $([math]::Round($sw.Elapsed.TotalMilliseconds,1)) ms（含一次新连接的启动开销） ----"
  $out
}

function StartSide([string]$name, [string]$tag) {
  $f = Join-Path $work $name
  $o = Join-Path $work "$tag.out"
  $p = Start-Process -FilePath 'cmd.exe' `
    -ArgumentList '/c', "$base < `"$f`" > `"$o`" 2>&1" `
    -WindowStyle Hidden -PassThru
  Start-Sleep -Milliseconds 200
  @{ proc = $p; out = $o }
}

function SideDone($h, [string]$name) {
  $h.proc.WaitForExit()
  Write-Output "---- [$name] 输出 ----"
  Get-Content -LiteralPath $h.out -Encoding UTF8 | Where-Object { $_ -notmatch 'Using a password' }
}

# ---------------------------------------------------------------- 0 环境
Banner '0 环境与数据'
Sql '00-setup.sql'

# ---------------------------------------------------------------- 1 RR 无索引
Banner '1 两万行、k 无索引、改 20 行：RR 下留多少锁'
$h = StartSide '01-hold-noidx-rr.sql' 'rr'
Start-Sleep -Milliseconds 1200
Write-Output '---- [probe] data_locks（RR） ----'
Sql 'p-big.sql'
Write-Output '---- [probe] innodb_trx（RR） ----'
Sql 'p-trx.sql'
SideDone $h '01-hold-noidx-rr.sql'

# ---------------------------------------------------------------- 2 RC 无索引
Banner '2 同一句 UPDATE，持锁会话换成 RC'
$h = StartSide '02-hold-noidx-rc.sql' 'rc'
Start-Sleep -Milliseconds 1200
Write-Output '---- [probe] data_locks（RC） ----'
Sql 'p-big.sql'
SideDone $h '02-hold-noidx-rc.sql'

# ---------------------------------------------------------------- 3 主键点查
Banner '3 WHERE id = 2 走主键：几条锁'
$h = StartSide '03-hold-pk-point.sql' 'pk'
Start-Sleep -Milliseconds 1200
Sql 'p-account.sql'
SideDone $h '03-hold-pk-point.sql'

# ---------------------------------------------------------------- 4 唯一索引点查
Banner '4 WHERE code = c050 走 UNIQUE 索引：几条锁'
$h = StartSide '04-hold-uniq-point.sql' 'uniq'
Start-Sleep -Milliseconds 1200
Sql 'p-uniq.sql'
SideDone $h '04-hold-uniq-point.sql'

# ---------------------------------------------------------------- 5 锁挡写不挡读
Banner '5 锁挡写，不挡快照读'
$h = StartSide '05-hold-account.sql' 'acct'
Start-Sleep -Milliseconds 1200
Write-Output '---- [plain] 普通 SELECT 读到什么、花多久 ----'
Sql '05-b-plain-read.sql'
Write-Output '---- [for update] 同一个连接换成加锁读 ----'
SqlTimed '05-c-forupdate.sql'
SideDone $h '05-hold-account.sql'

# ---------------------------------------------------------------- 6 间隙锁 RR
Banner '6 范围查的空档：持锁方 RR，插入方默认 RR'
$h = StartSide '06-hold-gap-rr.sql' 'gaprr'
Start-Sleep -Milliseconds 1200
Write-Output '---- [probe] data_locks（t_order, 持锁方 RR） ----'
Sql 'p-order.sql'
SqlTimed '06-b-insert.sql'
SideDone $h '06-hold-gap-rr.sql'

# ---------------------------------------------------------------- 7 间隙锁 RC
Banner '7 同一个范围查，持锁方换 RC，插入方仍是默认 RR'
$h = StartSide '06-hold-gap-rc.sql' 'gaprc'
Start-Sleep -Milliseconds 1200
Write-Output '---- [probe] data_locks（t_order, 持锁方 RC） ----'
Sql 'p-order.sql'
SqlTimed '06-b-insert.sql'
SideDone $h '06-hold-gap-rc.sql'
Sql '06-c-clean.sql'

# ---------------------------------------------------------------- 6.5 空档的边界
Banner '6.5 空档的边界：插 20 被挡，插 35 成功'
$h = StartSide '06-hold-gap-rr.sql' 'gapedge'
Start-Sleep -Milliseconds 1200
SqlTimed '06-d-insert-20.sql'
SqlTimed '06-e-insert-35.sql'
SideDone $h '06-hold-gap-rr.sql'
Sql '06-c-clean.sql'

# ---------------------------------------------------------------- 8 谁在等谁
Banner '8 撞上锁的那一刻：一个 RUNNING、一个 LOCK WAIT'
$h = StartSide '05-hold-account.sql' 'acct2'
Start-Sleep -Milliseconds 1200
$blk = StartSide '11-blocker.sql' 'blocker'
Start-Sleep -Milliseconds 800
Write-Output '---- [probe] innodb_trx + data_locks（有人在等） ----'
Sql 'p-wait.sql'
SideDone $blk '11-blocker.sql'
SideDone $h '05-hold-account.sql'

# ---------------------------------------------------------------- 9 死锁
Banner '9 交叉更新：谁被回滚，多久报错'
$ha = StartSide '08-deadlock-a.sql' 'dla'
Start-Sleep -Milliseconds 350
SqlTimed '08-deadlock-b.sql'
SideDone $ha '08-deadlock-a.sql'

Write-Output '---- [deadlock log] LATEST DETECTED DEADLOCK 段 ----'
$raw = & cmd.exe /c "$baseText -e `"SHOW ENGINE INNODB STATUS`"" 2>&1
$text = ($raw | ForEach-Object { "$_" }) -join "`n"
$lines = $text -split '\\n'
$start = ($lines | Select-String -SimpleMatch 'LATEST DETECTED DEADLOCK' | Select-Object -First 1).LineNumber
if ($start) {
  $end = [Math]::Min($start + 45, $lines.Count - 1)
  $lines[($start - 1)..$end]
} else {
  Write-Output '状态里没有 LATEST DETECTED DEADLOCK（可能已被下一次死锁覆盖）'
}

# ---------------------------------------------------------------- 10 复位
Banner '10 复位'
Sql '10-reset.sql'
Write-Output ''
Write-Output '== 全部实验完成 =='
