# Roda o Gradle com o JDK do projeto e mostra só o essencial. Uso: tools\gradle.ps1 testDebugUnitTest lintDebug
param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Tasks)
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe")) { $env:JAVA_HOME = "$env:USERPROFILE\.jdks\jbr-21.0.11" }
Set-Location (Split-Path $PSScriptRoot -Parent)
$log = Join-Path $env:TEMP "quil-gradle.txt"
& .\gradlew.bat @Tasks --console=plain 2>&1 | ForEach-Object { "$_" } | Out-File -Encoding utf8 $log
$lines = (Get-Content $log -Raw) -split "`r?`n"
$out = New-Object System.Collections.Generic.List[string]
$keep = $false
foreach ($l in $lines) {
    if ($l -match '^\* What went wrong') { $keep = $true }
    if ($l -match '^\* Try:') { $keep = $false }
    if ($keep -or $l -match '^(e: |w: .*deprecat|FAILED|BUILD|.*\.kt:\d+|.*Test.*FAILED|.*AssertionError|.*Tests on .*|Finished \d+ tests|.*> Task .*FAILED)') {
        $out.Add($l.Replace('file:///C:/PROJETOS%20ANDROID/QuilProduction/app/src/main/java/com/santiovox/quilproduction/', ''))
    }
}
$out | Select-Object -First 150
