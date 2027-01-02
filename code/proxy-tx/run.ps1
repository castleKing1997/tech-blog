$ErrorActionPreference = 'Stop'

$jdk = 'D:\Program Files\Java\jdk1.8.0_171\bin'
$m2 = Join-Path $env:USERPROFILE '.m2\repository'
$v = '5.3.31'

$jars = @(
    "$m2\org\springframework\spring-core\$v\spring-core-$v.jar",
    "$m2\org\springframework\spring-jcl\$v\spring-jcl-$v.jar",
    "$m2\org\springframework\spring-beans\$v\spring-beans-$v.jar",
    "$m2\org\springframework\spring-context\$v\spring-context-$v.jar",
    "$m2\org\springframework\spring-aop\$v\spring-aop-$v.jar",
    "$m2\org\springframework\spring-expression\$v\spring-expression-$v.jar",
    "$m2\org\springframework\spring-jdbc\$v\spring-jdbc-$v.jar",
    "$m2\org\springframework\spring-tx\$v\spring-tx-$v.jar",
    "$m2\com\h2database\h2\1.4.200\h2-1.4.200.jar"
)

foreach ($j in $jars) {
    if (-not (Test-Path -LiteralPath $j)) { throw "missing jar: $j" }
}
$cp = ($jars -join ';')

$out = Join-Path $PSScriptRoot 'out'
New-Item -ItemType Directory -Force -Path $out | Out-Null

$src = Get-ChildItem (Join-Path $PSScriptRoot 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& "$jdk\javac.exe" -encoding UTF-8 -cp $cp -d $out $src
if ($LASTEXITCODE -ne 0) { throw 'compile failed' }

& "$jdk\java.exe" -cp ("$out;" + $cp) lab.Main
