<#
.SYNOPSIS
    SeatKeeper 接口冒烟测试。默认验证服务存活、未登录访问受保护接口是否被拦截，以及错误登录/内部接口无 Token 是否被拒绝；
    提供演示账号后追加登录与受保护查询，提供内部 Token 后追加内部接口正向测试。

.DESCRIPTION
    检查内容：
      1. 服务存活与数据库连接（健康检查）
      2. 未登录访问受保护接口应返回 401：/seats、/slots、/reservations
      3. 错误密码登录应返回 401；内部接口无 Token 应返回 401/403
      4. 可选：登录后带 token 查询 /seats、/slots、/reservations、/notifications（200）
      5. 可选：带 X-Internal-Token 调 expire-batch（200）

    为什么这样分组：
      - 服务、守护、网关、客户端的鉴权边界是基本安全要求，未带 token 的查询必须被拦截；
      - 未提供账号时，第 2、3 项已经能证明鉴权生效，不会把“需要登录”误判成接口坏了；
      - 提供账号后再验证“带 token 能查到数据”。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\smoke-quick.ps1

.EXAMPLE
    pwsh -File scripts/smoke-quick.ps1 -BaseUrl http://192.168.10.10:8080

.EXAMPLE
    # 带演示账号，并同时验证内部接口
    pwsh -File scripts/smoke-quick.ps1 -BaseUrl http://192.168.10.10:8080 `
      -StudentNo 20230101 -Password Demo@123456 -InternalToken 你的内部Token
#>
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$InternalToken = '',
    [string]$StudentNo = '',
    [string]$Password = '',
    [int]$TimeoutSec = 5
)

$ErrorActionPreference = 'Stop'
$script:passed = 0
$script:failed = 0
$script:skipped = 0

function Write-Step([string]$name) {
    Write-Host ""
    Write-Host "==> $name" -ForegroundColor Cyan
}

function Assert-Code([string]$name, [scriptblock]$action, [int[]]$expect) {
    try {
        $resp = & $action
        $code = [int]$resp.StatusCode
        if ($expect -contains $code) {
            Write-Host ("  [PASS] {0} -> {1}" -f $name, $code) -ForegroundColor Green
            $script:passed++
        }
        else {
            Write-Host ("  [FAIL] {0} -> {1}，期望 {2}" -f $name, $code, ($expect -join '/')) -ForegroundColor Red
            $script:failed++
        }
        return $resp
    }
    catch {
        # PowerShell 5.1 与 7 在非 2xx 时的异常结构不同，两种都兼容
        $code = 0
        $resp = $_.Exception.Response
        if ($resp) {
            try { $code = [int]$resp.StatusCode } catch { }
            if ($code -eq 0) {
                try { $code = [int]$resp.StatusCode.value__ } catch { }
            }
        }
        if ($expect -contains $code) {
            Write-Host ("  [PASS] {0} -> {1}" -f $name, $code) -ForegroundColor Green
            $script:passed++
        }
        else {
            Write-Host ("  [FAIL] {0} -> 异常：{1}" -f $name, $_.Exception.Message) -ForegroundColor Red
            $script:failed++
        }
        return $null
    }
}

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Path,
        $Body = $null,
        [string]$Token = '',
        [string]$Internal = ''
    )
    $headers = @{ 'Accept' = 'application/json' }
    if ($Token) { $headers['Authorization'] = "Bearer $Token" }
    if ($Internal) { $headers['X-Internal-Token'] = $Internal }

    $params = @{
        Uri        = "$BaseUrl$Path"
        Method     = $Method
        Headers    = $headers
        TimeoutSec = $TimeoutSec
    }
    # Windows PowerShell 5.1 默认走 IE 解析，无 IE 引擎时会以 NullReferenceException 失败
    if ($PSVersionTable.PSVersion.Major -lt 6) {
        $params['UseBasicParsing'] = $true
    }
    if ($null -ne $Body) {
        $params['ContentType'] = 'application/json; charset=utf-8'
        $params['Body'] = ($Body | ConvertTo-Json -Compress -Depth 5)
    }
    Invoke-WebRequest @params
}

Write-Host "SeatKeeper 冒烟测试" -ForegroundColor White
Write-Host "BaseUrl = $BaseUrl"

