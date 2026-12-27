# Benchmarks — Quil Production 3.5.0

**Onde foi medido:** emulador Android 17 (API 37), x86_64, 6 núcleos virtuais, gráficos por software (SwiftShader), em um
PC com Windows 11, em 28/11/2026. Versão **de teste** (debug, sem otimização R8). Uma execução do
`BenchmarkTest` (a abertura de app é a mediana de 5). **Estes números comparam versões na mesma máquina; não são o
desempenho esperado num celular.**

Reproduzir:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb shell am instrument -w -e class com.santiovox.quilproduction.BenchmarkTest com.santiovox.quilproduction.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell run-as com.santiovox.quilproduction.debug cat files/benchmarks.json
```

## Abertura e ponte

| Medida | Valor |
|---|---|
| Abrir um app (primeira vez no processo) | 1447 ms |
| Abrir um app (mediana de 5 reaberturas) | 642 ms |
| Uma chamada `Quil.*` (ida e volta, média de 500) | 1,01 ms |
| Chamadas em paralelo (lotes de 50) | 2479 por segundo |

## Arquivos, banco e rede

| Medida | Valor |
|---|---|
| Gravar 10 MB (`Quil.fs.writeFile`, em pedaços pela ponte) | 19,8 MB/s |
| Ler 10 MB pela ponte (`Quil.fs.readBytes`) | 18,9 MB/s |
| Ler 10 MB pela URL do app (`fetch(Quil.fs.url(...))`) | 381,7 MB/s |
| HTTP nativo a um servidor no próprio aparelho (4 × 10 MB) | 20,0 MB/s |
| SQLite: 10 mil inserções (lotes de 500) | 994 ms |
| SQLite: ler 10 mil linhas | 35 ms |
| AES-GCM com chave do Keystore, 512 KB (média de cifrar ou decifrar) | 54 ms |

Consequência prática: para arquivos grandes, leia pela URL (`Quil.fs.url`), que é cerca de 20 vezes mais rápida do que
passar os bytes pela ponte.

## Processamento

| Medida | Valor |
|---|---|
| Laço de 200 milhões de operações na página | 614 ms |
| O mesmo no processo isolado (`Quil.wasm.script`) | 611 ms |
| O mesmo total dividido em 4 Web Workers | 180 ms |
| Motor isolado: primeira execução / seguintes | 44 ms / 5,2 ms |
| Python embutido (Pyodide): carregar | 2190 ms |
| Pyodide: `sum(range(10_000_000))` | 455 ms |
| TypeScript embutido: carregar | 133 ms |
| OCR nativo, imagem 900×260 | 96 ms |

### WebAssembly com várias threads

Não há `SharedArrayBuffer` (`typeof SharedArrayBuffer` = `undefined`, `crossOriginIsolated` = `false`), então módulos
WASM compilados com threads **não rodam**. A alternativa que funciona é dividir o trabalho entre Web Workers
independentes, cada um com a sua instância do módulo, trocando dados por `postMessage` (com transferência de
`ArrayBuffer`): o ganho medido acima foi de 3,4 vezes com 4 Workers.

## Memória e armazenamento

| Medida | Valor |
|---|---|
| Processo do Quil sem app aberto (PSS) | 64 MB |
| Processo do Quil com um app aberto | 151 MB |
| Renderizador do WebView com o app recém-aberto | 80 MB |
| Renderizador depois de carregar Python, TypeScript e fazer os testes | 193 MB |
| CPU do processo do Quil durante toda a bateria (18,7 s de relógio) | 11,6 s |
| APK de teste instalado | 130 MB |
| Idiomas de OCR copiados no primeiro uso | 5 MB |

## Bateria

**Não medida.** O emulador não tem bateria de verdade. Num celular, com o cabo desconectado:

```powershell
adb shell dumpsys batterystats --reset
adb shell dumpsys batterystats com.santiovox.quilproduction
```

O segundo comando (depois de usar o app por um período conhecido) mostra o consumo estimado por aplicativo.
