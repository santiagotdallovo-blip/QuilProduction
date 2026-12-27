#!/usr/bin/env python3
"""Gera as partes derivadas da skill a partir do código do app e monta o que vai dentro do APK.

  python tools/build-skill.py            # regrava tudo
  python tools/build-skill.py --check    # falha se algo gerado estiver desatualizado

Gera: references/permissions.md (do QuilPermission.kt), references/errors.md (dos códigos no Kotlin e no SDK),
references/api/methods.md e scripts/api.json (do SDK), e em app/src/main/assets/skill/: essencial.md, completa.md,
quil-app-builder.zip e skill.json (versão e resumos).
"""
import hashlib
import io
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "app/src/main"
KT = APP / "java/com/santiovox/quilproduction"
SKILL = ROOT / "skill/quil-app-builder"
ASSETS = APP / "assets/skill"

ERRORS = {
    "already": 'Não há o que fazer: por exemplo, `Quil.termux.internal.migrate()` num app que já usa o Linux do Quil.',
    "audio_busy": 'O som está em uso por uma ligação ou outro app: tente de novo depois.',
    "bad_document": 'O documento está danificado, incompleto ou não é do formato que a extensão diz.',
    "changed": 'Outra pessoa entrou no app enquanto a sessão era guardada: nada foi gravado por cima. Guarde de novo.',
    "denied": 'O usuário não autorizou o vínculo na página do serviço. Siga sem ele e só peça de novo se o usuário tocar.',
    "empty": 'O documento não tem texto (por exemplo, um PDF só de imagens): ofereça OCR com `Quil.ocr`.',
    "linux_install_failed": 'O Linux que vem no Quil não ficou pronto (a mensagem traz o fim da saída). Quase sempre é falta de espaço: libere e tente de novo.',
    "migrate_failed": 'A passagem do ambiente antigo para o Linux do Quil falhou e nada mudou: o antigo continua valendo.',
    "missing_volume": 'Falta uma parte do arquivo dividido (a mensagem diz qual): todas precisam estar na mesma pasta.',
    "password": 'O arquivo tem senha, ou a senha passada em `password` está errada. Peça a senha ao usuário; não a guarde.',
    "quota": 'O navegador do aparelho não aceitou o tamanho dos dados do app que vieram na cópia ou do outro aparelho.',
    "unsupported_encryption": 'Tipo de cifra que o Quil não abre: RAR com senha e misturas raras de zip. Descompacte em outro programa ou use zip AES ou 7z.',
    "ambiguous": 'Mais de um app instalado oferece a linguagem ou o motor pedido: informe `from` com o id do app (a mensagem lista as opções).',
    "ar_install": "O Google Play vai instalar o Google Play Services para RA; volte ao app e tente de novo. `mode: 'sensors'` ou `'3d'` funciona sem ele.",
    "bad_code": 'O código para continuar em outro aparelho foi digitado errado (32 letras e números).',
    "bad_engine": 'O módulo do motor não exporta `create(host)`.',
    "bad_peer": 'Quem respondeu na rede não é o Quil do outro aparelho; gere outro código.',
    "checksum_mismatch": 'A imagem da distribuição baixada não confere com o SHA-256 publicado e foi apagada. Tente de novo; se repetir, a rede está alterando o arquivo.',
    "compiler_error": 'O compilador da linguagem falhou ou não devolveu `{js, diagnostics}`: é defeito do compilador, não do programa (erros do programa vêm em `diagnostics`).',
    "json_incomplete": 'O modelo parou antes de fechar o JSON pedido em `json`: aumente `maxTokens` ou simplifique o esquema.',
    "missing_actions": '`Quil.interface.ready()` não trouxe todas as ações essenciais (`status().essential`); a tela original do Quil volta se elas não vierem.',
    "no_lock": 'O perfil do usuário não tem PIN nem digital; ele pode pôr um em Ajustes → Perfis do Quil. Siga sem a confirmação ou explique por que precisa.',
    "not_empty": 'A pasta escolhida pelo usuário não está vazia: use `removeEntry(nome, { recursive: true })` só depois de confirmar com ele.',
    "not_signed_in": 'Ninguém entrou neste app: chame `Quil.login()` a partir de um toque.',
    "permission_revoked": 'O usuário retirou a permissão no meio da operação, que foi encerrada.',
    "refused": 'O outro lado recusou: código de continuidade já usado ou vencido, ou o Android não abriu a janela compacta (o app precisa estar à vista e o recurso ligado).',
    "tampered": 'O que chegou do outro aparelho veio incompleto ou alterado e foi descartado; nada mudou aqui. Envie de novo.',
    "too_many_attempts": 'Muitas tentativas seguidas com código ou PIN errado: espere o tempo que a mensagem diz.',
    "type_mismatch": 'Foi pedido um arquivo onde há uma pasta, ou o contrário (em `showDirectoryPicker`, vira `TypeMismatchError`).',
    "unreachable": 'O outro aparelho não respondeu: os dois precisam estar na mesma rede, com o código ainda aberto na tela. Sem rede comum, envie por arquivo.',
    "termux_internal_needs_allow": "O Linux nativo exige a permissão termux em Permitir (não \"só desta vez\"): peça para ajustar em Detalhes do app.",
    "trusted_mode_off": "O Linux nativo (proot) só roda com o Modo de código confiável, que só o usuário liga em Ajustes; sem ele use a máquina virtual (backend 'linux') ou Python/Node isolados. Não peça ao usuário para ligar sem explicar o risco.",
    "lock_invalid": "O lock de dependências não tem o formato quil-lock/2 ou está incompleto (a mensagem diz o que falta).",
    "lock_tampered": "O digest do lock não confere com o conteúdo: foi editado depois de gerado. Nada foi alterado.",
    "hash_mismatch": "Um arquivo (roda pip ou tarball npm) não tem o hash do lock. Nada foi instalado; o ambiente de antes foi mantido.",
    "abi_mismatch": "O pacote é de outro Python, Node, sistema ou arquitetura que o deste app (veja expected/actual em details). Nada foi alterado.",
    "engine_mismatch": "O lock é de outro Linux (nativo × interno) que o deste app. Gere o lock no mesmo tipo de Linux.",
    "artifact_missing": "O arquivo do pacote não está no depósito ou no cache do app e o modo offline não deixa baixar.",
    "version_unavailable": "O repositório não oferece mais a versão exata pedida (o Termux e o Alpine só guardam a mais recente).",
    "build_blocked": "A entrada exigiria compilar o pacote; a restauração só usa rodas e pacotes prontos, conferidos por hash.",
    "license_denied": "A política de licenças passada a Quil.packages.restore recusou algum pacote (details traz quais).",
    "restore_failed": "A restauração falhou; o ambiente de antes foi mantido (e.rolledBack). details traz o motivo.",
    "manager_missing": "Python, Node ou o gerenciador pedido não está instalado neste app (instale com Quil.packages.install).",
    "deps_failed": "A saída de uma ferramenta de dependências veio em formato inesperado.",
    "language_missing": "A linguagem pedida não está instalada neste Linux e a chamada proibiu instalar (install:false), ou ela não existe no repositório deste Linux. Quil.languages.ensure(id) instala; Quil.languages.list() diz o que existe.",
    "install_failed": "A instalação da linguagem falhou ou o programa não executa depois de instalado (a mensagem traz o motivo dado pelo gerenciador de pacotes). Se o repositório estava sendo publicado naquele minuto, o Quil já esperou e tentou de novo até três vezes. Se o erro for \"CANNOT LINK EXECUTABLE\", o Quil já tentou atualizar os pacotes uma vez; tente de novo ou Quil.termux.internal.reset().",
    "termux_install_failed": "A preparação do Linux do Quil falhou (a mensagem traz o fim da saída); tente de novo ou Quil.termux.internal.reset().",
    "spawn_failed": "O Android não deixou iniciar o programa (o número do erro vem na mensagem).",
    "bad_shader": "O shader do papel de parede animado não compila neste aparelho (a mensagem traz o erro do compilador GLSL).",
    "permission_denied": "O usuário negou (ou revogou) a permissão em e.permission.",
    "permission_not_permanent": "Agendamentos exigem \"Permitir sempre\" (e.permission) — peça para ajustar em Detalhes do app.",
    "tts_voice": "A voz pedida não existe neste aparelho (veja Quil.tts.voices()).",
    "unknown_permission": "Id de permissão inexistente.",
    "unknown_method": "Método nativo inexistente (nome errado em Quil.call).",
    "app_not_found": "O app foi removido enquanto rodava.",
    "internal": "Erro inesperado no Quil (registrado em Atividade).",
    "busy": "Já há uma operação igual em andamento, ou muitas ao mesmo tempo.",
    "cancelled": "Cancelado pelo usuário, por stream.close ou por revogação.",
    "limit_reached": "Limite de canais ou itens atingido.",
    "bad_args": "Parâmetros inválidos (a mensagem diz qual).",
    "bad_handle": "Canal, arquivo ou conexão já fechado.",
    "not_allowed": "O Android não permite isto agora (ex.: app fora da tela).",
    "not_found": "Arquivo, item ou aparelho não encontrado.",
    "exists": "Já existe (use overwrite quando disponível).",
    "too_large": "Dados maiores que o limite.",
    "unsupported": "O aparelho ou o Android não oferece isto.",
    "unavailable": "Indisponível nesta situação (ex.: janela flutuante).",
    "unavailable_floating": "Não funciona na janela flutuante: abra o app inteiro.",
    "timeout": "Tempo esgotado.",
    "rate_limited": "Chamadas demais em pouco tempo.",
    "io_error": "Erro de leitura ou gravação.",
    "no_space": "Pouco espaço no aparelho.",
    "quota_exceeded": "Cota de armazenamento do app atingida.",
    "bad_path": "Caminho inválido ou fora da área permitida.",
    "bad_scope": "scope deve ser private ou all.",
    "path_blocked": "Caminho protegido.",
    "is_directory": "O caminho é uma pasta.",
    "chunk_too_large": "Pedaço de arquivo grande demais.",
    "android_too_old": "Exige uma versão mais nova do Android.",
    "android_permission_denied": "Permissão do Android negada (o Quil sugere abrir as Configurações).",
    "android_special_permission_needed": "Falta um acesso especial do Android (o Quil abre a tela dele, no máximo 1 vez por minuto por app; antes de consultas automáticas, confira Quil.access.status()).",
    "bad_url": "URL inválida ou esquema não aceito.",
    "bad_port": "Porta inválida.",
    "bad_host": "Host inválido.",
    "bad_method": "Método HTTP não aceito.",
    "bad_request": "Pedido HTTP inválido.",
    "bad_redirect": "Redirecionamento inválido.",
    "redirect_blocked": "Redirecionamento recusado (redirect: 'error').",
    "too_many_redirects": "Redirecionamentos demais.",
    "too_many_requests": "Requisições simultâneas demais.",
    "body_too_large": "Corpo do pedido grande demais.",
    "response_too_large": "Resposta maior que o limite (use stream ou download).",
    "network_blocked": "Destino bloqueado pela política de rede (permissão do destino).",
    "cleartext_blocked": "http/ws só na rede local ou no próprio aparelho.",
    "network_error": "Falha de rede.",
    "tls_error": "Certificado recusado ou TLS falhou.",
    "http_error": "O servidor respondeu com erro (downloads).",
    "integrity": "SHA-256 diferente do esperado.",
    "port_in_use": "Porta ocupada.",
    "bad_token": "Token do servidor fora das regras.",
    "request_expired": "Pedido já respondido ou expirado (30 s).",
    "ws_failed": "WebSocket não conectou.",
    "backpressure": "Fila do WebSocket cheia ou fechado.",
    "closed": "Conexão encerrada.",
    "mqtt_refused": "O broker recusou.",
    "ai_http_error": "A API de IA respondeu com erro.",
    "sandbox_error": "O processo isolado falhou.",
    "unavailable_background": "O app está rodando fechado (sem tela): reabra para fazer isto.",
    "exit_nonzero": "O programa terminou com erro (e.result tem a saída).",
    "bad_package": "Nome de pacote recusado.",
    "tunnel_failed": "O serviço do link público não devolveu um endereço (a mensagem traz o texto dele).",
    "not_owner": "A porta não é de um servidor deste app (Quil.tunnel só publica portas do próprio app).",
    "host_key_changed": "A chave do servidor SSH não é a guardada (ou a fixada em hostKey): possível ataque ou servidor reinstalado. Confirme com o usuário antes de Quil.ssh.forgetHost.",
    "host_key_unknown": "Servidor SSH desconhecido e strict: true.",
    "ssh_error": "Falha da conexão ou do canal SSH (a mensagem diz qual; ex.: servidor sem SFTP).",
    "sftp_error": "O servidor recusou a operação de SFTP.",
    "already_exists": "Já existe um item com esse nome (use replace: true quando disponível).",
    "bad_alias": "Alias de chave inválido.",
    "bad_key_type": "A chave não faz esta operação.",
    "bad_data": "Dados, iv ou aad não conferem.",
    "auth_required": "A chave exige Quil.auth.confirm recente.",
    "auth_unavailable": "Sem bloqueio de tela configurado.",
    "auth_failed": "A autenticação falhou.",
    "key_invalidated": "A chave foi invalidada pelo Android.",
    "no_public_key": "Chave simétrica não tem parte pública.",
    "crypto_error": "Erro do Keystore/criptografia.",
    "vault_corrupted": "O cofre não pôde ser lido.",
    "unsupported_format": "Formato de compactação não suportado.",
    "bad_archive": "Arquivo compactado inválido ou recusado.",
    "too_many_entries": "Entradas demais no arquivo.",
    "zip_bomb": "Compressão suspeita.",
    "bad_backup": "Backup inválido ou cortado.",
    "bad_password": "Senha errada ou arquivo alterado.",
    "password_required": "Backup cifrado: informe a senha.",
    "other_app": "Backup de outro app (allowOtherApp).",
    "close_databases_first": "Feche os bancos antes.",
    "sql_error": "Erro do SQLite (a mensagem diz qual).",
    "sql_blocked": "Comando SQL proibido.",
    "no_calendar": "Nenhum calendário gravável.",
    "blocked": "Ação bloqueada por segurança.",
    "location_disabled": "Localização desligada no aparelho.",
    "sensor_unavailable": "O aparelho não tem o sensor.",
    "rate_not_allowed": "Taxa de sensor recusada.",
    "bad_type": "Tipo de sensor desconhecido.",
    "bad_mode": "Modo inválido.",
    "bad_media": "Mídia não reconhecida.",
    "out_of_memory": "Memória insuficiente.",
    "bad_data_type": "Use string, ArrayBuffer, TypedArray ou Blob.",
    "too_long": "Duração acima do limite.",
    "tts_unavailable": "Sem mecanismo de voz.",
    "tts_language": "Idioma de voz indisponível.",
    "tts_error": "Falha ao falar.",
    "speech_error": "Reconhecimento de fala falhou (speech_<motivo>).",
    "camera_unavailable": "Nenhum app de câmera.",
    "notifications_disabled": "Notificações desligadas no Android.",
    "bad_image": "(4.12.0) O arquivo não é uma imagem que o Android consiga ler (PNG, JPEG, WebP, GIF, BMP, HEIF).",
    "channel_muted": "(4.12.0) O usuário silenciou, nas configurações do Android, esta categoria de notificação do app (ou o app inteiro). Não insista: `Quil.notifications.channels()` mostra o que está silenciado.",
    "bluetooth_off": "Bluetooth desligado.",
    "bluetooth_error": "Falha Bluetooth.",
    "disconnected": "Aparelho desconectado.",
    "usb_error": "Falha USB.",
    "nfc_off": "NFC desligado.",
    "nfc_error": "Falha na etiqueta.",
    "read_only": "Etiqueta protegida.",
    "midi_error": "Falha MIDI.",
    "modbus_exception": "Exceção Modbus.",
    "crc_error": "CRC inválido.",
    "bridge_unavailable": "A ponte do Quil não existe nesta página.",
    "bad_name": "Nome inválido (banco de dados ou coleção).",
    "bad_param": "Parâmetro SQL inválido.",
    "result_too_large": "Resultado da consulta grande demais: pagine com LIMIT.",
    "secret_not_exportable": "Segredo preso a destinos ou não exportável: use Quil.secrets.placeholder no cabeçalho.",
    "secret_host_denied": "O segredo não pode ir para este destino (regra hosts).",
    "secret_expired": "O segredo passou da validade (expiresAt).",
    "memory_limit": "O programa isolado passou do limite de memória.",
    "script_error": "O código (isolado ou Python) terminou com exceção; a mensagem traz o rastro.",
    "runtime_not_declared": "Declare o runtime em \"runtimes\" no manifesto.",
    "runtime_error": "O runtime embutido não carregou.",
    "ocr_language": "Idioma de OCR indisponível (incluídos: por, eng; outros com trainedData).",
    "model_error": "O modelo ONNX não carregou ou não executou (formato, formas ou tipos).",
    "camera_error": "A câmera falhou ao fotografar ou gravar.",
    "record_error": "A gravação de tela não iniciou ou falhou.",
    "health_error": "O Conexão Saúde recusou a operação.",
    "vpn_error": "A VPN não ligou (configuração, servidor ou Android).",
    "ar_unavailable": "ARCore indisponível, recusado ou incompatível.",
    "linux_error": "O Linux interno não ligou ou parou (a mensagem diz o motivo).",
    "linux_stopped": "O Linux interno está desligado.",
    "linux_running": "O Linux interno já está ligado.",
    "linux_busy": "O disco do Linux está em uso por outra janela do mesmo app.",
    "wrong_key": "Senha ou chave errada, ou o banco não está no modo (cifrado/comum) pedido.",
    "gpu_error": "O shader não compilou ou a GPU falhou ao executar (a mensagem traz o registro do driver).",
    "accel_error": "A sonda de aceleradores (NNAPI) falhou dentro do próprio processo; a mensagem diz o motivo. O Quil segue normal.",
    "rejected": "A conexão da conta foi recusada pelo Quil: state, nonce, emissor, audiência, validade ou assinatura do id_token não conferem, ou o provedor negou (a mensagem diz qual).",
    "not_registered": "O Google recusou o Quil como cliente OAuth: registre um cliente OAuth Android com o pacote e o SHA-1 mostrados em Ajustes > Contas.",
    "reauth": "A sessão da conta venceu e não pode ser renovada sozinha: chame Quil.accounts.connect de novo.",
    "disconnected": "A conta foi desconectada (ou os tokens não vieram no backup): conecte de novo.",
    "scope": "O app pediu escopos que a conta não concedeu.",
    "bad_provider": "Provedor OAuth inválido: client_id, endpoints https ou hosts de API faltando.",
    "no_play_services": "O aparelho não tem Google Play services ativo: contas Google indisponíveis (use um provedor OAuth comum).",
    "google_error": "O Google Play services devolveu um erro (código na mensagem).",
    "sign_in_required": "Não há conta Google no aparelho: adicione em Configurações > Contas.",
    "provider_changed": "A definição do provedor mudou depois do login: conecte a conta de novo.",
    "provider_exists": "Já existe um provedor com esse id e outra definição neste app; provedores não são substituídos (use outro id).",
    # Nexus (4.11.0): ferramentas entre apps
    "no_provider": "Nexus: nenhum app instalado oferece a ferramenta pedida.",
    "provider_not_found": "Nexus: o app indicado em provider não oferece a ferramenta (ou a escolha do usuário já não existe).",
    "provider_unavailable": "Nexus: a ferramenta existe, mas não pode rodar agora (desligada, sem permissão do provedor, pacote inválido ou runtime ausente); a mensagem diz o motivo.",
    "not_chosen": "Nexus: o usuário não escolheu um provedor (cancelou o diálogo) ou não há tela para perguntar (janela flutuante, app fechado).",
    "bad_input": "Nexus: a entrada não confere com o inputSchema da ferramenta (a mensagem lista os campos).",
    "bad_output": "Nexus: a saída do provedor não confere com o outputSchema, veio vazia ou passou do limite; o resultado é descartado.",
    "cycle": "Nexus: A chama B que chama A (ou o mesmo app duas vezes na corrente de chamadas); a mensagem mostra o caminho.",
    "depth_exceeded": "Nexus: mais de 3 apps na corrente de chamadas.",
    "rate_limited": "Nexus: mais de 40 chamadas por minuto deste app.",
    "revoked": "Nexus: durante a chamada, o usuário revogou a permissão, desligou a ferramenta ou desfez a escolha; o resultado tardio foi descartado.",
    "provider_gone": "Nexus: durante a chamada, o app provedor foi removido ou deixou de oferecer a ferramenta.",
    "contract_changed": "Nexus: durante a chamada, o provedor foi atualizado com um contrato diferente; chame de novo e confirme a escolha.",
    "tool_failed": "Nexus: a ferramenta lançou um erro ou terminou sem resultado (a mensagem traz o que ela disse).",
    "unsupported_runtime": "Nexus: o runtime da ferramenta não tem execução neste aparelho ou nesta versão (wasm e shell; Node e Python só em 64 bits).",
    "grant_invalid": "Nexus: o arquivo emprestado não existe, não é de texto no inputSchema, ou deixou de estar aberto no app que chamou.",
}


