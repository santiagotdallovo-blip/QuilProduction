"""Gera docs/AUDITORIA-V3.md: texto da auditoria + matriz de cobertura de CADA item de docs/ESPECIFICACAO-V3.txt.

  python tools/cobertura-v3.py

Os itens são lidos da especificação; os estados ficam aqui. O script falha se o número de estados de uma seção não
bater com o número de itens, então nenhum item fica de fora sem que se perceba. As contagens são calculadas.

Estados: T pleno e verificado · N pleno no código, não validado · P parcial · A ausente · D desvio declarado.
"""
import collections
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SPEC = ROOT / "docs/ESPECIFICACAO-V3.txt"
TEXT = ROOT / "tools/auditoria-v3-texto.md"
OUT = ROOT / "docs/AUDITORIA-V3.md"

NAMES = {"T": "✅ verificado", "N": "🟡 não validado", "P": "🟠 parcial", "A": "❌ ausente", "D": "↔ desvio"}


def spec_sections():
    lines = SPEC.read_text(encoding="utf-8").split("\n")
    sections, cur = [], None
    head = re.compile(r"^(\d+(?:\.\d+)?)\.\s+(.+)$")
    i = 0
    while i < len(lines):
        line = lines[i].rstrip()
        m = head.match(line)
        if m and i + 1 < len(lines) and lines[i + 1].startswith(("---", "===")):
            cur = [m.group(1), m.group(2).strip(), []]
            sections.append(cur)
            i += 2
            continue
        if cur is None and line.startswith("1. OBJETIVO"):
            cur = ["1", "OBJETIVO PRINCIPAL", []]
            sections.append(cur)
        if cur is not None:
            if line.startswith("- "):
                text, j = line[2:], i + 1
                while j < len(lines) and lines[j].startswith("  ") and lines[j].strip():
                    text += " " + lines[j].strip()
                    j += 1
                cur[2].append(text.strip())
            elif line.startswith("CAPACIDADE:"):
                cur[2].append(line[len("CAPACIDADE:"):].strip())
        i += 1
    return sections


def e(code, note="", count=1):
    return [(code, note)] * count


# ------------------------------------------------------------------------------------------------ estados por seção
S = {}
S["1"] = [("T", "mantida; regressão V2 passou"), ("N", "só pelo Termux"), ("N", "ponte Termux"),
          ("P", "faltam HID, câmera/áudio nativos, AR, saúde, VPN, widgets"),
          ("N", "Python, Node, TS, C/C++, Rust, Go no Termux"), ("P", "BT, USB, serial, NFC sem hardware"),
          ("P", "sem runtime próprio: API estilo OpenAI, WASM ou Termux"), ("T", "servidor HTTP/HTTPS/WS; serviços Linux não"),
          ("P", "agendador e eventos; sem motor de fluxos"), ("P", "ver seções 9 e 14"),
          ("P", "conferida por testes; não avaliada com outra IA gerando apps")]
S["2"] = [("T", ""), ("T", ""), ("T", "pacote de teste: 17/17"), ("T", ""), ("T", ""), ("T", ""),
          ("P", "o Quil não transpila; TS no Termux ou compilado antes"), ("T", "no pacote e em Worker; sem threads"),
          ("N", "Quil.python (Termux) ou Pyodide no pacote"), ("N", "Termux"), ("P", "sh isolado verificado; Bash só no Termux"),
          ("N", "ttyd no Termux"), ("N", "Termux"), ("N", "Termux"), ("P", "Rust/Go com funções; demais só por linux.run"),
          ("N", "Termux"), ("N", "Termux"), ("A", "proot-distro só manualmente, não testado"), ("T", ""), ("T", ""), ("T", ""),
          ("N", "Termux"), ("N", "Termux"), ("T", ""), ("T", ""), ("P", "só bibliotecas na página"), ("T", ""),
          ("P", "verificado na V2; não repetido inteiro"), ("N", "só a busca BLE rodou no emulador"), ("N", ""), ("N", ""), ("N", ""),
          ("P", "instrumento virtual; hardware não"), ("P", "getUserMedia verificado na V2"), ("P", "verificado na V2"),
          ("T", ""), ("T", "acelerômetro"), ("T", ""), ("T", ""), ("P", "verificadas na V2; não repetidas"), ("P", "da V2; não repetidos"),
          ("P", "imagem, PDF e quadros; codecs só por FFmpeg"), ("P", "Termux ou WASM"), ("N", "Termux ou Pyodide"),
          ("D", "root não é exigido nem oferecido"), ("T", "")]
S["3.1"] = e("N", "Termux", 4) + [("P", "arquivos do pacote precisam ser copiados ao Termux")] + e("N", "Termux", 5) + \
    e("N", "depois de instalar") + [("P", "tempo limite sim; o Termux não permite cancelar")]
S["3.2"] = e("N", "Termux", 4) + [("N", "runTypeScript, Node 22.6+"), ("N", "linux.services"), ("N", "Termux"),
                                  ("P", "volta por Promise ou servidor local; sem eventos do Node"), ("N", "não testado")]
