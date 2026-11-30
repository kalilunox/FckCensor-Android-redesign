param([switch]$SkipClasspathExport)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtimeDir = Join-Path $projectRoot 'app\build\direct-junit'

if (-not $SkipClasspathExport) {
    Push-Location $projectRoot
    try {
        & .\gradlew.bat --offline --console=plain --no-configuration-cache -I (Join-Path $PSScriptRoot 'export-unit-classpath.init.gradle') :app:exportUnitTestRuntimeClasspath
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } finally { Pop-Location }
}

$classpath = (Get-Content -LiteralPath (Join-Path $runtimeDir 'runtime-classpath.txt') -Raw).Trim()
$testDirs = (Get-Content -LiteralPath (Join-Path $runtimeDir 'test-class-dirs.txt') -Raw).Trim().Split([IO.Path]::PathSeparator)
$testClasses = foreach ($testDir in $testDirs) {
    if (-not (Test-Path -LiteralPath $testDir -PathType Container)) { continue }
    $basePath = [IO.Path]::GetFullPath($testDir).TrimEnd([IO.Path]::DirectorySeparatorChar)
    Get-ChildItem -LiteralPath $basePath -Recurse -Filter '*Test.class' -File |
        Where-Object { $_.Name -notlike '*$*' } |
        ForEach-Object { $_.FullName.Substring($basePath.Length + 1).Replace([IO.Path]::DirectorySeparatorChar, '.').Replace('.class', '') }
}
$testClasses = @($testClasses | Sort-Object -Unique)
if ($testClasses.Count -eq 0) { throw 'No compiled unit tests found. Compile the debug unit tests first.' }

Write-Output "Running $($testClasses.Count) compiled JUnit test classes directly."
& java '-Djava.net.preferIPv4Stack=true' '-Djava.awt.headless=true' -cp $classpath org.junit.runner.JUnitCore @testClasses |
    Tee-Object -FilePath (Join-Path $runtimeDir 'junit-output.txt')
exit $LASTEXITCODE
