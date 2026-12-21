#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$EnvFile,
    [switch]$NoBuild,
    [int]$TimeoutSeconds = 180
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
$resolvedEnv = Import-ProjectEnvironment $EnvFile
$projectEnv = if ($resolvedEnv) { $resolvedEnv } else { Join-Path $script:ProjectRoot '.env' }
if (!(Test-Path -LiteralPath $projectEnv)) {
    throw ('缺少环境文件：' + $projectEnv + '，请先 Copy-Item .env.example .env 并填写密码后重试。')
}
$docker = (Get-Command docker -ErrorAction Stop).Source
$composeFile = Join-Path $script:ProjectRoot 'deploy/compose.yml'
$composeArgs = @('compose', '--env-file', $projectEnv, '-f', $composeFile, 'up', '-d')
if (!$NoBuild) { $composeArgs += '--build' }
& $docker @composeArgs
if ($LASTEXITCODE -ne 0) { throw 'docker compose up 失败：请确认 Docker Desktop 已启动，且 .env 中密码/INTERNAL_TOKEN 已填写。' }

$port = if ($env:SERVICE_PORT) { [int]$env:SERVICE_PORT } else { 8080 }
$hostName = if ($env:SERVICE_BIND -and $env:SERVICE_BIND -notin @('0.0.0.0', '::')) { $env:SERVICE_BIND } else { '127.0.0.1' }
$url = 'http://{0}:{1}/api/v1/health' -f $hostName, $port
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$ready = $false
while ((Get-Date) -lt $deadline) {
    try {
        $health = Invoke-RestMethod -Uri $url -TimeoutSec 3
        if ($health.code -eq 'OK') { $ready = $true; break }
    } catch { }
    Start-Sleep -Seconds 3
}
if (!$ready) {
    & $docker compose --env-file $projectEnv -f $composeFile ps
    throw ('预约服务在 ' + $TimeoutSeconds + ' 秒内未就绪：' + $url + '；请执行 docker compose --env-file .env -f deploy/compose.yml logs service 查看日志。')
}
$mysqlPort = if ($env:MYSQL_PORT) { $env:MYSQL_PORT } else { 3307 }
Write-Output ('机器 A 已启动：' + $url)
Write-Output ('数据库：127.0.0.1:' + $mysqlPort + '（仅本机可访问）')
Write-Output '查看状态：docker compose --env-file .env -f deploy/compose.yml ps'
Write-Output '查看日志：docker compose --env-file .env -f deploy/compose.yml logs -f service'
