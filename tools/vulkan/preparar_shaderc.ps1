# Compila o shaderc que vem no NDK (glslang + SPIRV-Tools) como biblioteca estática por ABI, para o Quil compilar
# GLSL em SPIR-V dentro do aparelho (Quil.compute.vulkan). Sem download: as fontes estão em
# <NDK>/sources/third_party/shaderc. Saída: native/shaderc/libs/<abi>/libshaderc_combined.a e native/shaderc/include.
param([string]$Ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\29.0.14206865", [int]$Jobs = 12)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$work = Join-Path $env:TEMP 'quil-shaderc-build'
$out = Join-Path $root 'native\shaderc'
$abis = 'arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'
$parts = 'libglslang.a', 'libOGLCompiler.a', 'libOSDependent.a', 'libshaderc.a', 'libshaderc_util.a', 'libSPIRV.a', 'libHLSL.a', 'libSPIRV-Tools.a', 'libSPIRV-Tools-opt.a'
New-Item -ItemType Directory -Force $work, (Join-Path $out 'libs') | Out-Null
$mk = Join-Path $Ndk 'sources\third_party\shaderc\Android.mk'
if (-not (Test-Path $mk)) { throw "shaderc não está no NDK: $mk" }
# O make escreve avisos no stderr ("overriding recipe"); no PowerShell 5.1 isso vira NativeCommandError e, com
# ErrorActionPreference=Stop, interrompe o script no meio da compilação. Por isso o ndk-build roda pelo cmd.
# O passo final do Android.mk (juntar as 9 bibliotecas com "ar -M") quebra no Windows: o "echo" do cmd grava as aspas
# no script do ar ("unknown command: \"create"). As 9 bibliotecas ficam prontas antes disso; a junção é feita abaixo.
$ndkBuild = Join-Path $Ndk 'ndk-build.cmd'
cmd /c "`"$ndkBuild`" `"NDK_PROJECT_PATH=$work`" `"APP_BUILD_SCRIPT=$mk`" APP_STL=c++_static `"APP_ABI=$($abis -join ' ')`" APP_PLATFORM=android-26 libshaderc_combined -k -j$Jobs 2>&1" | Select-Object -Last 3
$tools = Join-Path $Ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'
foreach ($abi in $abis) {
  $dir = Join-Path $work "obj\local\$abi"
  foreach ($p in $parts) { if (-not (Test-Path (Join-Path $dir $p))) { throw "ndk-build não produziu $p para $abi" } }
  $mri = @('create libshaderc_combined.a') + ($parts | ForEach-Object { "addlib $_" }) + @('save', 'end')
  [System.IO.File]::WriteAllText((Join-Path $dir 'combine-quil.ar'), ($mri -join "`n") + "`n")
  Push-Location $dir
  try {
    Remove-Item 'libshaderc_combined.a' -ErrorAction SilentlyContinue
    cmd /c "`"$tools\llvm-ar.exe`" -M < combine-quil.ar 2>&1"
    if ($LASTEXITCODE -ne 0) { throw "llvm-ar falhou para $abi" }
    & "$tools\llvm-strip.exe" --strip-debug 'libshaderc_combined.a'
    if ($LASTEXITCODE -ne 0) { throw "llvm-strip falhou para $abi" }
  } finally { Pop-Location }
  $dst = Join-Path $out "libs\$abi"
  New-Item -ItemType Directory -Force $dst | Out-Null
  Copy-Item (Join-Path $dir 'libshaderc_combined.a') (Join-Path $dst 'libshaderc_combined.a') -Force
  "{0}: {1:N1} MB" -f $abi, ((Get-Item (Join-Path $dst 'libshaderc_combined.a')).Length / 1MB)
}
Copy-Item (Join-Path $Ndk 'sources\third_party\shaderc\libshaderc\include') (Join-Path $out 'include') -Recurse -Force
Copy-Item (Join-Path $Ndk 'sources\third_party\shaderc\LICENSE') (Join-Path $out 'LICENSE') -Force -ErrorAction SilentlyContinue
'OK'