def read(p):
    return p.read_text(encoding="utf-8")


def permissions():
    src = read(KT / "permissions/QuilPermission.kt")
    groups = dict(re.findall(r'(\w+)\("([^"]+)"\)', src.split("enum class PermGroup", 1)[1].split("}", 1)[0]))
    body = src.split("enum class QuilPermission(", 1)[1].split("companion object", 1)[0]
    body = body.split(") {", 1)[1]
    items = []
    for m in re.finditer(
        r'\b([A-Z_]+)\(\s*"([^"]+)",\s*"([^"]+)",\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+),\s*Risk\.(\w+),\s*PermGroup\.(\w+)',
        body,
    ):
        desc = "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(4))).replace('\\"', '"')
        items.append({"id": m.group(2), "title": m.group(3), "description": desc,
                      "risk": {"LOW": "baixo", "MEDIUM": "médio", "HIGH": "alto"}[m.group(5)], "group": groups[m.group(6)]})
    assert len(items) >= 25, f"só {len(items)} permissões lidas"
    return items


def method_permissions(perms_ids):
    """Método nativo -> permissão que a PONTE exige (BridgeMethod(QuilPermission.X)), lido do Kotlin. O validador usa esta
    tabela para avisar de permissão faltando em qualquer API protegida (V5 N2), sem uma segunda lista escrita à mão."""
    src = read(KT / "permissions/QuilPermission.kt").split("enum class QuilPermission(", 1)[1].split("companion object", 1)[0]
    enum = dict(re.findall(r'\b([A-Z][A-Z0-9_]+)\(\s*"([^"]+)"', src.split(") {", 1)[1]))
    out = {}
    for f in sorted(KT.rglob("*.kt")):
        for name, perm in re.findall(r'm\["([A-Za-z0-9_.]+)"\]\s*=\s*BridgeMethod\(\s*QuilPermission\.([A-Z0-9_]+)', read(f)):
            if perm not in enum:
                raise SystemExit(f"{f.name}: QuilPermission.{perm} desconhecida")
            if enum[perm] not in perms_ids:
                raise SystemExit(f"{f.name}: {name} exige {enum[perm]}, que não está no catálogo de permissões")
            if name in out and out[name] != enum[perm]:
                raise SystemExit(f"{name} registrado com duas permissões: {out[name]} e {enum[perm]}")
            out[name] = enum[perm]
    assert len(out) >= 100, f"só {len(out)} métodos com permissão lidos"
    return out