S["3.3"] = [("T", "shell isolado; Termux não"), ("P", "só serviços do Linux são listáveis"),
            ("P", "shell encerra; Termux não cancela"), ("A", ""), ("T", "shell"), ("T", "shell"), ("T", "shell"), ("T", "shell"),
            ("T", "4 no shell, 8 no Termux"), ("P", "argumentos no Termux; sem API de variáveis"), ("T", "canais e registro por app"),
            ("P", "no Termux, processos fora de linux.services continuam"), ("N", "linux.services")]
S["3.4"] = e("T", "", 4) + [("P", "pasta de trabalho só no Termux"), ("P", "utilitários do Android; Linux completo no Termux"),
                            ("P", "pelo código do app"), ("P", "isolado não vê arquivos (só stdin)")]
S["3.5"] = e("N", "ttyd no Termux", 6) + [("N", "bytes crus para xterm.js; sem exemplo"), ("N", "Termux"), ("N", "Termux")]
S["3.6"] = [("P", "capabilities, linux.which, python.version"), ("N", "packages.install"), ("N", ""), ("N", ""), ("N", ""),
            ("T", "capabilities().abis"), ("N", ""), ("P", "só o que apt/pip/npm conferem"), ("P", "requisitos na importação"),
            ("T", "runtimes ficam no Termux"), ("N", "Termux"), ("N", "Termux")] + e("P", "instalar e chamar por linux.run", 6) + \
    [("N", "node"), ("A", "só o WASM do WebView"), ("N", "Termux"), ("T", "Quil.sql"), ("P", "llama.cpp/Ollama manual")]
S["3.7"] = e("N", "Termux", 3) + [("N", "C para wasm sem libc"), ("N", "retorna o log"), ("P", "sem executor de testes"),
                                  ("N", ""), ("N", ""), ("P", "make/cmake por linux.exec"), ("N", "")]
S["3.8"] = e("N", "pkg/pip/npm", 5) + [("A", ""), ("P", "só o que apt/pip/npm já fazem"), ("P", "repositórios padrão"),
                                       ("P", "sem API de lockfile"), ("N", "list"), ("P", "pip/npm por app; pkg é global"), ("N", "")]
S["3.9"] = [("N", "Termux"), ("P", "pasta de trabalho por app"), ("D", "avaliado: PRoot não isola; não integrado"), ("A", ""),
            ("A", ""), ("P", "variáveis dentro do script"), ("N", "linux.services"), ("A", ""), ("P", "o Termux é compartilhado")]
S["3.10"] = [("T", "WASM da página"), ("A", ""), ("A", "só os limites do WebView"), ("T", "Worker"),
             ("P", "worker.terminate, sem API"), ("P", "a página lê Quil.fs e passa ao módulo"), ("P", "mesma rede da página"),
             ("N", "C para wasm no Termux"), ("D", "WAMR/Wasmtime exigiriam NDK")]
S["4.1"] = [("N", ""), ("N", ""), ("N", "varredura rodou no emulador, sem aparelhos")] + e("N", "sem hardware", 6)
S["4.2"] = [("N", "listagem rodou vazia")] + e("N", "sem hardware", 7)
S["4.3"] = e("N", "sem hardware", 7) + [("N", "Modbus RTU incluído; quadros e CRC testados em JS")]
S["4.4"] = [("N", ""), ("N", ""), ("P", "identifica tecnologias; sem comandos brutos"), ("N", ""), ("A", "HCE"), ("N", "")]
S["4.5"] = [("T", "instrumento virtual"), ("T", "instrumento virtual"), ("N", ""),
            ("P", "som pela Web Audio; o app não vira dispositivo MIDI"), ("N", ""), ("N", "envio com atraso não medido")]
S["4.6"] = e("A", "sem Quil.hid", 3) + [("P", "leitor em modo teclado; não testado"), ("P", "teclado pela web; gamepad não verificado")]
S["4.7"] = [("P", "takePhoto/getUserMedia verificados na V2"), ("P", "MediaRecorder; câmera não gravada aqui"),
            ("P", "getUserMedia (V2)"), ("P", "restrições web; não testado"), ("P", "restrições web; não testado"),
            ("P", "depende do WebView"), ("A", ""), ("P", "biblioteca no pacote"), ("P", "modelo na página"), ("A", "CameraX")]
S["4.8"] = [("P", "MediaRecorder"), ("T", "áudio com busca (diagnóstico V2)"), ("P", "web"), ("P", "Web Audio, não testado"),
            ("A", ""), ("P", "AnalyserNode"), ("P", "FFmpeg"), ("P", "Web Audio, não testado"), ("P", "getUserMedia")]
S["4.9"] = [("T", "")] + e("N", "mesma API; não lido", 7) + [("N", "permissão própria"), ("P", "derivar do acelerômetro"),
                                                         ("T", ""), ("T", "")]
S["4.10"] = [("T", ""), ("P", "precisa verificada; aproximada não"), ("N", "campo devolvido"), ("N", "campo devolvido"),
             ("N", "campo devolvido"), ("T", ""), ("P", "em JS, com o app aberto; não testado"), ("P", "toGpx; não testado"),
             ("P", "mapas no pacote; sem motor"), ("A", "")]
