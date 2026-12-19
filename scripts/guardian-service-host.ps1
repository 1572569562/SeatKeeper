#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$EnvFile,
    [Parameter(ValueFromRemainingArguments = $true)][string[]]$ExtraArgs
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
# 由 NSSM 调起，负责先把 .env 注入进程环境，再原样运行守护节点；密钥不写进服务注册表。
[void](Import-ProjectEnvironment $EnvFile)
$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
$jar = Join-Path $script:ProjectRoot 'seatkeeper-guardian/target/seatkeeper-guardian.jar'
if (!(Test-Path -LiteralPath $jar)) { throw ('守护节点 jar 不存在：' + $jar + '，请先在项目根目录执行 mvn -DskipTests package。') }
$arguments = @('-jar', $jar)
if ($ExtraArgs) { $arguments += $ExtraArgs }
& $java @arguments
exit $LASTEXITCODE