def nexus_limits():
    """Limites do contrato Nexus lidos do Kotlin (NexusLimits + NexusSchema.MAX_DEPTH): a fonte única (V5 N4). Vão para o
    fixture empacotado na skill (tests/fixtures/nexus-limites.json) e para a constante NEXUS_LIMITS do validate.mjs."""
    kt = read(KT / "nexus/NexusContract.kt").split("object NexusLimits", 1)[1].split("}", 1)[0]
    def num(name, src):
        m = re.search(rf"const val {name} = ([0-9_ *L]+)", src)
        if not m:
            raise SystemExit(f"NexusContract.kt: {name} não encontrado")
        v = 1
        for part in m.group(1).replace("_", "").replace("L", "").split("*"):
            v *= int(part.strip())
        return v
    depth = re.search(r"const val MAX_DEPTH = (\d+)", read(KT / "nexus/NexusSchema.kt"))
    if not depth:
        raise SystemExit("NexusSchema.kt: MAX_DEPTH não encontrado")
    return {"fileBytes": num("MAX_FILE_BYTES", kt), "tools": num("MAX_TOOLS", kt), "schemaChars": num("MAX_SCHEMA_CHARS", kt),
            "schemaDepth": int(depth.group(1)), "entryBytes": num("MAX_ENTRY_BYTES", kt)}


