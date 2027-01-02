# Compiles and runs every lab in one JVM. Output is English so the Windows console stays readable.
# Requires JDK 8 and the jars below in the local Maven repository (Spring 5.3.31, same line as Boot 2.7.18).
$ErrorActionPreference = 'Stop'

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$jdk = 'D:\Program Files\Java\jdk1.8.0_171'
$m2 = Join-Path $env:USERPROFILE '.m2\repository'

$jars = @(
    "$m2\org\springframework\spring-core\5.3.31\spring-core-5.3.31.jar",
    "$m2\org\springframework\spring-jcl\5.3.31\spring-jcl-5.3.31.jar",
    "$m2\org\springframework\spring-beans\5.3.31\spring-beans-5.3.31.jar",
    "$m2\org\springframework\spring-context\5.3.31\spring-context-5.3.31.jar",
    "$m2\org\springframework\spring-aop\5.3.31\spring-aop-5.3.31.jar",
    "$m2\org\springframework\spring-expression\5.3.31\spring-expression-5.3.31.jar",
    "$m2\jakarta\annotation\jakarta.annotation-api\1.3.5\jakarta.annotation-api-1.3.5.jar",
    "$m2\org\aspectj\aspectjweaver\1.9.7\aspectjweaver-1.9.7.jar"
)

foreach ($jar in $jars) {
    if (-not (Test-Path -LiteralPath $jar)) { throw "missing jar: $jar" }
}
$cp = ($jars -join ';')

$out = Join-Path $here 'out'
if (Test-Path -LiteralPath $out) { Remove-Item -LiteralPath $out -Recurse -Force }
New-Item -ItemType Directory -Path $out | Out-Null

$sources = Get-ChildItem -LiteralPath (Join-Path $here 'src\lab') -Filter '*.java' | ForEach-Object { $_.FullName }

& "$jdk\bin\javac" -encoding UTF-8 -cp $cp -d $out $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed with $LASTEXITCODE" }

& "$jdk\bin\java" -cp "$out;$cp" lab.Main
if ($LASTEXITCODE -ne 0) { throw "java failed with $LASTEXITCODE" }
