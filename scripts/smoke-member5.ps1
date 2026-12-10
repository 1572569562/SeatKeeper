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
    [string]$Password,
    [string]$JavaHome = $env:JAVA_HOME,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
[void](Import-ProjectEnvironment $EnvFile)
$projectRoot = $script:ProjectRoot

# 与 service 相同的 JDK17 校验；构建与运行都用这一个 java。
$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
$version = (& $java --version) -join "`n"
if ($LASTEXITCODE -ne 0 -or $version -notmatch '^(?:java|openjdk) 17(?:\.| )') {
    throw '本项目统一使用JDK17，请通过 -JavaHome 指定JDK17目录。'
}
$jar = Join-Path $projectRoot 'seatkeeper-guardian/target/seatkeeper-guardian.jar'
# 默认先重新打包：避免拿旧 jar 验证新代码，这类假阴性最难查。
if (-not $SkipBuild) {
    Write-Host '构建守护节点 jar ...'
    Push-Location $projectRoot
    try {
        & mvn -B -ntp -q -DskipTests -pl seatkeeper-guardian -am package
        if ($LASTEXITCODE -ne 0) { throw '守护节点构建失败。' }
    } finally { Pop-Location }
}
if (!(Test-Path -LiteralPath $jar)) { throw '守护节点 jar 不存在，且已指定 -SkipBuild。' }

if (-not $Password) { $Password = if ($env:DEMO_PASSWORD) { $env:DEMO_PASSWORD } else { 'Demo@123456' } }
if (-not $env:INTERNAL_TOKEN) { $env:INTERNAL_TOKEN = 'dev-internal-token-change-me' }
Assert-DedicatedDatabase $Database

$script:failures = 0
$script:checks = [Collections.Generic.List[object]]::new()

# 统一的检查记录：输出一行，最后汇总，失败时退出码非 0。
function Check {
    param([string]$Name, [bool]$Ok, [string]$Detail = '')
    $script:checks.Add([pscustomobject]@{ Name = $Name; Ok = $Ok; Detail = $Detail })
    if ($Ok) { Write-Host ("  PASS  {0} {1}" -f $Name, $Detail) }
    else { $script:failures++; Write-Host ("  FAIL  {0} {1}" -f $Name, $Detail) -ForegroundColor Red }
}

# 执行一段 SQL：Wsl 模式走 wsl 里的 mysql 客户端，其余走成员4的共用连接层。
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

# 调用服务接口，返回 { Status; Body }，不因 4xx 中断脚本。
function Invoke-Api {
    param([string]$Method, [string]$Path, $Body, [string]$Token)
    $headers = @{}
    if ($Token) { $headers['Authorization'] = "Bearer $Token" }
    $request = @{ Method = $Method; Uri = ($BaseUrl + $Path); Headers = $headers; SkipHttpErrorCheck = $true }
    if ($null -ne $Body) {
        $request['Body'] = ($Body | ConvertTo-Json -Compress)
        $request['ContentType'] = 'application/json; charset=utf-8'
    }
    $response = Invoke-WebRequest @request
    $parsed = $null
    try { $parsed = $response.Content | ConvertFrom-Json } catch { }
    return [pscustomobject]@{ Status = [int]$response.StatusCode; Body = $parsed; Raw = $response.Content }
}

Write-Host '== S10 守护节点本机闭环冒烟 =='
Write-Host ("服务地址: {0}；数据库模式: {1}；库名: {2}" -f $BaseUrl, $Mode, $Database)

$health = Invoke-Api 'GET' '/api/v1/health' $null $null
Check 'health' ($health.Status -eq 200 -and $health.Body.data.database -eq 'UP') ("status=" + $health.Status)

$login = Invoke-Api 'POST' '/api/v1/auth/login' @{ studentNo = $StudentNo; password = $Password } $null
Check 'login' ($login.Status -eq 200 -and $login.Body.data.token) ("status=" + $login.Status)
$token = $login.Body.data.token

