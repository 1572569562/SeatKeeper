#requires -Version 7.2
[CmdletBinding()]
param(
    [ValidateSet('install', 'start', 'stop', 'restart', 'remove', 'status')][string]$Action = 'status',
    [string]$NssmPath,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$EnvFile,
    [string]$PwshPath,
    [string]$ServiceName = 'SeatKeeperGateway',
    [string]$Jar,
    [string]$LogDir
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
[void](Import-ProjectEnvironment $EnvFile)
$projectRoot = $script:ProjectRoot
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
    [Security.Principal.WindowsBuiltInRole]::Administrator)

# 注册/启停/删除 Windows 服务必须管理员，普通权限直接给出可执行提示。
function Assert-Admin {
    if (-not $isAdmin) {
        throw '安装、启停或卸载 Windows 服务需要管理员权限：请用「以管理员身份运行」的 PowerShell 7 重新执行本脚本。'
    }
}

# 找 nssm.exe：优先参数，其次 PATH，最后给下载提示。
function Resolve-Nssm {
    if ($NssmPath) {
        if (!(Test-Path -LiteralPath $NssmPath)) { throw ('NSSM 不存在：' + $NssmPath) }
        return (Resolve-Path -LiteralPath $NssmPath).Path
    }
    $command = Get-Command nssm -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    throw '未找到 nssm.exe：从 https://nssm.cc/release/nssm-2.24.zip 解压后，用 -NssmPath 指定 win64\nssm.exe，或把它加入 PATH。'
}

# 查服务状态；不存在时返回 NOT_INSTALLED，不抛异常。
function Get-ServiceState {
    $output = & sc.exe query $ServiceName 2>&1
    if ($LASTEXITCODE -ne 0) { return 'NOT_INSTALLED' }
    if ($output -match 'RUNNING') { return 'RUNNING' }
    if ($output -match 'STOPPED') { return 'STOPPED' }
    return 'UNKNOWN'
}

if ($Action -eq 'status') {
    $state = Get-ServiceState
    Write-Output ("服务 {0}：{1}" -f $ServiceName, $state)
    if ($state -ne 'NOT_INSTALLED') {
        Get-Service -Name $ServiceName -ErrorAction SilentlyContinue | Select-Object Name, Status, StartType
    }
    exit 0
}

Assert-Admin
$state = Get-ServiceState

if ($Action -eq 'remove') {
    if ($state -eq 'NOT_INSTALLED') { Write-Output ('服务 ' + $ServiceName + ' 未安装，无需删除。'); exit 0 }
    $nssm = Resolve-Nssm
    & $nssm stop $ServiceName 2>&1 | Out-Null
    & $nssm remove $ServiceName confirm 2>&1 | Out-Null
    if ((Get-ServiceState) -ne 'NOT_INSTALLED') { throw '卸载失败，请检查是否有其他管理员会话在操作。' }
    Write-Output ('已卸载服务 ' + $ServiceName)
    exit 0
}

if ($Action -in @('start', 'stop', 'restart')) {
    if ($state -eq 'NOT_INSTALLED') { throw ('服务未安装：' + $ServiceName + '，请先执行 -Action install。') }
    if ($Action -eq 'start') {
        if ($state -ne 'RUNNING') { Start-Service -Name $ServiceName }
    } elseif ($Action -eq 'stop') {
        if ($state -eq 'RUNNING') { Stop-Service -Name $ServiceName -Force }
    } else {
        Restart-Service -Name $ServiceName -Force
    }
    Start-Sleep -Seconds 4
    $after = Get-ServiceState
    if ($Action -eq 'start' -and $after -ne 'RUNNING') {
        $logDir = if ($LogDir) { $LogDir } else { Join-Path $projectRoot 'logs' }
        throw ('服务启动失败，当前状态：' + $after + '，请查看 ' + (Join-Path $logDir 'gateway.err.log'))
    }
    Write-Output ('服务 ' + $ServiceName + '：' + $after)
    exit 0
}

