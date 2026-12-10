#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [ValidateSet('Native', 'Docker', 'Wsl')][string]$Mode = 'Native',
    [string]$EnvFile,
    [string]$MysqlBin,
    [string]$WslDistro = 'Ubuntu',
    [string]$Database = 'seatkeeper',
    [string]$StudentNo = '20230101',
    [string]$JavaHome = $env:JAVA_HOME,
    [ValidateSet('All', 'D1', 'D2', 'D3', 'D4')][string]$Case = 'All',
    [int]$WaitSeconds = 120,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
[void](Import-ProjectEnvironment $EnvFile)
$projectRoot = $script:ProjectRoot
$workDir = Join-Path $env:TEMP 'seatkeeper-drill'
New-Item -ItemType Directory -Force -Path $workDir | Out-Null

$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
$version = (& $java --version) -join "`n"
if ($LASTEXITCODE -ne 0 -or $version -notmatch '^(?:java|openjdk) 17(?:\.| )') {
    throw '本项目统一使用JDK17，请通过 -JavaHome 指定JDK17目录。'
}
$guardianJar = Join-Path $projectRoot 'seatkeeper-guardian/target/seatkeeper-guardian.jar'
$serviceJar = Join-Path $projectRoot 'seatkeeper-service/target/seatkeeper-service-1.0.0-SNAPSHOT.jar'
if (-not $SkipBuild) {
    Write-Host '构建守护节点与服务 jar ...'
    Push-Location $projectRoot
    try {
        & mvn -B -ntp -q -DskipTests -pl seatkeeper-guardian,seatkeeper-service -am package
        if ($LASTEXITCODE -ne 0) { throw '构建失败。' }
    } finally { Pop-Location }
}
foreach ($jar in @($guardianJar, $serviceJar)) {
    if (!(Test-Path -LiteralPath $jar)) { throw ("jar 不存在：" + $jar + '，请先 mvn package。') }
}
if (-not $env:INTERNAL_TOKEN) { $env:INTERNAL_TOKEN = 'dev-internal-token-change-me' }
Assert-DedicatedDatabase $Database

$script:failures = 0
$script:checks = [Collections.Generic.List[object]]::new()
$script:createdReservations = [Collections.Generic.List[long]]::new()
$script:createdSeats = [Collections.Generic.List[long]]::new()
$script:createdUsers = [Collections.Generic.List[long]]::new()
$script:userId = 0
$script:originalScore = 0

# 记录一条检查结果，失败计数，最后统一退出码。
function Check {
    param([string]$Name, [bool]$Ok, [string]$Detail = '')
    $script:checks.Add([pscustomobject]@{ Name = $Name; Ok = $Ok; Detail = $Detail })
    if ($Ok) { Write-Host ("  PASS  {0} {1}" -f $Name, $Detail) }
    else { $script:failures++; Write-Host ("  FAIL  {0} {1}" -f $Name, $Detail) -ForegroundColor Red }
}

# 统一执行 SQL：Wsl 模式走 wsl 里的 mysql 客户端，其余走成员4的共用连接层。
function Invoke-Sql {
    param([string]$Text)
    $prefix = "SET time_zone = '+08:00';`n"
    if ($Mode -eq 'Wsl') {
        $arguments = @('-d', $WslDistro, '-u', 'root', '--', 'mysql', '--batch', '--skip-column-names',
            '--default-character-set=utf8mb4', '-D', $Database, '-e', ($prefix + $Text))
        $output = & wsl.exe @arguments 2>&1
        if ($LASTEXITCODE -ne 0) { throw ('WslSqlFailed: ' + ($output -join ' ')) }
        return ($output -join "`n")
    }
    $connection = New-MySqlConnection $Mode $Database '127.0.0.1' 0 $null $MysqlBin $EnvFile
    return Invoke-MySqlProcess $connection -Tool mysql -ToolArguments @('--batch', '--skip-column-names') -InputText ($prefix + $Text)
}

# 取单个标量值。
function Get-SqlScalar {
    param([string]$Text)
    return ((Invoke-Sql $Text) -split "`n" | Where-Object { $_.Trim() } | Select-Object -First 1).Trim()
}