S["4.11"] = e("T", "", 8) + [("T", "V2"), ("T", ""), ("T", ""), ("T", "")]
S["4.12"] = [("T", ""), ("A", "MediaProjection"), ("A", ""), ("A", ""), ("T", "media.transform")]
S["4.13"] = [("T", ""), ("P", "links e abrir arquivo; sem intents livres"), ("T", ""), ("T", ""),
             ("P", "atalho pelo menu do Quil; sem API"), ("T", ""), ("P", "arquivos e contatos"), ("T", "")]
S["4.14"] = [("T", ""), ("N", ""), ("P", "criar verificado; editor não"), ("T", "vCard"), ("T", "")]
S["4.15"] = e("T", "", 4) + [("N", "lembrete não conferido"), ("T", "")]
S["4.16"] = [("T", ""), ("T", ""), ("N", "composeSms não aberto"), ("T", ""), ("D", "sem SMS/chamada direta (documentado)")]
S["4.17"] = [("N", ""), ("N", ""), ("T", ""), ("T", "TTS"), ("T", "tts.speak({voice})"), ("N", ""), ("P", "sem serviço de acessibilidade")]
S["4.18"] = e("A", "", 5)
S["4.19"] = [("D", "avaliado: não integrado")] + e("A", "", 4) + [("T", "device.capabilities().hardware.ar")]
S["5.1"] = [("N", "Termux"), ("N", "cloudflared"), ("P", "só cloudflared"), ("N", ""), ("N", "pede confirmação"), ("N", ""),
            ("N", ""), ("P", "o túnel não autentica; use token"), ("N", ""), ("N", "permissões e confirmação")]
S["5.2"] = [("N", "Termux"), ("N", "Termux"), ("P", "gerar chave; sem listar/apagar")] + e("N", "Termux", 5)
S["5.3"] = e("T", "", 2) + [("T", "net.resolve")] + e("T", "", 4) + [("N", "multicast"), ("T", "emulador"), ("T", ""), ("T", ""),
                                                                 ("T", ""), ("P", "sem ping/traceroute nativos"),
                                                                 ("P", "HTTP/2 não verificado; HTTP/3 ausente"),
                                                                 ("T", "MQTT 3.1.1 contra broker de teste")]
S["5.4"] = e("T", "", 7) + [("T", "corpo até 16 MB"), ("P", "sem resposta em fluxo"), ("P", "autoassinado; não importa certificado"),
                            ("T", ""), ("P", "sessões a cargo do app"), ("T", "teste unitário"), ("T", ""), ("T", "dois juntos"),
                            ("P", "em segundo plano verificado na V2")]
S["5.5"] = [("D", "avaliado: não implementado")] + e("A", "", 5)
S["5.6"] = [("T", ""), ("P", "com permissão background; não testado fora da tela"), ("T", "retomar e cancelar; pausar = cancelar"),
            ("T", ""), ("T", "três juntos"), ("T", ""), ("T", "teste unitário"), ("T", "")]
S["6.1"] = e("T", "", 8) + [("N", "chave com autenticação"), ("T", "")]
S["6.2"] = e("T", "", 10)
S["6.3"] = e("T", "", 4) + [("P", "SQL + user_version pelo app"), ("T", ""), ("T", ""), ("P", "via backup e arquivos"), ("A", ""),
                            ("T", "FTS4"), ("D", "DuckDB só em WASM na página"), ("P", "só em WASM na página"), ("T", "Quil.vector")]
S["6.4"] = e("T", "", 5) + [("D", "recusados com unsupported_format"), ("T", ""), ("T", ""), ("T", "teste unitário"), ("T", "")]
S["6.5"] = [("T", ""), ("T", ""), ("T", ""), ("N", "qualidade não medida"), ("N", "efeito não conferido"),
            ("P", "dimensões verificadas; EXIF não"), ("P", "web ou FFmpeg"), ("P", "web ou FFmpeg"), ("T", ""), ("T", ""),
            ("N", "FFmpeg"), ("N", "FFmpeg no Termux"), ("A", "OpenCV"), ("D", "sem MediaCodec direto"), ("A", "")]
S["6.6"] = [("P", "imprimir > salvar em PDF"), ("P", "página vira imagem"), ("A", ""), ("P", "biblioteca no pacote"),
            ("P", "JavaScript do app"), ("P", "APIs da web"), ("P", "bibliotecas no pacote"), ("P", "pdftotext no Termux"),
            ("P", "HTML + impressão"), ("P", "bibliotecas no pacote")]
S["6.7"] = [("N", "Tesseract"), ("N", ""), ("P", "só texto"), ("N", ""), ("N", ""), ("D", "Tesseract no Termux; sem ML Kit"), ("N", "")]
S["6.8"] = e("N", "git no Termux", 10) + [("P", "token em texto puro no Termux"), ("N", ""), ("D", "git nativo no Termux")]
S["6.9"] = [("T", "diálogo"), ("T", ""), ("P", "PDF pronto abre no visualizador"), ("N", ""), ("N", ""), ("N", ""), ("N", "")]
S["7.1"] = [("P", "modelo roda fora da página"), ("P", "idem"), ("P", "cliente verificado com servidor falso"), ("P", "idem"),
            ("P", "via LLM"), ("P", "multimodal no servidor"), ("A", ""), ("N", "voz do Android"), ("A", ""), ("P", "idem"),
            ("A", ""), ("T", "onToken, servidor falso"), ("N", "signal"), ("P", "no Termux"), ("A", ""), ("P", "no Termux"),
            ("P", "manual no Termux"), ("P", "onnxruntime-web no pacote"), ("A", ""), ("P", "MediaPipe web no pacote"),
            ("A", ""), ("A", ""), ("A", "")]