def nexus_limits_js(limits, validate_src):
    line = "export const NEXUS_LIMITS = Object.freeze(" + json.dumps(limits, separators=(", ", ": ")) + ");"
    new, n = re.subn(r"^export const NEXUS_LIMITS = .*$", lambda _: line, validate_src, count=1, flags=re.M)
    if n != 1:
        raise SystemExit("validate.mjs: linha NEXUS_LIMITS não encontrada")
    return new


def permissions_md(items):
    out = ["# Permissões (ids exatos para o manifesto)", "",
           "Declarar não concede: o usuário decide (Permitir / Perguntar / Negar). Gerado a partir do código do Quil.", ""]
    groups = []
    for it in items:
        if it["group"] not in groups:
            groups.append(it["group"])
    for g in groups:
        out += [f"## {g}", "", "| id | nome | risco | o que concede |", "|---|---|---|---|"]
        for it in (i for i in items if i["group"] == g):
            out.append(f"| `{it['id']}` | {it['title']} | {it['risk']} | {it['description']} |")
        out.append("")
    return "\n".join(out)


def sdk_info():
    raw = subprocess.run(["node", str(ROOT / "tools/sdk-check.mjs"), "--json"], capture_output=True, text=True, encoding="utf-8", check=True).stdout
    info = json.loads(raw)
    version = re.search(r"var VERSION = '([^']+)'", read(APP / "assets/quil-sdk.js")).group(1)
    return info, version