$userId = Get-SqlScalar ("SELECT id FROM app_user WHERE student_no = '{0}'" -f $StudentNo)
$originalScore = [int](Get-SqlScalar ("SELECT score FROM credit WHERE user_id = {0}" -f $userId))
# 直接问库要一个「座位空闲 + 时段在未来且未被占用」的组合，避免撞上演示种子里的预约。
$fixtureRow = (Invoke-Sql @"
SELECT s.id, DATE_FORMAT(sl.start_time, '%Y-%m-%dT%H:%i:%s')
FROM seat s JOIN slot sl
WHERE s.status = 'AVAILABLE' AND sl.start_time > DATE_ADD(NOW(), INTERVAL 30 MINUTE)
  AND NOT EXISTS (
      SELECT 1 FROM reservation r
      WHERE r.seat_id = s.id AND r.slot_start = sl.start_time
        AND r.status IN ('RESERVED', 'CHECKED_IN'))
ORDER BY sl.start_time, s.id LIMIT 1;
"@).Trim()
if (-not $fixtureRow) { throw '没有可用的未来座位，请先执行 scripts/reset-demo.ps1 准备演示数据。' }
$seat, $slotStart = $fixtureRow -split "`t"
$slotStart = $slotStart + '+08:00'
Check 'fixture' ([bool]$userId -and [bool]$seat -and [bool]$slotStart) ("userId=$userId seat=$seat slot=$slotStart")

$created = [Collections.Generic.List[long]]::new()
$createdSlots = [Collections.Generic.List[string]]::new()
try {
    # --- 场景一：超时未签到，释放并只扣一次 ---
    $reservation = Invoke-Api 'POST' '/api/v1/reservations' @{ seatId = [long]$seat; slotStart = $slotStart } $token
    Check 'create-reservation' ($reservation.Status -eq 201) ("status=" + $reservation.Status)
    $expireId = [long]$reservation.Body.data.id
    $created.Add($expireId)
    $null = Invoke-Sql ("UPDATE reservation SET check_in_deadline = DATE_SUB(NOW(), INTERVAL 5 MINUTE) WHERE id = {0};" -f $expireId)

    $first = & $java -jar $jar --once ("--base-url=$BaseUrl") 2>&1 | Out-String
    $firstCode = $LASTEXITCODE
    Check 'guardian-once-exit' ($firstCode -eq 0) ("exit=" + $firstCode)
    Check 'guardian-log' ($first -match 'expire_processed=[1-9]') '日志含 expire_processed>=1'

    Check 'status-expired' ((Get-SqlScalar ("SELECT status FROM reservation WHERE id = {0}" -f $expireId)) -eq 'EXPIRED')
    $afterExpire = [int](Get-SqlScalar ("SELECT score FROM credit WHERE user_id = {0}" -f $userId))
    Check 'credit-minus-10' ($afterExpire -eq ($originalScore - 10)) ("{0} -> {1}" -f $originalScore, $afterExpire)
    $logCount = [int](Get-SqlScalar ("SELECT COUNT(*) FROM credit_log WHERE reservation_id = {0} AND reason = 'NO_SHOW'" -f $expireId))
    Check 'credit-log-once' ($logCount -eq 1) ("count=" + $logCount)

    $second = & $java -jar $jar --once ("--base-url=$BaseUrl") 2>&1 | Out-String
    $againCount = [int](Get-SqlScalar ("SELECT COUNT(*) FROM credit_log WHERE reservation_id = {0} AND reason = 'NO_SHOW'" -f $expireId))
    Check 'idempotent-rerun' ($againCount -eq 1 -and (Get-SqlScalar ("SELECT status FROM reservation WHERE id = {0}" -f $expireId)) -eq 'EXPIRED') ("count=" + $againCount)

    # --- 场景二：签到后到点，自动完成并加 1 分（上限 100 不再加）---
    # 创建接口只接受未来时段，所以这里直接造一条「两小时前开始、已签到」的记录：
    # 先补一个过去时段槽（预约对 slot 有外键），再插预约；守护节点仍然只通过接口推进状态。
    $pastStart = Get-SqlScalar "SELECT DATE_FORMAT(DATE_SUB(NOW(), INTERVAL 2 HOUR), '%Y-%m-%d %H:%i:%s')"
    $pastEnd = Get-SqlScalar "SELECT DATE_FORMAT(DATE_SUB(NOW(), INTERVAL 1 HOUR), '%Y-%m-%d %H:%i:%s')"
    $null = Invoke-Sql ("INSERT IGNORE INTO slot (start_time, end_time) VALUES ('{0}', '{1}');" -f $pastStart, $pastEnd)
    $createdSlots.Add($pastStart)
    $null = Invoke-Sql ("INSERT INTO reservation (user_id, seat_id, slot_start, slot_end, status, check_in_deadline, checked_in_at, version) VALUES ({0}, {1}, '{2}', '{3}', 'CHECKED_IN', DATE_ADD('{2}', INTERVAL 15 MINUTE), DATE_ADD('{2}', INTERVAL 3 MINUTE), 0);" -f $userId, $seat, $pastStart, $pastEnd)
    $completeId = [long](Get-SqlScalar ("SELECT MAX(id) FROM reservation WHERE user_id = {0} AND slot_start = '{1}'" -f $userId, $pastStart))
    $created.Add($completeId)
    $scoreBeforeComplete = [int](Get-SqlScalar ("SELECT score FROM credit WHERE user_id = {0}" -f $userId))
    $null = & $java -jar $jar --once ("--base-url=$BaseUrl") 2>&1 | Out-String
    Check 'status-completed' ((Get-SqlScalar ("SELECT status FROM reservation WHERE id = {0}" -f $completeId)) -eq 'COMPLETED')
    $scoreAfterComplete = [int](Get-SqlScalar ("SELECT score FROM credit WHERE user_id = {0}" -f $userId))
    $expected = [Math]::Min(100, $scoreBeforeComplete + 1)
    Check 'credit-plus-1' ($scoreAfterComplete -eq $expected) ("{0} -> {1}" -f $scoreBeforeComplete, $scoreAfterComplete)
} finally {
    # 清理本脚本造的预约、时段与流水，并把信用恢复到执行前，保证可反复运行。
    if ($created.Count -gt 0) {
        $ids = $created -join ','
        $null = Invoke-Sql ("DELETE FROM credit_log WHERE reservation_id IN ({0});`nDELETE FROM reservation WHERE id IN ({0});" -f $ids)
    }
    foreach ($slotTime in $createdSlots) {
        $null = Invoke-Sql ("DELETE FROM slot WHERE start_time = '{0}';" -f $slotTime)
    }
    $null = Invoke-Sql ("UPDATE credit SET score = {0}, version = version + 1 WHERE user_id = {1};" -f $originalScore, $userId)
}

$passed = $script:checks.Count - $script:failures
Write-Host ''
Write-Host ("结果：通过 {0}，失败 {1}" -f $passed, $script:failures)
if ($script:failures -gt 0) { exit 1 }
Write-Output 'W5 SMOKE PASS'