S["7.2"] = [("P", "Quil.files"), ("P", "client.models()"), ("P", "Quil.download"), ("P", "Quil.fs"), ("T", "SHA-256")] + \
    e("A", "sem Quil.models", 6) + e("P", "depende do runtime", 3) + [("A", "")]
S["7.3"] = [("T", ""), ("T", ""), ("P", "busca exata, sem índice aproximado"), ("T", ""), ("P", "embeddings externos"),
            ("P", "peças sem pipeline"), ("P", "criar, limpar, contar"), ("T", ""), ("T", "")]
S["8.1"] = [("T", ""), ("N", "repetição não disparada"), ("T", ""), ("T", ""), ("N", "requireNetwork gravado, condição não forçada"),
            ("N", ""), ("P", "carregando, rede, não tarifada"), ("D", "AlarmManager; sem WorkManager"), ("T", "AlarmManager inexato"),
            ("T", "reinício do emulador: recriado e disparado")]
S["8.2"] = [("P", "keepAlive + WakeLock (8 h)"), ("T", ""), ("T", ""), ("N", ""), ("P", "device.resources"), ("A", ""),
            ("P", "o app grava o estado"), ("N", "limpeza na remoção"), ("N", "")]
S["8.3"] = [("T", ""), ("T", ""), ("P", "só ipc"), ("T", ""), ("T", ""), ("N", "evento power"), ("P", "usb/midi/nfc"),
            ("T", "saída do shell"), ("T", "onrequest"), ("A", ""), ("P", "visibilitychange")]
S["8.4"] = [("A", "sem Quil.automation"), ("P", "código do app"), ("P", "código do app"), ("P", "condições do agendador"),
            ("P", "agendador e eventos"), ("N", "Termux"), ("P", "logs.add"), ("A", "")]
S["8.5"] = [("T", ""), ("T", ""), ("P", "lista quem ouve"), ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("T", "teste unitário"), ("T", "")]
S["8.6"] = [("D", "avaliado: não implementado"), ("A", ""), ("A", ""), ("A", ""), ("P", "notificações e atalho"), ("A", "")]
S["8.7"] = [("T", ""), ("T", ""), ("T", ""), ("A", ""), ("T", ""), ("T", ""), ("P", "sem histórico de versões"), ("T", ""),
            ("P", "entre aparelhos não testado")]
S["9.1"] = [("D", "coberto por termux"), ("D", "termux"), ("D", "WASM é parte da web"), ("D", "termux + confirmação"),
            ("D", "shell.sandbox / termux"), ("D", "background"), ("D", "shell.sandbox"), ("D", "termux + network.loopback"),
            ("D", "termux"), ("D", "termux + confirmação"), ("D", "bluetooth"), ("D", "bluetooth"), ("D", "usb"), ("D", "usb"),
            ("D", "nfc"), ("D", "midi"), ("A", "sem HID"), ("D", "termux"), ("D", "termux + network.server + confirmação"),
            ("A", "sem VPN"), ("D", "network.server + confirmação (lanOnly:false)"), ("D", "network.local / network.server"),
            ("D", "só a própria tela"), ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("A", ""), ("A", ""), ("A", ""),
            ("D", "sem permissão própria"), ("D", "sem permissão própria"), ("D", "chaves são do próprio app"),
            ("D", "cofre é do próprio app"), ("D", "schedule"), ("D", "ipc"), ("D", "backup só do próprio app"),
            ("A", "instalar APK não é oferecido")] + e("T", "", 4) + [("T", "só desta vez"), ("T", ""), ("T", ""), ("T", ""),
                                                                   ("T", ""), ("T", "")]
S["9.2"] = e("T", "", 4) + [("P", "pkg é global"), ("T", ""), ("P", "WebRTC fora da CSP"), ("T", ""),
                            ("P", "só shell e Termux têm processo próprio"), ("A", ""), ("N", "cota de 16 GB não exercitada"),
                            ("T", "teste unitário"), ("T", ""), ("P", "prazos e limites"),
                            ("P", "no Termux os apps com permissão compartilham tudo"), ("T", "")]
S["9.3"] = e("T", "", 12) + [("P", "CSP; no Termux o app baixa o que quiser"), ("P", "confirmação e repositórios"), ("T", ""),
                             ("P", "por método; sem fuzzing"), ("P", "documentado; WebRTC não bloqueado"), ("T", "")]
S["9.4"] = e("T", "", 3) + [("P", "conexões, servidores, downloads; cada pedido HTTP não")] + e("T", "", 8)
S["9.5"] = [("T", "device.resources"), ("T", ""), ("T", ""), ("A", ""), ("P", "teto fixo"), ("P", "scheduler.list"),
            ("P", "cotas fixas"), ("A", ""), ("T", ""), ("N", "evento memory"), ("P", "o app decide")]
