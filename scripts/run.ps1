param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$CommandArgs
)

$ErrorActionPreference = 'Stop'
$projectDirectory = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectDirectory 'build\campusindex.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    & (Join-Path $PSScriptRoot 'build.ps1')
}
if (-not $CommandArgs -or $CommandArgs.Count -eq 0) {
    $CommandArgs = @('serve')
}

if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $java = Join-Path $env:JAVA_HOME 'bin\java.exe'
} else {
    $java = (Get-Command java -ErrorAction Stop).Source
}
Push-Location $projectDirectory
$exitCode = 0
try {
    & $java --add-modules jdk.httpserver -jar $jar @CommandArgs
    $exitCode = $LASTEXITCODE
} finally {
    Pop-Location
}
if ($exitCode -ne 0) {
    exit $exitCode
}
