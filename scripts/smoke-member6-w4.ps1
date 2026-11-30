#requires -Version 5.1
<#
.SYNOPSIS
    W4 端到端冒烟：网关建会话 → 轮询投递 → 客户端确认 → 不再重复投递。

.DESCRIPTION
    前提：MySQL(3307)、预约服务(8080)、通知网关(8082) 均已启动，
    且库里至少有一条属于 -UserId 的 notification（可先跑 scripts/reset-demo.ps1）。

.PARAMETER GatewayBase
    网关地址，默认本机 8082。

.PARAMETER UserId
    演示数据里的用户 id（reset-demo 后是 10001）。

.PARAMETER SkipInsert
    跳过插入测试通知，只验证已有积压（默认会插一条）。

.EXAMPLE
    pwsh -File .\scripts\smoke-member6-w4.ps1
#>
[CmdletBinding()]
param(
    [string]$GatewayBase = 'http://127.0.0.1:8082',
    [long]$UserId = 10001,
    [switch]$SkipInsert,
    [string]$MysqlBin = 'D:/mysql/bin'
)

$ErrorActionPreference = 'Stop'
$script:failures = 0

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if ($Condition) {
        Write-Host "  [PASS] $Message" -ForegroundColor Green
    } else {
        Write-Host "  [FAIL] $Message" -ForegroundColor Red
        $script:failures++
    }
}

Write-Host "== W4 网关冒烟 ==" -ForegroundColor Cyan
Write-Host "gateway=$GatewayBase userId=$UserId"

# 0. 健康检查
try {
    $health = Invoke-RestMethod -Uri "$GatewayBase/actuator/health" -TimeoutSec 5
    Assert-True ($health.status -eq 'UP') "网关健康检查 UP"
} catch {
    Write-Host "  [FAIL] 网关不可用：$($_.Exception.Message)" -ForegroundColor Red
    exit 1
}

# 1. 可选：插一条测试通知
if (-not $SkipInsert) {
    $mysql = Join-Path $MysqlBin 'mysql.exe'
    if (-not (Test-Path $mysql)) {
        Write-Host "  [FAIL] 找不到 mysql.exe：$mysql" -ForegroundColor Red
        exit 1
    }
    $content = "W4 冒烟通知 $(Get-Date -Format 'HH:mm:ss')"
    $sql = "INSERT INTO notification (user_id, type, content, read_flag, created_at) VALUES ($UserId, 'SYSTEM', '$content', 0, NOW());"
    $env:MYSQL_PWD = 'SeatKeeper_app_2026'
    & $mysql -h 127.0.0.1 -P 3307 -u seatkeeper seatkeeper -e $sql 2>$null
    Assert-True ($LASTEXITCODE -eq 0) "已插入测试通知：$content"
}

# 2. 建会话（每次用唯一 clientId，确保从 0 补拉，不受上一次运行影响）
$runTag = Get-Date -Format 'HHmmss'
$sessionBody = @{ userId = $UserId; clientId = "smoke-w4-$runTag" } | ConvertTo-Json
$created = Invoke-RestMethod -Method Post -Uri "$GatewayBase/api/v1/gateway/sessions" `
    -ContentType 'application/json' -Body $sessionBody -TimeoutSec 5
$sessionId = $created.data.sessionId
Assert-True (-not [string]::IsNullOrWhiteSpace($sessionId)) "建会话成功 sessionId=$sessionId"

# 3. 等一轮轮询（默认 2 秒）
Start-Sleep -Seconds 3

# 4. 拉取
$page = Invoke-RestMethod -Uri "$GatewayBase/api/v1/gateway/notifications?sessionId=$sessionId&afterId=0&limit=50" -TimeoutSec 5
$items = @($page.data.items)
Assert-True ($items.Count -gt 0) "投递到客户端：$($items.Count) 条"
if ($items.Count -gt 0) {
    Write-Host "      第一条：id=$($items[0].id) type=$($items[0].type) content=$($items[0].content)" -ForegroundColor DarkGray
}
$lastId = [long]$page.data.lastId
Assert-True ($lastId -gt 0) "游标推进到 $lastId"

# 5. 确认后再拉，不应重复投递
$again = Invoke-RestMethod -Uri "$GatewayBase/api/v1/gateway/notifications?sessionId=$sessionId&afterId=$lastId&limit=50" -TimeoutSec 5
Assert-True (@($again.data.items).Count -eq 0) "确认后不重复投递"

# 6. 会话状态可查
$status = Invoke-RestMethod -Uri "$GatewayBase/api/v1/gateway/sessions/$sessionId" -TimeoutSec 5
Assert-True ($status.data.lastDeliveredId -eq $lastId) "会话状态 lastDeliveredId=$lastId"

Write-Host ""
if ($script:failures -eq 0) {
    Write-Host "W4 SMOKE PASS" -ForegroundColor Green
    exit 0
} else {
    Write-Host "W4 SMOKE FAILED ($script:failures 项)" -ForegroundColor Red
    exit 1
}
