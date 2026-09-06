param(
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$projectDirectory = Split-Path -Parent $PSScriptRoot
$buildDirectory = Join-Path $projectDirectory 'build'
$classesDirectory = Join-Path $buildDirectory 'classes'
$testClassesDirectory = Join-Path $buildDirectory 'test-classes'

function Resolve-JdkTool([string]$Tool) {
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME "bin\$Tool.exe"
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    $command = Get-Command $Tool -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    throw "Java 21 is required. Set JAVA_HOME or add $Tool to PATH."
}

$javac = Resolve-JdkTool 'javac'
$jar = Resolve-JdkTool 'jar'
$java = Resolve-JdkTool 'java'

if (Test-Path -LiteralPath $buildDirectory) {
    $resolvedProject = [System.IO.Path]::GetFullPath($projectDirectory)
    $resolvedBuild = [System.IO.Path]::GetFullPath($buildDirectory)
    if (-not $resolvedBuild.StartsWith($resolvedProject + [System.IO.Path]::DirectorySeparatorChar)) {
        throw 'Refusing to clean a build directory outside the project.'
    }
    Remove-Item -LiteralPath $buildDirectory -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $classesDirectory | Out-Null

$mainSources = @(Get-ChildItem -LiteralPath (Join-Path $projectDirectory 'src\main\java') -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
& $javac --release 21 --add-modules jdk.httpserver -Xlint:all -Werror -d $classesDirectory @mainSources
if ($LASTEXITCODE -ne 0) { throw "Main-source compilation failed with exit code $LASTEXITCODE." }

$resourcesDirectory = Join-Path $projectDirectory 'src\main\resources'
if (Test-Path -LiteralPath $resourcesDirectory) {
    Copy-Item -Path (Join-Path $resourcesDirectory '*') -Destination $classesDirectory -Recurse -Force
}

& $jar --create --file (Join-Path $buildDirectory 'campusindex.jar') `
    --main-class edu.illinois.campusindex.Main -C $classesDirectory .
if ($LASTEXITCODE -ne 0) { throw "JAR creation failed with exit code $LASTEXITCODE." }

if (-not $SkipTests) {
    New-Item -ItemType Directory -Force -Path $testClassesDirectory | Out-Null
    $testSources = @(Get-ChildItem -LiteralPath (Join-Path $projectDirectory 'src\test\java') -Recurse -Filter '*.java' |
        ForEach-Object { $_.FullName })
    & $javac --release 21 --add-modules jdk.httpserver -Xlint:all -Werror `
        -cp $classesDirectory -d $testClassesDirectory @testSources
    if ($LASTEXITCODE -ne 0) { throw "Test-source compilation failed with exit code $LASTEXITCODE." }
    $separator = [System.IO.Path]::PathSeparator
    & $java --add-modules jdk.httpserver -cp "$classesDirectory$separator$testClassesDirectory" `
        edu.illinois.campusindex.TestRunner
    if ($LASTEXITCODE -ne 0) { throw "Tests failed with exit code $LASTEXITCODE." }
}

Write-Host "Built $buildDirectory\campusindex.jar"
