#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$EnvFile,
    [Parameter(ValueFromRemainingArguments = $true)][string[]]$ExtraArgs
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
# 由 NSSM 调起：先把 .env 注入进程环境，再运行网关；密钥不写进服务注册表。
[void](Import-ProjectEnvironment $EnvFile)
# .env 里的 SERVER_PORT/SERVER_ADDRESS 是预约服务（8080）的配置；网关固定监听 8082 且对局域网开放，
# 避免被 Spring Boot 的 SERVER_PORT/SERVER_ADDRESS 环境变量覆盖（合并部署机 C/D 与 A 共用同一份 .env 时会遇到）。
$env:SERVER_PORT = '8082'
$env:SERVER_ADDRESS = '0.0.0.0'
$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
$jar = Join-Path $script:ProjectRoot 'seatkeeper-gateway/target/seatkeeper-gateway.jar'
if (!(Test-Path -LiteralPath $jar)) {
    throw ('通知网关 jar 不存在：' + $jar + '，请先在项目根目录执行 mvn -DskipTests package。')
}
$arguments = @('-jar', $jar)
if ($ExtraArgs) { $arguments += $ExtraArgs }
& $java @arguments
exit $LASTEXITCODE
