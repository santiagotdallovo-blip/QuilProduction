# Quil Production — guia para agentes

- Ordem de engenharia permanente: `controle/kit-v5/Quil-V5-Master-Android-Studio.txt` (comece por `controle/kit-v5/INDICE.txt`). Não empacotar o kit em assets do app.
- Ponto de retomada único (≤30 linhas): `controle/RETOMADA.md`. Leia-o primeiro depois de qualquer resumo de conversa; depois confira os IDs abertos em `controle/IMPLEMENTATION-MATRIX.json`.
- Estado e decisões: `controle/` (CURRENT-BUILD, NEXT-ACTIONS, KNOWN-ISSUES, TEST-EVIDENCE, ARCHITECTURE-DECISIONS, AGENTS-STATUS). Quem assumir uma frente registra em `controle/AGENTS-STATUS.md` antes de editar.
- Nunca sobrescrever: `entrega/` (releases anteriores), `keystore/`, `keystore.properties`, `local.properties`. O app mantém o mesmo applicationId e a mesma assinatura.
- Verificação rápida sem Gradle: `powershell tools\ci.ps1 -Rapido`. Completa: `tools\ci.ps1`. Gradle: `tools\gradle.ps1 <tarefas>`.
