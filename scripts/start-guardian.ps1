#requires -Version 7.2
[CmdletBinding()]
param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$EnvFile,
    [switch]$Once,
    [Parameter(ValueFromRemainingArguments = $true)][string[]]$ExtraArgs
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'mysql-common.ps1')
[void](Import-ProjectEnvironment $EnvFile)
# 统一使用 JDK17；本机若只装了更高版本，必须通过 -JavaHome 指定，避免字节码与基线不一致。
$taskJava = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java -ErrorAction Stop).Source }
$taskVersion = (& $taskJava --version) -join "`n"
if ($LASTEXITCODE -ne 0 -or $taskVersion -notmatch '^(?:java|openjdk) 17(?:\.| )') {
    throw '本项目统一使用JDK17，请通过-JavaHome指定JDK17目录。'
}
$taskJar = Join-Path $script:ProjectRoot 'seatkeeper-guardian/target/seatkeeper-guardian.jar'
if (!(Test-Path -LiteralPath $taskJar)) { throw '尚未打包，请先在项目根目录执行mvn -DskipTests package。' }
$taskArguments = @('-jar', $taskJar)
if ($Once) { $taskArguments += '--once' }
if ($ExtraArgs) { $taskArguments += $ExtraArgs }
& $taskJava @taskArguments
exit $LASTEXITCODE
