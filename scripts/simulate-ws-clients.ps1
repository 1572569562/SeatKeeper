#requires -Version 7.2
<#
.SYNOPSIS
    成员 6 W6 验收脚本：模拟多个客户端连网关 WebSocket，演练三个场景。

.DESCRIPTION
    场景一 isolation  —— 10 个客户端同时在线（5 个用户 A、5 个用户 B），给 A 发通知，
                         B 一条都不能收到：证明推送按会话投递、不串号。
    场景二 reconnect  —— 客户端收到通知后断开，期间再产生新通知，带 afterId 重连：
                         只补收断线期间的那一条，不重复、不丢。
    场景三 heartbeat  —— 客户端连上后不回 pong：网关应在 dead-ms 后发 4408 关闭并回收会话。

    默认连本机网关 http://127.0.0.1:8082；数据直接写 MySQL（网关只读 notification 表）。

.EXAMPLE
    ./simulate-ws-clients.ps1 -Scenario isolation            # 6 个客户端（max-per-user=3）
    ./simulate-ws-clients.ps1 -Scenario reconnect -BigUser 10001
    # 心跳演练前把网关调成"5 秒心跳 / 15 秒判死"再启动：
    #   $env:GATEWAY_WS_HEARTBEAT_MS=5000; $env:GATEWAY_WS_DEAD_MS=15000; start-gateway...
    ./simulate-ws-clients.ps1 -Scenario heartbeat -WaitSeconds 40
#>
param(
    [ValidateSet('isolation', 'reconnect', 'heartbeat')]
    [string]$Scenario = 'isolation',
    [string]$BaseUrl = 'http://127.0.0.1:8082',
    [long]$BigUser = 10001,
    [long]$OtherUser = 10002,
    [int]$Clients = 6,   # 默认 3 个用户 A + 3 个用户 B；网关 session.max-per-user=3，再多会被 4409 挤掉
    [int]$WaitSeconds = 10,
    [string]$MysqlExe = 'D:\mysql\bin\mysql.exe',
    [string]$MysqlHost = '127.0.0.1',
    [int]$MysqlPort = 3307,
    [string]$MysqlUser = 'seatkeeper',
    [string]$MysqlPassword = 'SeatKeeper_app_2026',
    [string]$MysqlDatabase = 'seatkeeper'
)

$ErrorActionPreference = 'Stop'
$script:Failures = 0
$script:AutoPong = $true
$script:Stamped = "ws-$(Get-Date -Format 'HHmmss')-$([guid]::NewGuid().ToString('N').Substring(0,4))"

function Write-Step([string]$Message) { Write-Host "==> $Message" -ForegroundColor Cyan }
function Write-Pass([string]$Message) { Write-Host "PASS $Message" -ForegroundColor Green }
function Write-Fail([string]$Message) { Write-Host "FAIL $Message" -ForegroundColor Red; $script:Failures++ }

function Invoke-Sql([string]$Sql) {
    $sqlArgs = @(
        "--host=$MysqlHost", "--port=$MysqlPort", "--user=$MysqlUser",
        "--password=$MysqlPassword", "--database=$MysqlDatabase",
        '-N', '-B', '--default-character-set=utf8mb4', '-e', $Sql
    )
    & $MysqlExe @sqlArgs 2>&1
}

function New-DrillNotification([long]$UserId, [string]$Content) {
    $id = Invoke-Sql "INSERT INTO notification(user_id, type, content, read_flag) VALUES ($UserId, 'system', '$Content', 0); SELECT LAST_INSERT_ID();"
    return [long]($id | Select-Object -Last 1)
}

