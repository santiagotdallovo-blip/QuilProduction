# Plano da 4.12.0 (63) — 21/12/2026

Pedido do dono (21/12): continuar de onde parou + opção de desligar o ícone de tela cheia + subagente de potenciais + 24 aprimoramentos obrigatórios + listar e corrigir todos os erros.
Regra: nada é removido; cada item só muda de estado na matriz com teste executado. Hardware real (sem aparelho) continua BLOQUEADO e é dito assim.

## Base
- 21/12 19:40 o Android Studio do dono trocou AGP 8.13.2→9.5.3, Kotlin 2.1.21→2.2.10, KSP→2.3.6, Gradle 8.13→9.6.0. A troca FICA. Incompatibilidade achada: `context()` virou sintaxe reservada (GpuSandbox.kt → ensureContext).

## Frentes (ordem de execução)
| # | Item | O que falta | Como | Prova |
|---|---|---|---|---|
| 1 | Ícone de tela cheia (novo) | não há como esconder | `WindowPolicy.ExitButton` Mostrar/Some sozinho/Esconder; global em Ajustes, por app em Detalhes, e toque longo no ícone; padrão continua Mostrar; TalkBack e teclado sempre veem no "some sozinho" | JVM + WindowZoomTest novo |
| 2 | M-24 pastas | tudo | Room 7→8: tabelas `folders` e `app_places` separadas de `apps`; subpastas, favoritos, recentes, busca, seleção múltipla, mover, grade ajustável, lista, TV; excluir pasta sobe o conteúdo | migração, FoldersTest, backup |
| 3 | M-05 toque fora do app | tudo | serviço de acessibilidade PRÓPRIO (o do bloqueio continua mínimo); o app manda roteiro determinístico, o usuário inicia no painel com o alvo na tela; para ao trocar de app, bloquear, revogar, Parar; recusa senha, permissões, instalador, ajustes, autenticação | OutsideTouchTest com app-alvo de teste |
| 4 | M-03 controle | modo sofá e Guia | Central por cima de qualquer app do Quil (MODE, ou Select+Start); foco inicial, L1/R1; Guia fora do Quil só com o serviço ligado | teclas injetadas |
| 5 | M-06 sobreposição | ilha, painéis, filtro, várias janelas | componentes nativos declarativos (`Quil.overlay`): ilha, painel, bolha, filtro de tela | OverlayTest |
| 6 | M-13 widgets | um só modelo de 4 linhas | vários widgets por app, modelos nativos, central de widgets | WidgetsTest |
| 7 | M-17 importar | identificação por conteúdo e .bat | detector por bytes, subconjunto de .bat/.cmd, .exe explicado | JVM + importação |
| 8 | M-09 URLs | saúde, alcance, QR | diagnóstico do endereço e .skill | ServerTest |
| 9 | M-10 web legada | conferir motores | compatibilidade por app | página antiga de teste |
| 10 | M-19 AR | fluxo fácil | `Quil.ar.view` com queda para câmera+sensores | emulador (sem ARCore) |
| 11 | M-07, M-08, M-12, M-14, M-20, M-21 | ver lacunas da matriz | incremental | testes existentes + novos |
| 12 | Potenciais do subagente | controle/pesquisa/POTENCIAIS-4.12.md | aplicar os de maior ganho e baixo risco | por item |
| 13 | M-H11, K55, lint NewApi completo | pendências da sessão anterior | teste de segredos, desmarcar "Sempre usar", corrigir achados | testes + lint |
| 14 | Entrega | versão, notas, APK assinado | pasta nova em entrega\ | regressao.py |

Registro do andamento: marcar aqui [feito + teste] ao fim de cada frente.