def error_codes():
    codes = set()
    for f in KT.rglob("*.kt"):
        s = read(f)
        codes |= set(re.findall(r'(?:BridgeException|NetException)\(\s*(?:if \([^)]*\) )?"([a-z_]+)"', s))
        codes |= set(re.findall(r'(?:else|->) "([a-z]+_[a-z_]+)"(?=\s*(?:,|\)))', s)) & set(ERRORS)
        codes |= set(re.findall(r'put\("code", "([a-z_]+)"\)', s))
        # Nexus (nexus/): NexusException("codigo", ...), pares "codigo" to "mensagem" da revogação e cancel("codigo", ...)
        codes |= set(re.findall(r'NexusException\(\s*"([a-z_]+)"', s))
        if f.parent.name == "nexus" and f.name in ("NexusCore.kt", "NexusBroker.kt", "AndroidToolRunner.kt"):
            codes |= set(re.findall(r'"([a-z_]+)" to "', s)) | set(re.findall(r'\.cancel\(\s*"([a-z_]+)"', s)) | set(re.findall(r'cancelWhere\(\s*"([a-z_]+)"', s))
    for f in [APP / "assets/quil-sdk.js", *sorted((APP / "assets/sdk").glob("*.js"))]:
        codes |= {c for c in re.findall(r"(?:QuilError|depsError)\('([a-z_]+)'", read(f)) if not c.endswith("_")}
    return codes