function New-WsClient([long]$UserId, [string]$ClientId, [Nullable[long]]$AfterId) {
    $wsBase = $BaseUrl -replace '^http', 'ws'
    $uri = "$wsBase/ws/notifications?userId=$UserId&clientId=$ClientId"
    if ($null -ne $AfterId) { $uri += "&afterId=$AfterId" }
    $socket = [System.Net.WebSockets.ClientWebSocket]::new()
    $socket.Options.KeepAliveInterval = [TimeSpan]::Zero
    $ct = [System.Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(10))
    $socket.ConnectAsync([Uri]$uri, $ct.Token).GetAwaiter().GetResult() | Out-Null
    return [pscustomobject]@{ Chat = $socket; ClientId = $ClientId; UserId = $UserId; Frames = [System.Collections.Generic.List[object]]::new(); Buffer = [byte[]]::new(8192); Segment = $null; Sb = [System.Text.StringBuilder]::new(); Pending = $null }
}

function Receive-Frame($Client, [int]$TimeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    if ($null -eq $Client.Segment) { $Client.Segment = [ArraySegment[byte]]::new($Client.Buffer) }
    while ($true) {
        # 一次只挂一个 ReceiveAsync（挂起后不取消，避免把 ClientWebSocket 打成 Aborted）
        if ($null -eq $Client.Pending) {
            [void]$Client.Sb.Clear()
            $Client.Pending = $Client.Chat.ReceiveAsync($Client.Segment, [System.Threading.CancellationToken]::None)
        }
        if ($Client.Pending.IsCompleted) {
            $result = $null
            try {
                $result = $Client.Pending.GetAwaiter().GetResult()
            } catch [System.Net.WebSockets.WebSocketException] {
                $Client.Pending = $null
                return [pscustomobject]@{ Type = 'close'; Status = $Client.Chat.CloseStatus; Description = $_.Exception.Message; Json = $null }
            } catch [System.ObjectDisposedException] {
                $Client.Pending = $null
                return [pscustomobject]@{ Type = 'close'; Status = $Client.Chat.CloseStatus; Description = 'disposed'; Json = $null }
            }
            $Client.Pending = $null
            if ($result.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Close) {
                return [pscustomobject]@{ Type = 'close'; Status = $Client.Chat.CloseStatus; Description = $Client.Chat.CloseStatusDescription; Json = $null }
            }
            if ($result.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Binary) { return $null }
            [void]$Client.Sb.Append([System.Text.Encoding]::UTF8.GetString($Client.Buffer, 0, $result.Count))
            if (-not $result.EndOfMessage) { continue }
            $frame = [pscustomobject]@{ Type = 'text'; Status = $null; Description = $null; Json = ($Client.Sb.ToString() | ConvertFrom-Json) }
            $Client.Frames.Add($frame.Json)
            if ($script:AutoPong -and $frame.Json.type -eq 'ping') {
                Send-Json $Client ([pscustomobject]@{ type = 'pong'; ts = $frame.Json.ts })
            }
            return $frame
        }
        if ((Get-Date) -gt $deadline) { return $null }
        Start-Sleep -Milliseconds 20
    }
}

function Receive-Until($Client, [int]$TimeoutSeconds, [scriptblock]$Match) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $frame = Receive-Frame $Client 2
        if ($null -eq $frame) { continue }
        if ($frame.Type -eq 'close') { return $frame }
        if (& $Match $frame.Json) { return $frame }
    }
    return $null
}

function Send-Json($Client, $Object) {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes(($Object | ConvertTo-Json -Compress))
    $segment = [ArraySegment[byte]]::new($bytes)
    $ct = [System.Threading.CancellationToken]::None
    $Client.Chat.SendAsync($segment, [System.Net.WebSockets.WebSocketMessageType]::Text, $true, $ct).GetAwaiter().GetResult() | Out-Null
}

function Close-WsClient($Client) {
    try {
        if ($Client.Chat.State -eq [System.Net.WebSockets.WebSocketState]::Open) {
            $Client.Chat.CloseAsync([System.Net.WebSockets.WebSocketCloseStatus]::NormalClosure, 'done', [System.Threading.CancellationToken]::None).GetAwaiter().GetResult() | Out-Null
        }
    } catch { }
    $Client.Chat.Dispose()
}

