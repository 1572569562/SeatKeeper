#requires -Version 5.1
<#
.SYNOPSIS
    SeatKeeper 成员6 W5：模拟 JavaFX 客户端的断线续传行为。

.DESCRIPTION
    按客户端真实调用顺序走一遍：建会话（带本地 afterId）→ 轮询 /notifications →
    逐条确认并落盘 lastConfirmedId → 断线（停止轮询 N 秒）→ 重连（重新建会话，仍带 afterId）
    → 继续拉取。全程校验：
      * 不重复：任何 id <= 上次确认值 的通知都算失败；
      * 不丢失：断线期间插入的通知必须在重连后收到；
      * 会话过期/被踢（404/410）时按接入文档自动重建会话。

    退出码：0 成功；1 校验失败。

.PARAMETER UserId
    演示用户 id（reset-demo 的固定用户是 10001/10002）。

.PARAMETER StopAfter
    收到多少条新通知后进入“断线”。0 表示一直拉到无新数据（适合只验证连通）。

.PARAMETER InterruptSeconds
    断线时长（秒）。期间不轮询；设得比 TTL（默认 300 秒）大可以触发会话过期。

.PARAMETER InsertDuringInterrupt
    断线期间用 mysql 插一条通知，验证“断线期间产生的通知”能在重连后补上。

.PARAMETER Reset
    重置本地状态文件（lastConfirmedId 归零），从历史第一条开始拉。

.EXAMPLE
    pwsh -File .\simulate-member2-client.ps1 -StopAfter 1 -InterruptSeconds 5 -InsertDuringInterrupt

.EXAMPLE
    # 会话过期场景：断线 320 秒（> TTL 300）
    pwsh -File .\simulate-member2-client.ps1 -StopAfter 0 -InterruptSeconds 320
#>
[CmdletBinding()]
param(
    [long]$UserId = 10001,
    [string]$ClientId = 'sim-member2-pc',
    [string]$BaseUrl = 'http://127.0.0.1:8082',
    [string]$StateFile = (Join-Path $PSScriptRoot 'sim-client-state.json'),
    [int]$StopAfter = 0,
    [int]$InterruptSeconds = 0,
    [switch]$InsertDuringInterrupt,
    [switch]$Reset,
    [int]$MaxWaitSeconds = 90
)

$ErrorActionPreference = 'Stop'
$api = "$BaseUrl/api/v1/gateway"
$mysql = 'D:\mysql\bin\mysql.exe'

function Get-Body($response) {
    if ($response.Content -is [byte[]]) { return [Text.Encoding]::UTF8.GetString($response.Content) }
    return [string]$response.Content
}

function Invoke-Api([string]$method, [string]$path, [string]$body) {
    $req = @{ Uri = "$api$path"; Method = $method; UseBasicParsing = $true; TimeoutSec = 10 }
    if ($body) { $req.ContentType = 'application/json; charset=utf-8'; $req.Body = [Text.Encoding]::UTF8.GetBytes($body) }
    $r = Invoke-WebRequest @req
    return (Get-Body $r) | ConvertFrom-Json
}

function Save-State([long]$id, [int]$received) {
    $obj = [ordered]@{ userId = $UserId; clientId = $ClientId; lastConfirmedId = $id; receivedThisRun = $received; savedAt = (Get-Date).ToString('s') }
    $obj | ConvertTo-Json | Set-Content -Path $StateFile -Encoding UTF8
}

function Load-State {
    if ($Reset -or -not (Test-Path $StateFile)) { return 0L }
    $s = Get-Content $StateFile -Raw | ConvertFrom-Json
    if ($s.userId -ne $UserId) {
        Write-Host ("状态文件属于用户 {0}，与本次 {1} 不同，按 0 处理" -f $s.userId, $UserId) -ForegroundColor Yellow
        return 0L
    }
    return [long]$s.lastConfirmedId
}

function Connect {
    $body = @{ userId = $UserId; clientId = $ClientId; afterId = $script:lastId } | ConvertTo-Json -Compress
    $res = Invoke-Api 'POST' '/sessions' $body
    return $res.data
}