def errors_md(codes):
    missing = sorted(c for c in codes if c not in ERRORS)
    if missing:
        raise SystemExit("códigos de erro sem descrição em tools/build-skill.py: " + ", ".join(missing))
    out = ["# Códigos de erro", "", "Toda falha rejeita com `QuilError { code, message, permission? }`. Gerado a partir do código.", "",
           "| code | significado |", "|---|---|"]
    for c in sorted(codes | {"speech_error", "ar_unavailable", "manager_missing"}):
        out.append(f"| `{c}` | {ERRORS[c]} |")
    return "\n".join(out) + "\n"


def since_map(info):
    """Versão de ENTRADA de cada método nativo: 2.0.0, 3.0.0, 3.5.0 (listas antigas) ou a exata da 4.x (tools/since-methods.txt, gerado
    dos fontes de cada versão por tools/since-historico.py). Método sem linha cai em "4.0.0" = 4.0.0 OU MAIS NOVO (nunca deve acontecer: a CI confere)."""
    def names(f):
        return {line for line in read(ROOT / f).splitlines() if line and not line.startswith("#")}
    v2, v30, v35 = names("tools/v2-methods.txt"), names("tools/v30-methods.txt"), names("tools/v35-methods.txt")
    exact = {}
    for line in read(ROOT / "tools/since-methods.txt").splitlines():
        if line and not line.startswith("#"):
            name, ver = line.split()
            if name not in info["methods"]:
                raise SystemExit(f"tools/since-methods.txt: método inexistente: {name}")
            exact[name] = ver
    missing = sorted(m for m in info["methods"] if m not in v2 and m not in v30 and m not in v35 and m not in exact)
    if missing:
        raise SystemExit("método sem versão de entrada (acrescente `<método> <versão>` em tools/since-methods.txt, depois de '# manual'): " + ", ".join(missing))
    return {m: "2.0.0" if m in v2 else "3.0.0" if m in v30 else "3.5.0" if m in v35 else exact[m] for m in sorted(info["methods"])}


def read_table(rel, valid_names, what):
    """Lê um arquivo `<nome> <versão>` (comentários com #). Recusa nome que não existe: a tabela não pode apodrecer em silêncio."""
    table = {}
    for line in read(ROOT / rel).splitlines():
        if line and not line.startswith("#"):
            name, ver = line.split()
            if not re.fullmatch(r"\d+\.\d+\.\d+", ver):
                raise SystemExit(f"{rel}: versão inválida em «{line}»")
            if valid_names is not None and name not in valid_names:
                raise SystemExit(f"{rel}: {what} inexistente: {name}")
            table[name] = ver
    return table


def since_functions(info):
    """Função pública do SDK -> versão EXATA de entrada (só as posteriores à 3.5.0; gerado por tools/since-historico.py)."""
    return read_table("tools/since-functions.txt", set(info["functions"]), "função")


def since_options(info):
    """`função#opção` ou `manifest#campo` -> versão em que a opção entrou (escrito à mão, com evidência: tools/since-options.txt)."""
    table = read_table("tools/since-options.txt", None, "opção")
    for key in table:
        target, _, option = key.partition("#")
        if not option or (target != "manifest" and target not in info["functions"]):
            raise SystemExit(f"tools/since-options.txt: alvo inexistente em {key}")
    return table