# 调服务接口，4xx 不抛异常。
function Invoke-Api {
    param([string]$Method, [string]$Path, $Body, [string]$Token)
    $headers = @{}
    if ($Token) { $headers['Authorization'] = "Bearer $Token" }
    $request = @{ Method = $Method; Uri = ($BaseUrl + $Path); Headers = $headers; SkipHttpErrorCheck = $true; TimeoutSec = 5 }
    if ($null -ne $Body) {
        $request['Body'] = ($Body | ConvertTo-Json -Compress)
        $request['ContentType'] = 'application/json; charset=utf-8'
    }
    $response = Invoke-WebRequest @request
    $parsed = $null
    try { $parsed = $response.Content | ConvertFrom-Json } catch { }
    return [pscustomobject]@{ Status = [int]$response.StatusCode; Body = $parsed }
}

# 等健康检查恢复。
function Wait-Health {
    param([int]$TimeoutSeconds = 60)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        try {
            $r = Invoke-Api 'GET' '/api/v1/health' $null $null
            if ($r.Status -eq 200 -and $r.Body.data.database -eq 'UP') { return $true }
        } catch { }
        Start-Sleep -Milliseconds 800
    } while ((Get-Date) -lt $deadline)
    return $false
}

# 按端口找服务进程，找不到返回 0。
function Get-ServicePid {
    $line = (netstat -ano | Select-String -Pattern ':8080\s+.*LISTENING' | Select-Object -First 1)
    if ($line -and $line.Line -match '\s+(\d+)\s*$') { return [int]$Matches[1] }
    return 0
}

# 启动服务并等它健康；返回进程对象。
function Start-ServiceProcess {
    $out = Join-Path $workDir 'service.out.log'
    $err = Join-Path $workDir 'service.err.log'
    $process = Start-Process -FilePath $java -ArgumentList @('-jar', $serviceJar, '--spring.profiles.active=demo') `
        -PassThru -WindowStyle Hidden -RedirectStandardOutput $out -RedirectStandardError $err
    if (-not (Wait-Health 60)) { throw '服务 60 秒内没有恢复健康，请查看 ' + $err }
    return $process
}

# 启动守护节点；可覆盖 Token 用于演练 D4。
function Start-Guardian {
    param([string]$Token, [int]$IntervalSeconds = 5, [string]$Tag = 'guardian')
    $out = Join-Path $workDir ($Tag + '.out.log')
    $err = Join-Path $workDir ($Tag + '.err.log')
    $arguments = @('-jar', $guardianJar, "--base-url=$BaseUrl", "--interval=$IntervalSeconds")
    if ($Token) { $arguments += "--token=$Token" }
    return Start-Process -FilePath $java -ArgumentList $arguments -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput $out -RedirectStandardError $err
}

# 等日志出现指定正则。
function Wait-Log {
    param([string]$File, [string]$Pattern, [int]$TimeoutSeconds = 30)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        if (Test-Path $File) {
            # 日志文件被 java 进程以独占方式打开，必须用 FileShare.ReadWrite 读，否则直接报占用。
            $stream = $null
            try {
                $stream = [IO.File]::Open($File, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
                $reader = [IO.StreamReader]::new($stream, [Text.Encoding]::UTF8)
                $text = $reader.ReadToEnd()
                $reader.Dispose()
                if ($text -match $Pattern) { return $text }
            } catch {
                # 文件正在被替换或刚创建，下一轮再试。
            } finally {
                if ($stream) { $stream.Dispose() }
            }
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    return $null
}

# 造 N 条「超期未签到」预约：一次 SQL 批量写入，避免 N 次进程启动把演练拖成几分钟。
function New-ExpiredReservations {
    param([int]$Count)
    $slot = (Invoke-Sql "SELECT id, DATE_FORMAT(start_time, '%Y-%m-%d %H:%i:%s'), DATE_FORMAT(end_time, '%Y-%m-%d %H:%i:%s') FROM slot WHERE start_time > DATE_ADD(NOW(), INTERVAL 1 HOUR) ORDER BY start_time LIMIT 1").Trim()
    if (-not $slot) { throw '没有可用时段，请先执行 scripts/reset-demo.ps1。' }
    $slotId, $slotStart, $slotEnd = $slot -split "`t"
    $stamp = Get-Date -Format 'HHmmssfff'
    $userValues = [Collections.Generic.List[string]]::new()
    $seatValues = [Collections.Generic.List[string]]::new()
    for ($i = 0; $i -lt $Count; $i++) {
        # 每条预约用独立演练账号：reservation 有 (user_id, slot_start) 活跃唯一索引，同一用户同一时段只能有一条。
        $studentNo = 'DRILL' + $stamp + $i
        $userValues.Add(("('{0}', '演练用户', 'LOGIN_DISABLED_DRILL', 'STUDENT', 'ACTIVE')" -f $studentNo))
        # 座位号由学号派生（前面加 D），后面用 JOIN 直接配对，省掉逐条查 id。
        $seatValues.Add(("('DRILL', 9, 'D{0}', 'AVAILABLE')" -f $studentNo))
    }
    $sql = @"
INSERT INTO app_user (student_no, name, password_hash, role, status) VALUES
$($userValues -join ",`n");
INSERT INTO credit (user_id, score, restricted_until, version)
SELECT id, 100, NULL, 0 FROM app_user WHERE student_no LIKE 'DRILL$stamp%';
INSERT INTO seat (room, floor, seat_no, status) VALUES
$($seatValues -join ",`n");
INSERT INTO reservation (user_id, seat_id, slot_start, slot_end, status, check_in_deadline, version)
SELECT u.id, s.id, '$slotStart', '$slotEnd', 'RESERVED', DATE_SUB(NOW(), INTERVAL 5 MINUTE), 0
FROM app_user u JOIN seat s ON s.seat_no = CONCAT('D', u.student_no)
WHERE u.student_no LIKE 'DRILL$stamp%';
"@
    $null = Invoke-Sql $sql
    foreach ($row in ((Invoke-Sql ("SELECT id FROM app_user WHERE student_no LIKE 'DRILL{0}%'" -f $stamp)) -split "`n")) {
        if ($row.Trim()) { $script:createdUsers.Add([long]$row.Trim()) }
    }
    foreach ($row in ((Invoke-Sql ("SELECT id FROM seat WHERE seat_no LIKE 'DDRILL{0}%'" -f $stamp)) -split "`n")) {
        if ($row.Trim()) { $script:createdSeats.Add([long]$row.Trim()) }
    }
    $ids = [Collections.Generic.List[long]]::new()
    foreach ($row in ((Invoke-Sql ("SELECT r.id FROM reservation r JOIN seat s ON s.id = r.seat_id WHERE s.seat_no LIKE 'DDRILL{0}%'" -f $stamp)) -split "`n")) {
        if ($row.Trim()) { $ids.Add([long]$row.Trim()) }
    }
    foreach ($id in $ids) { $script:createdReservations.Add($id) }
    return $ids
}