function Get-Notifications([object]$Frame) {
    return @($Frame.items | ForEach-Object { [long]$_.id })
}

# ---------------------------------------------------------------- 场景一
function Test-Isolation {
    Write-Step "场景一：$Clients 个客户端同时在线，给用户 $BigUser 发 3 条，用户 $OtherUser 不应收到任何一条"
    $bigCount = [int][math]::Ceiling($Clients / 2)
    $otherCount = $Clients - $bigCount
    $wsClients = @()
    for ($i = 1; $i -le $bigCount; $i++) {
        $wsClients += New-WsClient -UserId $BigUser -ClientId "drill-a-$script:Stamped-$i" -AfterId $null
    }
    for ($i = 1; $i -le $otherCount; $i++) {
        $wsClients += New-WsClient -UserId $OtherUser -ClientId "drill-b-$script:Stamped-$i" -AfterId $null
    }
    try {
        foreach ($client in $wsClients) {
            $ready = Receive-Until $client 5 { param($f) $f.type -eq 'ready' }
            if ($null -eq $ready) { Write-Fail "客户端 $($client.ClientId) 没收到 ready" }
        }
        Write-Step "$($Clients) 个客户端已就绪，写入 3 条通知给用户 $BigUser"
        $sent = @()
        for ($i = 1; $i -le 3; $i++) { $sent += New-DrillNotification -UserId $BigUser -Content "$script:Stamped-isolation-$i" }

        $bigReceived = @()
        foreach ($client in ($wsClients | Where-Object UserId -eq $BigUser)) {
            $frame = Receive-Until $client $WaitSeconds { param($f) $f.type -eq 'notifications' -and ((Get-Notifications $f) -contains $sent[0]) }
            if ($null -eq $frame) { Write-Fail "用户 A 的 $($client.ClientId) 5 秒内没收到通知"; continue }
            if ($null -eq $frame.Json) { Write-Fail "用户 A 的 $($client.ClientId) 连接被关闭：$($frame.Status) $($frame.Description)"; continue }
            $ids = Get-Notifications $frame.Json
            $bigReceived += $ids
            if (-not (@($sent | Where-Object { $ids -contains $_ }).Count -eq 3)) {
                Write-Fail "用户 A 的 $($client.ClientId) 收到的条目不完整：$($ids -join ',')"
            }
        }
        $unique = @($bigReceived | Sort-Object -Unique)
        if (@($unique | Where-Object { $sent -contains $_ }).Count -eq 3) { Write-Pass "用户 A 的 $bigCount 个客户端都收到了这 3 条" }

        $leaks = @()
        foreach ($client in ($wsClients | Where-Object UserId -eq $OtherUser)) {
            $frame = Receive-Until $client 3 { param($f) $f.type -eq 'notifications' }
            if ($null -eq $frame) { continue }
            $leaked = @(Get-Notifications $frame.Json | Where-Object { $sent -contains $_ })
            if ($leaked.Count -gt 0) {
                $leaks += $leaked
                Write-Fail "串号：用户 B 的 $($client.ClientId) 收到了用户 A 的通知 $($leaked -join ',')"
            }
        }
        if ($leaks.Count -eq 0) { Write-Pass "用户 B 的 $otherCount 个客户端没有收到用户 A 的任何一条（不串号）" }
    } finally {
        $wsClients | ForEach-Object { Close-WsClient $_ }
    }
}

