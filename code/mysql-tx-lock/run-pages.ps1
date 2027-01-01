# 12 组：把「多出来的 supremum 锁」按索引页数对齐
# 前置：容器已起、tx.t_big 已由 00-setup.sql 建好（20000 行）
# 跑法（PowerShell 7，别在管道后面接 Select-Object -First，会提前掐断脚本）：
#   .\run-pages.ps1 *>&1 | Tee-Object -FilePath C:\temp\plus38\run.log
$ErrorActionPreference = 'Continue'
$c = 'txlock-mysql'
$login = @('-uroot', '-ptxlock')
$here = $PSScriptRoot

function Sql([string]$name) {
  (Get-Content -LiteralPath (Join-Path $here $name) -Raw)
}

function Run([string]$name) {
  "=== $name ==="
  Sql $name | docker exec -i $c mysql @login tx 2>&1
  ''
}

function Hold([string]$name, [int]$probeMs = 2500, [int]$waitSec = 7) {
  "=== $name （持锁 9 秒，$($probeMs / 1000) 秒后打探针） ==="
  docker exec -d $c mysql @login tx -e (Sql $name) | Out-Null
  Start-Sleep -Milliseconds $probeMs
  Run 'p-pages.sql'
  Start-Sleep -Seconds $waitSec
}

Run '12-pages-setup.sql'
Hold '12-hold-rr-big.sql'
Hold '12-hold-rr-wide.sql'
Hold '12-hold-rr-w400.sql'
Hold '12-hold-rr-small.sql'
Hold '12-hold-rr-tiny.sql'
Hold '12-hold-rc-big.sql'

'=== 12-tail-insert.sql （持锁方 RR 正在扫 t_big，另开连接往表尾插一行） ==='
docker exec -d $c mysql @login tx -e (Sql '12-hold-rr-big.sql') | Out-Null
Start-Sleep -Milliseconds 2500
$sw = [System.Diagnostics.Stopwatch]::StartNew()
Sql '12-tail-insert.sql' | docker exec -i $c mysql @login tx --force 2>&1
$sw.Stop()
"外部计时(ms): $([math]::Round($sw.Elapsed.TotalMilliseconds, 1))"
''
Start-Sleep -Seconds 8
Run '12-reset.sql'