S["10"] = e("T", "", 3) + [("P", "não transpila"), ("T", ""), ("P", "arquivos; rodar exige copiar ao Termux"), ("P", "idem"),
                           ("P", "idem"), ("P", "o app não abre um .db do pacote direto"), ("P", "até 512 MB por arquivo"),
                           ("T", ""), ("T", ""), ("P", "não resolve"), ("T", ""), ("T", ""), ("P", "não executa"), ("T", ""),
                           ("A", ""), ("A", ""), ("T", "")] + e("T", "", 3) + [("P", "informativo"), ("P", "informativo"), ("T", ""),
                                                                           ("T", ""), ("T", "aviso"), ("T", "aviso")] + \
    e("A", "", 5) + [("T", ""), ("A", "sem campo; a skill exige plano B"), ("T", ""), ("T", "")]
S["11"] = e("T", "", 10) + [("D", "sem NDK"), ("D", "sem JNI"), ("D", "sem C/C++"), ("T", ""), ("T", "serviço isolado"),
                            ("D", "WASM do WebView"), ("D", "Termux externo"), ("P", "shell e Termux"), ("P", "pkg/pip/npm"),
                            ("A", ""), ("P", "limites e recursos"), ("T", ""), ("P", "venv/pasta por app"), ("N", ""), ("T", ""),
                            ("T", "")]
S["12"] = [("T", ""), ("T", ""), ("T", ""), ("D", "sem runtimes nativos no APK"), ("D", ""), ("D", ""), ("T", ""),
           ("N", "Termux"), ("D", ""), ("T", ""), ("N", "Termux"), ("N", "RUN_COMMAND"),
           ("P", "ver 'APK' na evidência"), ("P", "ver 'APK' na evidência"), ("T", ""),
           ("P", "instalação direta; políticas da Play não analisadas")]
S["13"] = e("T", "documentado", 23) + [("T", ""), ("P", "nem todos com texto"), ("T", ""), ("T", ""), ("T", ""),
                                       ("P", "nos guias"), ("P", "parte"), ("P", "parte"), ("P", "lista geral"),
                                       ("P", "por módulo, não por método"), ("T", "† = desde 2.0"), ("P", "Android 10+ geral"),
                                       ("T", ""), ("T", ""), ("P", "sem categoria 'experimental'"), ("T", ""), ("T", ""),
                                       ("T", ""), ("T", "")]
S["14"] = e("T", "", 6) + [("P", "Termux e OCR não cancelam"), ("P", "nem todas"), ("P", "download, IA, shell")] + e("T", "", 9) + \
    [("P", "linux.which/python.version"), ("T", ""), ("T", ""), ("P", "sem marcação própria"), ("T", "")]
S["15"] = [("T", ""), ("P", "diagnóstico no emulador"), ("A", "sem androidTest"), ("T", ""), ("T", ""), ("T", ""), ("A", ""),
           ("A", ""), ("A", ""), ("T", "shell e download"), ("P", "downloads e servidores simultâneos"), ("T", ""), ("T", ""),
           ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("P", "Termux ausente; hardware só listado"), ("T", ""),
           ("A", ""), ("A", ""), ("A", ""), ("A", ""), ("A", ""), ("A", ""), ("T", "emulador"), ("T", "IPC"),
           ("P", "caminhos e origem; shell isolado"), ("T", ""), ("T", ""), ("T", ""), ("T", "sdk-check"), ("T", "dts-check"),
           ("P", "indireta"), ("T", "SkillTest"), ("P", "sem cruzar o schema"), ("T", ""), ("P", "parcial"), ("T", "validate.mjs")]
S["17"] = [("T", "61 métodos e 54 funções da V2 presentes"), ("T", ""), ("T", ""), ("T", "validador"), ("T", "estado por módulo"),
           ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("T", ""), ("P", "Termux é compartilhado entre apps"),
           ("P", "confirmação; sem análise de segurança"), ("T", "confirmação"), ("T", ""), ("T", ""),
           ("P", "inventário feito; tela de licenças não"), ("T", "docs/DEPENDENCIAS.md"), ("T", ""), ("P", "sem medição"),
           ("T", ""), ("T", ""), ("P", "StrictMode não rodado"), ("P", "não medido"), ("P", "Termux fora do alcance"), ("T", ""),
           ("T", ""), ("A", "NÃO cumprido: há itens sem validação")]
S["18"] = [("N", ""), ("N", ""), ("T", "CRM de exemplo: 26/26"), ("N", ""), ("N", ""), ("N", ""), ("N", ""), ("T", "cofre de notas"),
           ("N", "Termux"), ("N", ""), ("N", "Termux"), ("N", "Termux"), ("N", "Termux"), ("T", ""), ("T", ""), ("T", ""),
           ("P", "agendador e eventos"), ("P", "MQTT/TCP verificados; hardware não"), ("N", ""), ("N", ""), ("N", ""), ("N", ""),
           ("N", ""), ("N", ""), ("N", ""), ("P", "API ou modelo na página"), ("P", "idem"), ("P", "vetores + embeddings externos"),
           ("N", ""), ("P", "web/FFmpeg"), ("P", "web/FFmpeg"), ("P", "web/FFmpeg"), ("A", ""), ("N", ""), ("N", ""), ("N", ""),
           ("P", "sem ping nativo"), ("N", ""), ("T", ""), ("T", ""), ("T", "")]

