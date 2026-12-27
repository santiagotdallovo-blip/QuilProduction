<#
 Verificação completa do projeto num comando só (V5 Omega, 02-D: os casos negativos do validador fazem parte da CI).
 Sem caminhos pessoais: tudo parte da pasta deste script.

   tools\ci.ps1                 # skill + catálogo + contratos + testes JVM + lint
   tools\ci.ps1 -Rapido         # só o que não precisa do Gradle (segundos): skill, SDK, scripts embutidos, limites e matriz
   tools\ci.ps1 -Instrumentado  # acrescenta a suíte instrumentada no emulador/aparelho que o adb listar

 Sai com código diferente de zero se qualquer etapa falhar.
#>
param([switch]$Rapido, [switch]$Instrumentado)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root
$falhas = New-Object System.Collections.Generic.List[string]

function Etapa([string]$nome, [scriptblock]$corpo) {
    Write-Host "`n=== $nome ===" -ForegroundColor Cyan
    $t = [Diagnostics.Stopwatch]::StartNew()
    & $corpo
    if ($LASTEXITCODE -ne 0) { $falhas.Add("$nome (código $LASTEXITCODE)"); Write-Host "FALHOU: $nome" -ForegroundColor Red }
    else { Write-Host ("ok: {0} ({1:n1} s)" -f $nome, $t.Elapsed.TotalSeconds) -ForegroundColor Green }
}

# 1) a skill: validador (inclui os casos negativos D1 e D2 da ordem), exemplos de código dos guias e afirmações proibidas
Etapa 'skill: node --test' { Push-Location skill\quil-app-builder; try { node --test tests/ } finally { Pop-Location } }
# 2) as partes geradas da skill não podem estar desatualizadas
Etapa 'skill gerada em dia' { python tools/build-skill.py --check }
# 3) o SDK montado como o app monta, e o catálogo TypeScript igual às funções reais
Etapa 'SDK x ponte Kotlin' { node tools/sdk-check.mjs }
Etapa 'quil.d.ts x SDK' { node tools/dts-check.mjs }
# 4) o gerenciador de dependências: scripts do Linux embutidos no SDK em dia e a lógica pura (lock, licenças, ABI, restauração) testada
Etapa 'scripts do Linux embutidos em dia' { python tools/embutir-scripts.py --check }
Etapa 'SDK: testes do gerenciador de dependências' { node --test tools/sdk-tests/ }
# 5) os registros de controle (V5 §01 e §06): inventário de limites L01-L53 e matriz canônica conferidos contra o código e os testes
Etapa 'limites L01-L53 x código' { python tools/limites.py }
Etapa 'matriz canônica' { python tools/matriz.py }

if (-not $Rapido) {
    $gradle = Join-Path $PSScriptRoot 'gradle.ps1'
    Etapa 'JVM: testes unitários + lint' { & $gradle testDebugUnitTest lintDebug; if ($LASTEXITCODE -eq $null) { $global:LASTEXITCODE = 0 } }
    if ($Instrumentado) {
        $adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
        if (-not (Test-Path $adb)) { $adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }
        Etapa 'instrumentada (aparelho conectado)' {
            & $gradle installDebug installDebugAndroidTest
            & $adb shell am instrument -w -e package com.santiovox.quilproduction com.santiovox.quilproduction.debug.test/androidx.test.runner.AndroidJUnitRunner | Tee-Object -Variable saida
            if (($saida -join "`n") -notmatch 'OK \(\d+ tests?\)') { $global:LASTEXITCODE = 1 } else { $global:LASTEXITCODE = 0 }
        }
    }
}

Write-Host ""
if ($falhas.Count) { Write-Host ("FALHAS: " + ($falhas -join '; ')) -ForegroundColor Red; exit 1 }
Write-Host "CI: tudo certo." -ForegroundColor Green