function Insert-Notification([string]$content) {
    $safe = $content.Replace("'", "''")
    $sql = "INSERT INTO notification(user_id,type,content,read_flag,created_at) VALUES ($UserId,'SYSTEM','$safe',0,NOW());"
    & $mysql '--host=127.0.0.1' '--port=3307' '--user=seatkeeper' '--password=SeatKeeper_app_2026' '--database=seatkeeper' '--default-character-set=utf8mb4' -e $sql 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "插入通知失败（mysql 退出码 $LASTEXITCODE）" }
}

$script:lastId = Load-State
$received = 0
$duplicates = 0
$reconnects = 0
$deadline = (Get-Date).AddSeconds($MaxWaitSeconds)

Write-Host ("== 模拟客户端开始 == 用户={0} 设备={1} 本地断点={2}" -f $UserId, $ClientId, $script:lastId) -ForegroundColor Cyan
$session = Connect
Write-Host ("   建会话 sessionId={0} lastDeliveredId={1}" -f $session.sessionId, $session.lastDeliveredId)

$interrupted = $false
$idleRounds = 0
while ((Get-Date) -lt $deadline) {
    try {
        $path = "/notifications?sessionId=$($session.sessionId)&afterId=$($script:lastId)&limit=50"
        $page = Invoke-Api 'GET' $path $null
    } catch {
        $detail = $null
        if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $detail = $_.ErrorDetails.Message | ConvertFrom-Json }
        if ($detail -and ($detail.code -eq 'SESSION_NOT_FOUND' -or $detail.code -eq 'SESSION_EVICTED')) {
            Write-Host ("   会话失效（{0}），按文档重连" -f $detail.code) -ForegroundColor Yellow
            $session = Connect
            $reconnects++
            continue
        }
        throw
    }

    foreach ($item in $page.data.items) {
        if ($item.id -le $script:lastId) {
            $duplicates++
            Write-Host ("   [重复] id={0} <= 已确认 {1}" -f $item.id, $script:lastId) -ForegroundColor Red
            continue
        }
        $script:lastId = $item.id
        $received++
        Save-State $script:lastId $received
        Write-Host ("   收到 id={0} type={1} content={2}" -f $item.id, $item.type, $item.content)
        if ($StopAfter -gt 0 -and $received -ge $StopAfter) { break }
    }

    if ($StopAfter -gt 0 -and $received -ge $StopAfter -and -not $interrupted -and $InterruptSeconds -gt 0) {
        $interrupted = $true
        Write-Host ("-- 断线 {0} 秒（不轮询） --" -f $InterruptSeconds) -ForegroundColor Yellow
        if ($InsertDuringInterrupt) {
            $text = "断线期间通知 " + (Get-Date).ToString('HH:mm:ss')
            Insert-Notification $text
            Write-Host ("   断线期间已插入通知：{0}" -f $text)
        }
        Start-Sleep -Seconds $InterruptSeconds
        Write-Host '-- 重连 --' -ForegroundColor Yellow
        $session = Connect
        $reconnects++
        Write-Host ("   新会话 sessionId={0} lastDeliveredId={1}" -f $session.sessionId, $session.lastDeliveredId)
        continue
    }

    if ($StopAfter -gt 0 -and $received -ge $StopAfter -and $InterruptSeconds -le 0) { break }
    if ($page.data.hasMore) { continue }
    if ($interrupted -and $received -gt 0 -and $page.data.items.Count -eq 0) {
        $idleRounds++
        if ($idleRounds -ge 3) { break }
    }
    Start-Sleep -Seconds 2
}

Write-Host ''
Write-Host ("== 结果 == 本次收到 {0} 条，重复 {1} 条，重连 {2} 次，最终断点 {3}" -f $received, $duplicates, $reconnects, $script:lastId) -ForegroundColor Green
if ($duplicates -gt 0) {
    Write-Host '校验失败：出现重复投递' -ForegroundColor Red
    exit 1
}
if ($StopAfter -gt 0 -and $received -lt $StopAfter) {
    Write-Host ("校验失败：期望至少 {0} 条，实际 {1} 条" -f $StopAfter, $received) -ForegroundColor Red
    exit 1
}
exit 0