# 清理本次造的数据并恢复信用分，保证演练可重复执行。
function Remove-DrillData {
    Write-Host '    清理 notification ...'
    # 按座位反查预约再删，避免个别预约 id 没记上导致外键残留；每步单独 try，别把原始错误盖掉。
    if ($script:createdUsers.Count -gt 0) {
        $users = $script:createdUsers -join ','
        try { $null = Invoke-Sql ("DELETE FROM notification WHERE user_id IN ({0});" -f $users) } catch { Write-Warning ('清理 notification 失败：' + $_.Exception.Message) }
    }
    Write-Host '    清理 credit_log / reservation ...'
    if ($script:createdSeats.Count -gt 0) {
        $seats = $script:createdSeats -join ','
        try { $null = Invoke-Sql ("DELETE FROM credit_log WHERE reservation_id IN (SELECT id FROM reservation WHERE seat_id IN ({0}));" -f $seats) } catch { Write-Warning ('清理 credit_log 失败：' + $_.Exception.Message) }
        try { $null = Invoke-Sql ("DELETE FROM reservation WHERE seat_id IN ({0});" -f $seats) } catch { Write-Warning ('清理 reservation 失败：' + $_.Exception.Message) }
    }
    if ($script:createdUsers.Count -gt 0) {
        $users = $script:createdUsers -join ','
        Write-Host '    清理 credit / app_user ...'
        try { $null = Invoke-Sql ("DELETE FROM credit WHERE user_id IN ({0});" -f $users) } catch { Write-Warning ('清理 credit 失败：' + $_.Exception.Message) }
        try { $null = Invoke-Sql ("DELETE FROM app_user WHERE id IN ({0});" -f $users) } catch { Write-Warning ('清理 app_user 失败：' + $_.Exception.Message) }
    }
    if ($script:createdSeats.Count -gt 0) {
        $seats = $script:createdSeats -join ','
        Write-Host '    清理 seat ...'
        try { $null = Invoke-Sql ("DELETE FROM seat WHERE id IN ({0});" -f $seats) } catch { Write-Warning ('清理 seat 失败：' + $_.Exception.Message) }
    }
    if ($script:userId -gt 0) {
        try { $null = Invoke-Sql ("UPDATE credit SET score = {0}, version = version + 1 WHERE user_id = {1};" -f $script:originalScore, $script:userId) } catch { Write-Warning ('恢复信用失败：' + $_.Exception.Message) }
    }
}

