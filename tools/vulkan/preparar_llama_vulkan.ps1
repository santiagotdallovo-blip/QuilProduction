# V5 Fase 2 (LLM acelerado): prepara o backend Vulkan do llama.cpp para o build Android.
#  1. Testa quais extensões GLSL o glslc escolhido entende (os mesmos testes do CMake do ggml-vulkan).
#  2. Compila o gerador de shaders (vulkan-shaders-gen.exe) no Windows com o MSVC (Visual Studio Build Tools), com as
#     mesmas opções. O CMake do Android usa este executável pronto em vez de compilar um programa do PC no meio do build.
# Saída: native/vulkan-tools/vulkan-shaders-gen.exe e native/vulkan-tools/opcoes.txt.
param(
  [string]$Ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\29.0.14206865",
  [string]$Glslc = "",
  [string]$VcVars = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $Glslc) { $Glslc = Join-Path $Ndk 'shader-tools\windows-x86_64\glslc.exe' }
$src = Join-Path $root 'native\llama.cpp\ggml\src\ggml-vulkan\vulkan-shaders'
$out = Join-Path $root 'native\vulkan-tools'
$work = Join-Path $env:TEMP 'quil-vk-gen-build'
$sdk = Split-Path -Parent (Split-Path -Parent $Ndk)
$ninja = Join-Path $sdk 'cmake\3.31.6\bin\ninja.exe'
$cmake = Join-Path $sdk 'cmake\3.31.6\bin\cmake.exe'
if (-not (Test-Path $VcVars)) { throw "MSVC não encontrado: $VcVars" }
New-Item -ItemType Directory -Force $out, $work | Out-Null

$tests = [ordered]@{
  'GGML_VULKAN_COOPMAT_GLSLC_SUPPORT' = @('GL_KHR_cooperative_matrix', 'coopmat.comp')
  'GGML_VULKAN_COOPMAT2_GLSLC_SUPPORT' = @('GL_NV_cooperative_matrix2', 'coopmat2.comp')
  'GGML_VULKAN_COOPMAT2_DECODE_VECTOR_GLSLC_SUPPORT' = @('GL_NV_cooperative_matrix_decode_vector', 'coopmat2_decode_vector.comp')
  'GGML_VULKAN_COOPMAT_MAINTENANCE1_GLSLC_SUPPORT' = @('GL_EXT_cooperative_matrix_maintenance1', 'coopmat_maintenance1.comp')
  'GGML_VULKAN_INTEGER_DOT_GLSLC_SUPPORT' = @('GL_EXT_integer_dot_product', 'integer_dot.comp')
  'GGML_VULKAN_BFLOAT16_GLSLC_SUPPORT' = @('GL_EXT_bfloat16', 'bfloat16.comp')
  'GGML_VULKAN_FLOAT_E2M1_GLSLC_SUPPORT' = @('GL_EXT_float_e2m1', 'float_e2m1.comp')
  'GGML_VULKAN_FLOAT_E4M3_GLSLC_SUPPORT' = @('GL_EXT_float_e4m3', 'float_e4m3.comp')
}
$flags = @()
foreach ($k in $tests.Keys) {
  $ext, $file = $tests[$k]
  $p = Join-Path $src "feature-tests\$file"
  if (-not (Test-Path $p)) { "$k : sem teste ($file)"; continue }
  $err = cmd /c "`"$Glslc`" -o NUL -fshader-stage=compute --target-env=vulkan1.3 `"$p`" 2>&1"
  if (($err -join "`n") -match "extension not supported: $ext") { "$k : OFF" } else { "$k : ON"; $flags += "-D$k=ON" }
}
$flags | Set-Content -Encoding ascii (Join-Path $out 'opcoes.txt')
$cfg = "`"$cmake`" -S `"$src`" -B `"$work`" -G Ninja -DCMAKE_MAKE_PROGRAM=`"$ninja`" -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_COMPILER=cl -DCMAKE_CXX_COMPILER=cl $($flags -join ' ')"
cmd /c "call `"$VcVars`" >NUL && $cfg && `"$cmake`" --build `"$work`" 2>&1"
if ($LASTEXITCODE -ne 0) { throw "falhou ao compilar o vulkan-shaders-gen ($LASTEXITCODE)" }
Copy-Item (Join-Path $work 'vulkan-shaders-gen.exe') (Join-Path $out 'vulkan-shaders-gen.exe') -Force
& $Glslc --version | Select-Object -First 1 | Set-Content -Encoding utf8 (Join-Path $out 'glslc.txt')
"OK: $(Join-Path $out 'vulkan-shaders-gen.exe')"