# install
$nssm = Resolve-Nssm
$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
if (!(Test-Path -LiteralPath $java)) { throw ('Java 不存在：' + $java + '，请用 -JavaHome 指定 JDK17 目录。') }
if (-not $Jar) { $Jar = Join-Path $projectRoot 'seatkeeper-gateway/target/seatkeeper-gateway.jar' }
if (!(Test-Path -LiteralPath $Jar)) {
    throw ('通知网关 jar 不存在：' + $Jar + '，请先在项目根目录执行 mvn -DskipTests package（或 mvn -pl seatkeeper-gateway -am -DskipTests package）。')
}
if (-not $PwshPath) { $PwshPath = (Get-Command pwsh -ErrorAction Stop).Source }
$hostScript = Join-Path $PSScriptRoot 'gateway-service-host.ps1'
if (!(Test-Path -LiteralPath $hostScript)) { throw ('服务宿主脚本缺失：' + $hostScript) }
if (-not $LogDir) { $LogDir = Join-Path $projectRoot 'logs' }
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

# 跨机部署前提醒：网关必须指向 A 机预约服务，且 INTERNAL_TOKEN 与 A 机一致。
if (-not $env:GATEWAY_SERVICE_BASE_URL) {
    Write-Warning '未设置 GATEWAY_SERVICE_BASE_URL，网关将回退为 http://127.0.0.1:8080；跨机部署请在 .env 中指向 A 机。'
}
if (-not $env:INTERNAL_TOKEN) {
    Write-Warning '未设置 INTERNAL_TOKEN，将使用开发默认值；A/B/C 机必须使用同一个值。'
}

# 先删掉同名服务，保证脚本可重复执行。
if ($state -ne 'NOT_INSTALLED') {
    & $nssm stop $ServiceName 2>&1 | Out-Null
    & $nssm remove $ServiceName confirm 2>&1 | Out-Null
}

& $nssm install $ServiceName $PwshPath 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'nssm install 失败。' }
& $nssm set $ServiceName AppParameters ('-NoProfile -ExecutionPolicy Bypass -File "{0}" -JavaHome "{1}"' -f $hostScript, (Split-Path $java -Parent | Split-Path -Parent)) | Out-Null
& $nssm set $ServiceName AppDirectory $projectRoot | Out-Null
& $nssm set $ServiceName AppStdout (Join-Path $LogDir 'gateway.out.log') | Out-Null
& $nssm set $ServiceName AppStderr (Join-Path $LogDir 'gateway.err.log') | Out-Null
& $nssm set $ServiceName AppRotateFiles 1 | Out-Null
& $nssm set $ServiceName AppExit Default Restart | Out-Null
& $nssm set $ServiceName AppRestartDelay 5000 | Out-Null
& $nssm set $ServiceName AppThrottle 1500 | Out-Null
& $nssm set $ServiceName Start SERVICE_DELAYED_AUTO_START | Out-Null
& $nssm set $ServiceName DisplayName 'SeatKeeper 通知网关' | Out-Null
& $nssm set $ServiceName Description '通知网关：端口 8082，经内部接口每 2 秒增量拉取通知并推送给在线会话（HTTP 轮询与 WebSocket）。' | Out-Null

& $nssm start $ServiceName 2>&1 | Out-Null
Start-Sleep -Seconds 5
$after = Get-ServiceState
if ($after -ne 'RUNNING') {
    throw ('服务启动失败，当前状态：' + $after + '，请查看 ' + (Join-Path $LogDir 'gateway.err.log'))
}
Write-Output ('已安装并启动服务 ' + $ServiceName)
Write-Output ('日志：' + (Join-Path $LogDir 'gateway.out.log'))
Write-Output ('验证：Invoke-WebRequest http://<本机>:8082/actuator/health')
Write-Output ('停止：.\scripts\install-gateway-service.ps1 -Action stop')