def methods_md(info):
    groups = {}
    for m in info["methods"]:
        groups.setdefault(m.split(".")[0], []).append(m)
    v2 = {line for line in read(ROOT / "tools/v2-methods.txt").splitlines() if line and not line.startswith("#")}
    v30 = {line for line in read(ROOT / "tools/v30-methods.txt").splitlines() if line and not line.startswith("#")}
    v35 = {line for line in read(ROOT / "tools/v35-methods.txt").splitlines() if line and not line.startswith("#")}
    exact = since_map(info)
    out = ["# Métodos nativos (para `Quil.call(nome, params)`)", "",
           "Prefira as funções do SDK. `Quil.app.info().methods` devolve esta mesma lista. Gerado a partir do código.",
           "",
           "**Versão mínima:** † já existia no Quil 2.0.0; ‡ novo na 3.5.0; § novo na 4.x, com a versão exata ao lado (`§4.7.0`; `§4.0.0` = "
           "`\"minQuil\": \"4.0.0\"`); sem marca, 3.0.0. A versão de cada método 4.x vem dos fontes de cada versão (tools/since-historico.py). "
           "Opções novas de uma função (como `accelerator` em `models.load`, 4.9.0) estão em `scripts/api.json` (`since.options`). "
           "Android 8 (API 26) ou mais novo; veja compatibility.md.", ""]
    for g in sorted(groups):
        mark = lambda m: " †" if m in v2 else "" if m in v30 else " ‡" if m in v35 else f" §{exact[m]}"
        out.append(f"- **{g}:** " + ", ".join(f"`{m}`" + mark(m) for m in sorted(groups[g])))
    return "\n".join(out) + "\n"


ANDROID_NAMES = {26: "8.0", 27: "8.1", 28: "9", 29: "10", 30: "11", 31: "12", 33: "13", 34: "14", 35: "15", 36: "16"}


def edition(sdk_version, api_text):
    """Identificação inequívoca da edição: tudo sai de build.gradle.kts e do SDK (fonte única, nunca digitado à mão)."""
    g = read(ROOT / "app/build.gradle.kts")

    def val(pattern):
        m = re.search(pattern, g)
        if not m:
            raise SystemExit(f"app/build.gradle.kts: não achei {pattern}")
        return m.group(1)

    return {
        "skill": "quil-app-builder", "sdk": sdk_version,
        "apk": {"versionName": val(r'versionName = "([^"]+)"'), "versionCode": int(val(r"versionCode = (\d+)"))},
        "minSdk": int(val(r"minSdk = (\d+)")), "targetSdk": int(val(r"targetSdk = (\d+)")),
        "abis": re.findall(r'"([a-z0-9_-]+)"', val(r"abiFilters\.addAll\(listOf\(([^)]*)\)\)")),
        "apiSha256": hashlib.sha256(api_text.encode("utf-8")).hexdigest(),
    }


def edition_note(ed):
    return (f"> **Edição desta skill:** SDK `window.Quil` **{ed['sdk']}** · APK Quil Production **{ed['apk']['versionName']} "
            f"({ed['apk']['versionCode']})** · Android {ANDROID_NAMES.get(ed['minSdk'], ed['minSdk'])}+ (targetSdk {ed['targetSdk']}) · "
            f"catálogo `scripts/api.json` `{ed['apiSha256'][:12]}` (`scripts/edition.json` traz os mesmos dados).\n"
            "> **Descubra a versão do aparelho antes de usar qualquer função** (`Quil.version`, `Quil.app.info()`, "
            "`Quil.capabilities()`). Uma cópia desta skill que cite outro SDK (2.x, 3.x ou um 4.x anterior) é **antiga**: peça ao "
            "usuário a edição atual (tela **Skill para agentes** do Quil, \"Enviar pacote da skill\") e não presuma funções que a "
            "sua lista não traz.")


def compat_table(ed):
    return "\n".join([
        "| Item | Valor |", "|---|---|",
        f"| Android mínimo | {ANDROID_NAMES.get(ed['minSdk'], ed['minSdk'])} (API {ed['minSdk']}) |",
        f"| Processadores | {', '.join(ed['abis'])}, num único APK |",
        f"| targetSdk do Quil | {ed['targetSdk']} |",
        "| WebView | 101 ou mais novo; abaixo disso o Quil abre o app no GeckoView (menos em x86 de 32 bits) |",
        f"| SDK | {ed['sdk']} (`Quil.version`) |",
        f"| APK | {ed['apk']['versionName']} (versionCode {ed['apk']['versionCode']}) |",
    ])


def block(text, name, body):
    """Troca o conteúdo entre <!-- gerado:inicio NOME --> e <!-- gerado:fim NOME --> (os marcadores têm de existir)."""
    pat = re.compile(rf"(<!-- gerado:inicio {name} -->\n).*?(\n<!-- gerado:fim {name} -->)", re.S)
    if not pat.search(text):
        raise SystemExit(f"marcador <!-- gerado:inicio {name} --> ausente")
    return pat.sub(lambda m: m.group(1) + body.rstrip("\n") + m.group(2), text, count=1)


def concat(files):
    parts = []
    for f in files:
        text = read(SKILL / f)
        parts.append(f"\n\n<!-- ===== arquivo: quil-app-builder/{f} ===== -->\n\n" + (f"```ts\n{text}\n```\n" if f.endswith(".ts") else text))
    return "".join(parts).lstrip()