# ---------------------------------------------------------------- 场景二
function Test-Reconnect {
    Write-Step "场景二：客户端收一条→断开→期间再来一条→带 afterId 重连，只补断线期间那条"
    $clientId = "drill-r-$script:Stamped"
    $first = New-WsClient -UserId $BigUser -ClientId $clientId -AfterId 0
    try {
        $ready = Receive-Until $first 5 { param($f) $f.type -eq 'ready' }
        if ($null -eq $ready) { Write-Fail "首次连接没收到 ready" }
        $id1 = [long](New-DrillNotification -UserId $BigUser -Content "$script:Stamped-reconnect-1")
        $frame1 = Receive-Until $first $WaitSeconds { param($f) $f.type -eq 'notifications' -and ((Get-Notifications $f) -contains $id1) }
        if ($null -eq $frame1) { Write-Fail "断线前没收到通知 $id1" } else { Write-Pass "断线前收到通知 $id1" }
    } finally {
        Close-WsClient $first
    }

    Start-Sleep -Milliseconds 500
    $id2 = [long](New-DrillNotification -UserId $BigUser -Content "$script:Stamped-reconnect-2")
    Write-Step "断线期间产生通知 $id2，带 afterId=$id1 重连"

    $second = New-WsClient -UserId $BigUser -ClientId $clientId -AfterId $id1
    try {
        $ready = Receive-Until $second 5 { param($f) $f.type -eq 'ready' }
        if ($null -eq $ready) {
            Write-Fail "重连没收到 ready"
        } else {
            if ([long]$ready.Json.afterId -lt $id1) { Write-Fail "重连后游标 $($ready.Json.afterId) 小于断点 $id1" }
            else { Write-Pass "重连成功，ready.afterId=$($ready.Json.afterId) ≥ $id1" }
        }
        $frame = Receive-Until $second $WaitSeconds { param($f) $f.type -eq 'notifications' -and ((Get-Notifications $f) -contains $id2) }
        if ($null -eq $frame) {
            Write-Fail "断线期间的 $id2 没有补发"
        } else {
            $ids = Get-Notifications $frame.Json
            if ($ids -contains $id1) { Write-Fail "重复推送了已确认的 $id1（$($ids -join ',')）" }
            else { Write-Pass "补收到 $($ids -join ',')，未重复 $id1" }
        }
        Send-Json $second ([pscustomobject]@{ type = 'ack'; lastConfirmedId = $id2 })
        Start-Sleep -Milliseconds 300
    } finally {
        Close-WsClient $second
    }
}

# ---------------------------------------------------------------- 场景三
function Test-Heartbeat {
    Write-Step "场景三：连上后不回 pong，等待网关判死（验证 4408 关闭 + 会话回收）"
    $script:AutoPong = $false
    $client = New-WsClient -UserId $BigUser -ClientId "drill-h-$script:Stamped" -AfterId $null
    $started = Get-Date
    try {
        $ready = Receive-Until $client 5 { param($f) $f.type -eq 'ready' }
        if ($null -eq $ready) { Write-Fail "没收到 ready" }
        $closed = Receive-Until $client $WaitSeconds { param($f) $false }
        $elapsed = [int]((Get-Date) - $started).TotalSeconds
        if ($null -ne $closed -and $closed.Type -eq 'close') {
            $code = if ($null -ne $closed.Status) { [int]$closed.Status } else { 0 }
            if ($code -eq 4408) { Write-Pass "网关在 ${elapsed}s 后以 4408 关闭了静默连接" }
            else { Write-Fail "关闭码是 $code，期望 4408（$($closed.Description)）" }
        } else {
            Write-Fail "等待 ${WaitSeconds}s 连接仍未被判死（检查网关 dead-ms 是否大于等待时间）"
        }
    } finally {
        $script:AutoPong = $true
        Close-WsClient $client
    }
}

Write-Step "网关 $BaseUrl，标记 $script:Stamped"
switch ($Scenario) {
    'isolation' { Test-Isolation }
    'reconnect' { Test-Reconnect }
    'heartbeat' { Test-Heartbeat }
}

if ($script:Failures -gt 0) {
    Write-Host "`n结论：$script:Failures 项失败" -ForegroundColor Red
    exit 1
}
Write-Host "`n结论：全部通过" -ForegroundColor Green
exit 0