# ---------------------------------------------------------------- 1. 存活
Write-Step '1. 服务存活'
$health = Assert-Code 'GET /api/v1/health' { Invoke-Api GET '/api/v1/health' } @(200)
if ($health -and $health.Content) {
    $json = $health.Content | ConvertFrom-Json
    $dbState = $json.data.database
    if ($dbState) {
        if ($dbState -eq 'UP') {
            Write-Host "  [PASS] 数据库连接 = UP" -ForegroundColor Green
            $script:passed++
        }
        else {
            Write-Host "  [FAIL] 数据库连接 = $dbState" -ForegroundColor Red
            $script:failed++
        }
    }
}

# ---------------------------------------------------------------- 2. 未登录拦截
Write-Step '2. 未登录访问受保护接口（应被拦截）'
Assert-Code '未带 token 访问 /api/v1/seats' { Invoke-Api GET '/api/v1/seats' } @(401) | Out-Null
Assert-Code '未带 token 访问 /api/v1/slots' { Invoke-Api GET '/api/v1/slots' } @(401) | Out-Null
Assert-Code '未带 token 访问 /api/v1/reservations' { Invoke-Api GET '/api/v1/reservations' } @(401) | Out-Null

# ---------------------------------------------------------------- 3. 错误登录 / 内部接口无 Token
Write-Step '3. 错误密码与内部接口无 Token'
Assert-Code '错误密码登录' {
    Invoke-Api POST '/api/v1/auth/login' -Body @{ studentNo = 'NOT_EXIST'; password = 'wrong' }
} @(401, 403) | Out-Null

Assert-Code '内部接口无 Token' {
    Invoke-Api POST '/api/v1/internal/reservations/expire-batch' -Body @{ limit = 10 }
} @(401, 403) | Out-Null

# ---------------------------------------------------------------- 4. 可选：登录 + 受保护查询
if ($StudentNo -and $Password) {
    Write-Step '4. 登录后查询'
    $login = Assert-Code '登录' {
        Invoke-Api POST '/api/v1/auth/login' -Body @{ studentNo = $StudentNo; password = $Password }
    } @(200)

    $token = $null
    if ($login -and $login.Content) {
        $obj = $login.Content | ConvertFrom-Json
        $token = $obj.data.token
        if (-not $token) { $token = $obj.data.accessToken }
    }

    if (-not $token) {
        Write-Host '  [SKIP] 没拿到 token，跳过带 token 的查询' -ForegroundColor Yellow
        $script:skipped += 4
    }
    else {
        Assert-Code '带 token 查座位' { Invoke-Api GET '/api/v1/seats' -Token $token } @(200) | Out-Null
        Assert-Code '带 token 查时段' { Invoke-Api GET '/api/v1/slots' -Token $token } @(200) | Out-Null
        Assert-Code '带 token 查我的预约' { Invoke-Api GET '/api/v1/reservations' -Token $token } @(200) | Out-Null
        Assert-Code '带 token 查通知' { Invoke-Api GET '/api/v1/notifications' -Token $token } @(200) | Out-Null
    }
}
else {
    Write-Host ""
    Write-Host "  [SKIP] 未提供 -StudentNo / -Password，跳过登录与带 token 查询" -ForegroundColor Yellow
    $script:skipped += 5
}

# ---------------------------------------------------------------- 5. 可选：内部接口正向
if ($InternalToken) {
    Write-Step '5. 内部接口（带 Token）'
    Assert-Code 'expire-batch' {
        Invoke-Api POST '/api/v1/internal/reservations/expire-batch' -Body @{ limit = 10 } -Internal $InternalToken
    } @(200) | Out-Null
}
else {
    Write-Host ""
    Write-Host "  [SKIP] 未提供 -InternalToken，跳过内部接口正向测试" -ForegroundColor Yellow
    $script:skipped++
}

# ---------------------------------------------------------------- 汇总
Write-Host ""
Write-Host ("结果：通过 {0}，失败 {1}，跳过 {2}" -f $script:passed, $script:failed, $script:skipped) -ForegroundColor White

if ($script:failed -gt 0) {
    Write-Host '冒烟测试未通过。' -ForegroundColor Red
    exit 1
}
Write-Host '冒烟测试通过。' -ForegroundColor Green
exit 0