SKIPPED = {"16"}  # a ordem de implementação repete os módulos das seções 3 a 9



# ------------------------------------------------------------------ revisões da 3.5.0 (índice 0-based na seção)
REVISOES_35 = {
    ('1', 0): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('1', 1): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('1', 2): ('P', 'faltam HID e áudio nativo; realidade aumentada não validada'),
    ('1', 3): ('P', 'Python, Node, TS, C/C++ testados; Rust e Go não'),
    ('1', 4): ('P', 'BLE e MIDI virtuais; USB, serial e NFC sem hardware'),
    ('1', 5): ('P', 'ONNX e OCR nativos testados; LLM só por Termux ou API'),
    ('1', 7): ('P', 'agendador com scripts isolados; sem motor de fluxos'),
    ('10', 3): ('T', 'Quil.ts transpila'),
    ('10', 5): ('P', 'Python por Pyodide (texto lido do pacote) ou Termux'),
    ('10', 9): ('P', 'ONNX copiado para a pasta privada; até 512 MB por arquivo'),
    ('10', 12): ('T', 'campo dependencies com SHA-256 (testado)'),
    ('10', 23): ('T', 'runtimes embutidos liberados e versão exigida'),
    ('10', 24): ('T', 'dependencies verificadas e listadas em Detalhes'),
    ('11', 19): ('P', 'Quil.models: listar, carregar, executar, fechar'),
    ('12', 7): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('12', 10): ('T', 'Termux'),
    ('12', 11): ('T', 'RUN_COMMAND'),
    ('12', 13): ('P', '28 bibliotecas de 64 bits alinhadas (verificação estática); sem aparelho de 16 KB'),
    ('15', 1): ('T', 'diagnósticos no emulador e testes instrumentados'),
    ('15', 2): ('T', 'androidTest: isolamento, revogação, WASI, benchmarks'),
    ('15', 6): ('T', 'BenchmarkTest'),
    ('15', 7): ('T', 'PSS do Quil e do renderizador'),
    ('15', 20): ('T', 'pacote adulterado recusado; versão de runtime incompatível bloqueia'),
    ('15', 23): ('T', 'memory_limit no processo isolado'),
    ('15', 24): ('T', 'widget e script agendado com o processo encerrado'),
    ('15', 28): ('T', 'IsolationTest: dois apps abertos ao mesmo tempo'),
    ('17', 19): ('P', 'medido (docs/BENCHMARKS.md); sem metas definidas'),
    ('18', 32): ('N', 'medição em RA não validada'),
    ('2', 6): ('T', 'Quil.ts embutido e Termux'),
    ('2', 8): ('T', 'Pyodide embutido e Termux'),
    ('2', 9): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('2', 10): ('T', 'Bash no Termux; sh isolado'),
    ('2', 11): ('T', 'ttyd no Termux: PTY e redimensionamento'),
    ('2', 12): ('T', 'init a merge, clone, push e pull'),
    ('2', 13): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('2', 15): ('T', 'instalar, listar e buscar pacotes'),
    ('2', 21): ('T', 'execução, SCP, SFTP e encaminhamento contra sshd local'),
    ('2', 28): ('P', 'BLE testado com periférico virtual; clássico não'),
    ('2', 33): ('T', 'CameraX: foto e vídeo no emulador'),
    ('2', 34): ('T', 'gravação de tela com microfone; getUserMedia na V2'),
    ('2', 42): ('P', 'ONNX nativo testado; LLM pelo Termux'),
    ('2', 43): ('P', 'Python no Termux e embutido (biblioteca padrão); NumPy não testado'),
    ('3.1', 0): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.1', 1): ('T', 'Quil.python.call e Quil.pyodide.run'),
    ('3.1', 2): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.1', 3): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.1', 6): ('T', 'venv no Termux'),
    ('3.1', 7): ('T', 'run e runFile'),
    ('3.10', 1): ('T', 'WASI preview1 próprio no processo isolado (teste instrumentado)'),
    ('3.10', 2): ('T', 'tempo e memória: erros timeout e memory_limit testados'),
    ('3.10', 4): ('T', 'o processo isolado é encerrado no tempo limite'),
    ('3.10', 5): ('T', 'arquivos virtuais entregues e devolvidos (teste WASI)'),
    ('3.10', 6): ('T', 'o módulo isolado não tem rede'),
    ('3.10', 7): ('T', 'C para wasm no Termux executado'),
    ('3.2', 0): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.2', 1): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.2', 2): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.2', 4): ('T', 'runTypeScript e Quil.ts'),
    ('3.2', 5): ('T', 'linux.services'),
    ('3.3', 12): ('T', 'linux.services'),
    ('3.5', 0): ('T', 'ttyd'),
    ('3.5', 1): ('T', 'ttyd'),
    ('3.5', 2): ('T', 'ttyd'),
    ('3.5', 3): ('T', 'ttyd'),
    ('3.5', 4): ('T', 'redimensionamento verificado'),
    ('3.5', 7): ('T', 'Bash no Termux'),
    ('3.5', 8): ('T', 'iniciar e parar a sessão'),
    ('3.6', 1): ('T', 'packages.install no Termux'),
    ('3.6', 7): ('P', 'dependências do pacote por SHA-256 (testado); apt/pip/npm conferem as suas'),
    ('3.6', 8): ('P', 'requisitos e versão de runtime conferidos na importação'),
    ('3.6', 10): ('T', 'Termux e Pyodide'),
    ('3.6', 11): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.6', 18): ('T', 'Node no Termux e Quil.wasm.script isolado'),
    ('3.6', 19): ('T', 'Quil.wasm em processo isolado, com WASI'),
    ('3.6', 20): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.6', 22): ('P', 'ONNX nativo; llama.cpp manual'),
    ('3.7', 0): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.7', 2): ('T', 'Quil.ts transpila (testado)'),
    ('3.7', 3): ('T', 'C para wasm executado na página e no processo isolado'),
    ('3.7', 7): ('T', 'artefato .wasm produzido e executado'),
    ('3.8', 0): ('T', 'pkg no Termux'),
    ('3.8', 1): ('T', 'pkg upgrade sem perguntas interativas'),
    ('3.8', 3): ('T', 'list e search'),
    ('3.8', 4): ('T', 'resolução do apt'),
    ('3.8', 9): ('T', 'list'),
    ('3.8', 11): ('P', 'pkg testado; pip e npm pela internet não'),
    ('3.9', 0): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('3.9', 6): ('T', 'linux.services'),
    ('4.1', 1): ('T', 'periférico BLE virtual no emulador'),
    ('4.1', 2): ('T', 'periférico BLE virtual'),
    ('4.1', 3): ('T', 'inclusive o aviso de desconexão'),
    ('4.1', 4): ('T', 'leitura, escrita com e sem resposta'),
    ('4.1', 5): ('T', 'descoberta de serviços'),
    ('4.1', 6): ('T', 'periférico virtual'),
    ('4.1', 7): ('T', 'periférico virtual'),
    ('4.1', 8): ('N', 'programa para ESP32 incluído, não compilado'),
    ('4.12', 1): ('P', 'gravação com consentimento; sem captura de quadro único da tela inteira'),
    ('4.12', 2): ('T', 'limite de tempo, parada pelo app e pela notificação, com microfone'),
    ('4.18', 0): ('T', 'plataforma do Android 14+ (testado no 17)'),
    ('4.18', 1): ('T', 'leitura de 5 tipos e totais'),
    ('4.18', 2): ('T', 'gravação de 5 tipos'),
    ('4.18', 3): ('T', 'sessões de exercício'),
    ('4.18', 4): ('T', 'permissão por app no Quil mais autorização do Android'),
    ('4.19', 0): ('N', 'ARCore integrado; o emulador não cria sessões'),
    ('4.19', 1): ('N', 'detecção de planos não validada'),
    ('4.19', 2): ('P', 'só marcadores e linhas sobre a imagem; não validado'),
    ('4.19', 3): ('N', 'medição em RA não validada'),
    ('4.7', 0): ('T', 'CameraX no emulador'),
    ('4.7', 1): ('T', 'vídeo com limite de duração'),
    ('4.7', 2): ('T', 'tela nativa com pré-visualização'),
    ('4.7', 3): ('N', 'frontal/traseira não exercitado'),
    ('4.7', 4): ('P', 'resolução fixa (HD no vídeo)'),
    ('4.7', 5): ('N', 'parâmetro zoom não exercitado'),
    ('4.7', 7): ('P', 'leitura de imagem testada; ao vivo analisou quadros, sem código físico'),
    ('4.7', 9): ('T', 'Quil.camera.capture e scan'),
    ('5.2', 0): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('5.2', 1): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('5.2', 3): ('T', 'SCP e SFTP'),
    ('5.2', 4): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('5.2', 5): ('T', 'Termux 0.118.3 no emulador (diagnóstico 19/19)'),
    ('5.2', 6): ('T', 'sshd local no Termux'),
    ('5.5', 0): ('T', 'interface tun0 do WireGuard'),
    ('5.5', 1): ('T', 'aperto de mão e HTTP pelo túnel contra servidor de teste'),
    ('5.5', 3): ('T', 'WireGuard'),
    ('5.5', 4): ('T', 'só o UID do Quil entrou na VPN (dumpsys)'),
    ('6.7', 0): ('T', 'Tesseract nativo'),
    ('6.7', 1): ('T', '95% de confiança no teste'),
    ('6.7', 3): ('N', 'foto da câmera + OCR não testados juntos'),
    ('6.7', 4): ('T', 'por+eng'),
    ('6.7', 6): ('T', 'tudo no aparelho'),
    ('6.8', 0): ('T', 'git no Termux'),
    ('6.8', 1): ('T', 'git no Termux'),
    ('6.8', 2): ('T', 'git no Termux'),
    ('6.8', 3): ('T', 'git no Termux'),
    ('6.8', 4): ('T', 'git no Termux'),
    ('6.8', 5): ('T', 'git no Termux'),
    ('6.8', 6): ('T', 'git no Termux'),
    ('6.8', 7): ('T', 'git no Termux'),
    ('6.8', 8): ('T', 'git no Termux'),
    ('7.1', 0): ('T', 'modelos ONNX'),
    ('7.1', 1): ('T', 'ONNX em processo isolado'),
    ('7.1', 4): ('P', 'por LLM ou modelo ONNX do app'),
    ('7.1', 5): ('P', 'multimodal no servidor ou ONNX do app (não testado com visão)'),
    ('7.1', 6): ('P', 'com detector ONNX do app (não testado)'),
    ('7.1', 8): ('P', 'com modelo ONNX do app (não testado)'),
    ('7.1', 10): ('P', 'limite de 2 modelos e tamanho; processo isolado'),
    ('7.1', 15): ('T', 'ONNX e OCR offline'),
    ('7.1', 17): ('T', 'ONNX Runtime 1.32 com telemetria desativada'),
    ('7.2', 0): ('T', 'arquivo na pasta privada (fs ou download)'),
    ('7.2', 1): ('T', 'Quil.models.list'),
    ('7.2', 5): ('P', 'só ONNX'),
    ('7.2', 12): ('T', 'Quil.models'),
    ('8.6', 1): ('T', 'Quil.widgets.update'),
    ('8.6', 2): ('T', 'botão do widget abre o app com a ação'),
    ('8.6', 3): ('T', 'visto na tela inicial'),
    ('8.6', 5): ('T', 'AppWidget do Android com fixação'),
    ('8.7', 6): ('T', 'Detalhes > Versões anteriores, código e dados'),
    ('9.1', 19): ('T', 'permissão vpn'),
    ('9.1', 28): ('T', 'health.read'),
    ('9.1', 29): ('T', 'health.write'),
    ('9.2', 9): ('P', 'memória e tempo no WASM isolado; modelos em processo próprio'),
    ('9.2', 14): ('P', '28 vetores bloqueados em teste instrumentado; no Termux os apps com permissão compartilham tudo'),
}