Write-Host '== 成员5 守护节点故障演练 =='
Write-Host ("服务 {0}；库模式 {1}；停服务/停守护时长 {2}s；用例 {3}" -f $BaseUrl, $Mode, $WaitSeconds, $Case)
$healthOk = Wait-Health 20
if (-not $healthOk) { throw '服务未就绪：请先用 scripts/start-service.ps1 起服务。' }
$demoPassword = if ($env:DEMO_PASSWORD) { $env:DEMO_PASSWORD } else { 'Demo@123456' }
$login = Invoke-Api 'POST' '/api/v1/auth/login' @{ studentNo = $StudentNo; password = $demoPassword } $null
if ($login.Status -ne 200) { throw ('登录失败：' + $login.Status) }
$script:userId = [long](Get-SqlScalar ("SELECT id FROM app_user WHERE student_no = '{0}'" -f $StudentNo))
$script:originalScore = [int](Get-SqlScalar ("SELECT score FROM credit WHERE user_id = {0}" -f $script:userId))

$guardian = $null
try {
    if ($Case -in @('All', 'D1')) {
        Write-Host "`n--- D1 停服务 2 分钟：守护不崩、退避重试、恢复补跑 ---"
        $guardian = Start-Guardian -Tag 'd1'
        $roundText = Wait-Log (Join-Path $workDir 'd1.out.log') 'event=round' 15
        Check 'D1-guardian-round' ([bool]$roundText) '首轮已跑'
        $pidBefore = $guardian.Id
        $servicePid = Get-ServicePid
        Check 'D1-service-found' ($servicePid -gt 0) ("pid=" + $servicePid)
        if ($servicePid -gt 0) { Stop-Process -Id $servicePid -Force }
        $expiredIds = New-ExpiredReservations -Count 1
        Start-Sleep -Seconds $WaitSeconds
        Check 'D1-guardian-alive' (-not $guardian.HasExited) ("pid=" + $pidBefore)
        $backoffText = Wait-Log (Join-Path $workDir 'd1.out.log') 'event=backoff' 20
        Check 'D1-backoff-logged' ([bool]$backoffText) '日志含 event=backoff'
        $null = Start-ServiceProcess
        $deadline = (Get-Date).AddSeconds(120)
        $done = $false
        do {
            $status = Get-SqlScalar ("SELECT status FROM reservation WHERE id = {0}" -f $expiredIds[0])
            if ($status -eq 'EXPIRED') { $done = $true; break }
            Start-Sleep -Seconds 3
        } while ((Get-Date) -lt $deadline)
        Check 'D1-catchup-120s' $done '恢复后 120 秒内补跑成功'
        $logCount = [int](Get-SqlScalar ("SELECT COUNT(*) FROM credit_log WHERE reservation_id = {0} AND reason = 'NO_SHOW'" -f $expiredIds[0]))
        Check 'D1-credit-once' ($logCount -eq 1) ("count=" + $logCount)
        Write-Host '  D1 校验完成'
        if ($guardian -and -not $guardian.HasExited) { Stop-Process -Id $guardian.Id -Force; $guardian = $null }
    }

    if ($Case -in @('All', 'D2')) {
        Write-Host "`n--- D2 停守护本身：期间积累过期预约，启动后补跑 ---"
        if ($guardian -and -not $guardian.HasExited) { Stop-Process -Id $guardian.Id -Force; $guardian = $null }
        $ids = New-ExpiredReservations -Count 3
        Start-Sleep -Seconds $WaitSeconds
        $started = Get-Date
        $guardian = Start-Guardian -Tag 'd2'
        $deadline = (Get-Date).AddSeconds(90)
        $allDone = $false
        do {
            $remaining = [int](Get-SqlScalar ("SELECT COUNT(*) FROM reservation WHERE id IN ({0}) AND status = 'RESERVED'" -f ($ids -join ',')))
            if ($remaining -eq 0) { $allDone = $true; break }
            Start-Sleep -Seconds 2
        } while ((Get-Date) -lt $deadline)
        $catchupSeconds = [int]((Get-Date) - $started).TotalSeconds
        Check 'D2-catchup-90s' $allDone ("耗时 {0}s" -f $catchupSeconds)
        $logCounts = [int](Get-SqlScalar ("SELECT COUNT(*) FROM credit_log WHERE reservation_id IN ({0}) AND reason = 'NO_SHOW'" -f ($ids -join ',')))
        Check 'D2-credit-three' ($logCounts -eq 3) ("count=" + $logCounts)
        if ($guardian -and -not $guardian.HasExited) { Stop-Process -Id $guardian.Id -Force; $guardian = $null }
    }

    if ($Case -in @('All', 'D3')) {
        Write-Host "`n--- D3 100 条过期预约：单轮批处理耗时 ---"
        $ids = New-ExpiredReservations -Count 100
        $sw = [Diagnostics.Stopwatch]::StartNew()
        $out = & $java -jar $guardianJar --once "--base-url=$BaseUrl" 2>&1 | Out-String
        $onceCode = $LASTEXITCODE
        $sw.Stop()
        $elapsed = [int]$sw.Elapsed.TotalSeconds
        Check 'D3-once-exit' ($onceCode -eq 0) ("exit=" + $onceCode)
        $expiredCount = [int](Get-SqlScalar ("SELECT COUNT(*) FROM reservation WHERE id IN ({0}) AND status = 'EXPIRED'" -f ($ids -join ',')))
        Check 'D3-all-expired' ($expiredCount -eq 100) ("expired=" + $expiredCount)
        Check 'D3-under-5s' ($elapsed -lt 5) ("{0}s" -f $elapsed)
        if ($out -match 'duration_ms=(\d+)') { Write-Host ("      单轮耗时 duration_ms=" + $Matches[1]) }
    }

    if ($Case -in @('All', 'D4')) {
        Write-Host "`n--- D4 错误 Token：不刷屏、不写数据、改回自愈 ---"
        $ids = New-ExpiredReservations -Count 1
        $wrong = Start-Guardian -Token 'wrong-token-0123456' -Tag 'd4-wrong' -IntervalSeconds 30
        $authText = Wait-Log (Join-Path $workDir 'd4-wrong.out.log') 'event=auth_failed' 20
        Check 'D4-auth-failed-logged' ([bool]$authText) '日志含 event=auth_failed'
        $wrong.HasExited | Out-Null
        if (-not $wrong.HasExited) { Stop-Process -Id $wrong.Id -Force }
        $statusAfterWrong = Get-SqlScalar ("SELECT status FROM reservation WHERE id = {0}" -f $ids[0])
        Check 'D4-no-data-change' ($statusAfterWrong -eq 'RESERVED') ("status=" + $statusAfterWrong)
        $null = & $java -jar $guardianJar --once "--base-url=$BaseUrl" 2>&1 | Out-String
        Check 'D4-correct-token-works' ((Get-SqlScalar ("SELECT status FROM reservation WHERE id = {0}" -f $ids[0])) -eq 'EXPIRED')
    }
} finally {
    Write-Host '  结束：停止守护节点、清理演练数据'
    if ($guardian -and -not $guardian.HasExited) { Stop-Process -Id $guardian.Id -Force }
    Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.Id -ne (Get-ServicePid) } | Out-Null
    Remove-DrillData
    Write-Host '  清理完成'
}

$passed = $script:checks.Count - $script:failures
Write-Host ''
Write-Host ("结果：通过 {0}，失败 {1}" -f $passed, $script:failures)
if ($script:failures -gt 0) { exit 1 }
Write-Output 'DRILL PASS'