def zip_bytes():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for f in sorted(p for p in SKILL.rglob("*") if p.is_file() and "__pycache__" not in p.parts):
            info = zipfile.ZipInfo("quil-app-builder/" + f.relative_to(SKILL).as_posix(), date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, f.read_bytes())
    return buf.getvalue()


def main():
    check = "--check" in sys.argv
    changed = []

    def write(path, data):
        data = data.encode("utf-8") if isinstance(data, str) else data
        if not path.exists() or path.read_bytes() != data:
            changed.append(str(path.relative_to(ROOT)))
            if not check:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)

    perms = permissions()
    info, version = sdk_info()
    write(SKILL / "references/permissions.md", permissions_md(perms))
    write(SKILL / "references/errors.md", errors_md(error_codes()))
    write(SKILL / "references/api/methods.md", methods_md(info))
    fsince, osince = since_functions(info), since_options(info)
    # `since` (V5 R6): versão de ENTRADA exata das funções 4.x e das opções; o validador recusa app que declara minQuil menor
    api = {"version": version, "functions": info["functions"], "namespaces": sorted({f.split(".")[0] for f in info["functions"]}),
           "methods": info["methods"], "permissions": [p["id"] for p in perms], "since": {"functions": fsince, "options": osince},
           "methodPermissions": method_permissions({p["id"] for p in perms})}
    limits = nexus_limits()
    write(SKILL / "tests/fixtures/nexus-limites.json", json.dumps(
        {"fonte": "app/src/main/java/com/santiovox/quilproduction/nexus/NexusContract.kt (NexusLimits) e NexusSchema.kt (MAX_DEPTH); gerado por tools/build-skill.py",
         "limits": limits}, indent=1, ensure_ascii=False) + "\n")
    write(SKILL / "scripts/validate.mjs", nexus_limits_js(limits, read(SKILL / "scripts/validate.mjs")))
    api_text = json.dumps(api, indent=1, ensure_ascii=False) + "\n"
    write(SKILL / "scripts/api.json", api_text)
    # o mesmo catálogo vai DENTRO do app: o inventário de SDK por app (V5 M-21) compara o que o código chama com ele
    catalog = {"format": "quil-sdk-catalog/1", "sdk": version, "functions": sorted(info["functions"]), "methods": since_map(info),
               "functionsSince": fsince, "optionsSince": osince, "sinceExact": True,
               "sinceNote": "Versão de entrada EXATA (V5 R6): methods vem de 2.0.0, 3.0.0, 3.5.0 (listas tools/v*-methods.txt) e, depois, dos fontes de cada versão 4.x (tools/since-historico.py); functionsSince traz a das funções públicas posteriores à 3.5.0; optionsSince, a de opções e campos do manifesto (conferidas à mão em tools/since-options.txt). Função de 3.5.0 ou antes sem método de mesmo nome não tem versão registrada."}
    write(APP / "assets/sdk-catalog.json", json.dumps(catalog, indent=1, ensure_ascii=False) + "\n")
    ed = edition(version, api_text)
    write(SKILL / "scripts/edition.json", json.dumps(ed, indent=1, ensure_ascii=False) + "\n")
    instruction = read(ROOT / "tools/fragmentos/instrucao-criacao.md")
    skill_md = re.sub(r"window\.Quil \d+\.\d+\.\d+", f"window.Quil {version}", read(SKILL / "SKILL.md"))
    write(SKILL / "SKILL.md", block(block(skill_md, "edicao", edition_note(ed)), "instrucao", instruction))
    # a mesma instrução, palavra por palavra, vai para o agente interno (uma fonte só: não há como as duas divergirem)
    write(APP / "assets/agent/instrucao.md", block(read(APP / "assets/agent/instrucao.md"), "instrucao", instruction))
    write(SKILL / "references/compatibility.md", block(read(SKILL / "references/compatibility.md"), "edicao", compat_table(ed)))

    essential = ["SKILL.md", "references/manifest.md", "references/permissions.md", "references/architecture.md",
                 "references/limitations.md", "references/errors.md", "references/api/quil.d.ts"]
    others = sorted(p.relative_to(SKILL).as_posix() for p in SKILL.rglob("*")
                    if p.is_file() and p.suffix in {".md", ".html", ".js", ".json", ".css"} and p.relative_to(SKILL).as_posix() not in essential
                    and p.name not in ("api.json", "edition.json"))
    write(ASSETS / "essencial.md", concat(essential))
    write(ASSETS / "completa.md", concat(essential + others))
    data = zip_bytes()
    write(ASSETS / "quil-app-builder.zip", data)
    meta = {"version": version, "essencialChars": len((ASSETS / "essencial.md").read_text(encoding="utf-8")) if (ASSETS / "essencial.md").exists() else 0,
            "zipSha256": hashlib.sha256(data).hexdigest(), "apk": ed["apk"], "apiSha256": ed["apiSha256"]}
    write(ASSETS / "skill.json", json.dumps(meta, indent=1) + "\n")

    if check and changed:
        print("DESATUALIZADO (rode python tools/build-skill.py):", ", ".join(changed))
        sys.exit(1)
    print(("verificado" if check else "gerado") + f": {len(perms)} permissões, {len(info['functions'])} funções, {len(info['methods'])} métodos; "
          f"alterados: {len(changed)}")


if __name__ == "__main__":
    main()