for (_sec, _i), _estado in REVISOES_35.items():
    S[_sec][_i] = _estado


def main():
    sections = spec_sections()
    problems, rows = [], []
    for sid, title, items in sections:
        if sid in SKIPPED or not items:
            continue
        states = S.get(sid)
        if states is None or len(states) != len(items):
            problems.append(f"seção {sid}: {len(items)} itens, {0 if states is None else len(states)} estados")
            continue
        for n, (item, (code, note)) in enumerate(zip(items, states), 1):
            rows.append((sid, title, n, item, code, note))
    extra = set(S) - {s[0] for s in sections}
    if problems or extra:
        sys.exit("\n".join(problems + [f"estados sem seção: {sorted(extra)}" if extra else ""]))

    total = collections.Counter(r[4] for r in rows)
    out = [TEXT.read_text(encoding="utf-8").rstrip(), ""]

    def gaps(code, heading):
        out.extend([f"### {heading} ({total[code]})", ""])
        by = collections.OrderedDict()
        for sid, title, n, item, c, note in rows:
            if c == code:
                by.setdefault(f"{sid} {title}", []).append(item.rstrip(".") + (f" — {note}" if note and code != "A" else (f" ({note})" if note else "")))
        for key, items in by.items():
            out.append(f"- **{key}:** " + "; ".join(items) + ".")
        out.append("")

    summary = ["## Cobertura da especificação", "",
               f"{len(rows)} itens (todas as listas das seções 1–15, 17 e 18; a seção 16 é a ordem de implementação e repete "
               "os módulos). Estados: " + " · ".join(f"{NAMES[k]} **{total[k]}** ({round(100 * total[k] / len(rows))}%)" for k in "TNPAD") + ".", "",
               "\"Verificado\" = executado (emulador, teste automatizado ou, em itens de documentação, presença conferida). "
               "Nada foi verificado em aparelho físico.", "",
               "| Seção | ✅ | 🟡 | 🟠 | ❌ | ↔ |", "|---|--:|--:|--:|--:|--:|"]
    per = collections.OrderedDict()
    for sid, title, *_ in rows:
        per.setdefault((sid, title), collections.Counter())
    for sid, title, n, item, code, note in rows:
        per[(sid, title)][code] += 1
    summary += [f"| {sid} {title} | " + " | ".join(str(c[k]) for k in "TNPAD") + " |" for (sid, title), c in per.items()]
    marker = "<!-- COBERTURA -->"
    head = out[0]
    if marker not in head:
        sys.exit("texto sem o marcador <!-- COBERTURA -->")
    out = [head.replace(marker, "\n".join(summary)), ""]
    out += ["## Anexo A — o que falta, item por item", ""]
    gaps("A", "Ausente")
    gaps("D", "Desvio declarado")
    gaps("P", "Parcial")
    gaps("N", "Implementado, não validado")
    out += ["## Anexo B — matriz completa", ""]
    current = None
    for sid, title, n, item, code, note in rows:
        if current != sid:
            current = sid
            out += ["", f"### {sid} {title}", "", "| # | Item | Estado | Observação |", "|--:|---|---|---|"]
        out.append(f"| {n} | {item.replace('|', '/')} | {NAMES[code]} | {note} |")
    OUT.write_text("\n".join(out) + "\n", encoding="utf-8", newline="\n")
    print(len(rows), "itens;", dict(total))


if __name__ == "__main__":
    main()
