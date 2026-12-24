# AGENTS.md

Wave é um player nativo (Kotlin, Jetpack Compose, Media3) para YouTube Music e podcasts. Felipe usa o app todos os dias no próprio celular e publica pré-releases no GitHub (repositório público). O público é quem quer um player com acabamento premium, no Android 8.0 ou superior.

## Regra central

- Toda informação do projeto fica centralizada em `docs/PROJECT.md`.
- Todo agente (Claude, Codex, Antigravity/Gemini) lê esse arquivo antes de trabalhar.
- O agente atualiza `docs/PROJECT.md` no mesmo commit de cada mudança: estado atual, decisões, o que Felipe aprovou ou rejeitou.
- O agente lê e segue [ENGINEERING-LOOP.md](ENGINEERING-LOOP.md) em cada ciclo de engenharia, validação ou preparação de release. O guia descreve o processo permanente. Decisões e estado do produto permanecem em `docs/PROJECT.md`.
- O agente mantém os registros de execução e as evidências fora do Git, usando o workspace central descrito no ciclo. `README.md` e `CHANGELOG.md` são para o público.
- `CLAUDE.md` e `GEMINI.md` apenas apontam para este arquivo.

## Ciclo de engenharia

- O agente confere o Git e o último checkpoint antes de retomar. O agente corrige, testa e revisa os itens aprovados por prioridade até a convergência ou um bloqueio concreto.
- O agente coordena a edição dos arquivos com o Guardian. Na execução individual, o agente assume a coordenação.
- O agente preserva as restrições de Felipe para uso do aparelho e gastos. Sem acesso ao aparelho, o agente continua o trabalho independente.
- O agente exige duas rodadas finais aprovadas na mesma revisão e nos mesmos binários para recomendar a candidata ao CI. A recomendação não autoriza publicação.

## Regras de trabalho

- Idioma da interface e das respostas: pt-BR.
- Validação de engenharia e prova física são independentes. O agente usa o OPPO por ADB somente com autorização vigente de Felipe; sem prova física, o estado continua pendente e a publicação fica bloqueada.
- Uma mudança por commit, para que reverter seja um `git revert`.
- Preserve o histórico e as branches em uso. Não mova worktrees com processos ativos nem crie tags de arquivo automaticamente.
- Commits locais são permitidos. Push e publicação de release só com permissão explícita de Felipe ("Só publique novas versões quando eu permitir").
- A direção visual é aprovada antes da implementação, com mockup ou referência gravada, e não depois.
- Mudanças de motion partem de uma gravação de referência, comparada quadro a quadro com o app.
- Nenhum segredo, token ou credencial no repositório, em logs ou em memória.
- Sem contorno de DRM. O login Google é feito pelo próprio Felipe no aparelho.
- O repositório é público: nenhum dado pessoal, e-mail, caminho local ou número de série de aparelho em arquivos versionados.

## Tool selection

- Before starting, check which tool fits the task. Do not run tools just because they are installed.
- For a hard-to-reproduce bug, a change that spans several modules, or an architecture decision that needs investigation, start from a minimal reproduction and dated evidence before editing code.
- Do not cite a tool as available unless it is installed on this machine. A rule that points at a missing binary is a broken rule: it costs the agent a failed attempt and hides the real next step.
- Use mcpgw to configure, verify, or troubleshoot MCP connections.
- If a relevant tool is unavailable, say so. Continue with a safe alternative when possible, and report what you actually verified.

## Workspace e QA

- Descubra o checkout ativo pelo Git e pelo inventário em WAVE_HOME, e a memória privada em WAVE_LOOP_DIR. Não inclua caminhos pessoais absolutos, snapshots ou credenciais nos arquivos versionados.
- As categorias de QA rodam por roteiro e skill, não por um runner único. L1: `./gradlew :app:lintDebug testDebugUnitTest`. L2: AVD, `python3 qa/onboarding-gate.py --serial emulator-NNNN --rounds 2 --out <diretório privado>`. L3: laboratório HTTPS isolado com `-PwaveSyncTest=true`. L4: aparelho físico autorizado. Valide sempre a identidade da variante e o serial explícito do emulador; emulador não é OPPO e não demonstra áudio físico nem performance do ColorOS.
- Em QA, pedidos a Muzo e Gemini não podem sair do transporte. No laboratório, utilize fixtures e provedores falsos. Adicione dependências apenas quando as ferramentas existentes não atendam.
- A única edição dos registros compartilhados cabe ao Guardian. Outros papéis entregam as evidências privadas para consolidação.

## Comandos

- Build e testes: `WAVE_REAL_PLAYBACK=1 WAVE_YTM_PILOT=1 ./gradlew :app:assembleDebug testDebugUnitTest`
- Lint: `./gradlew :app:lintDebug`
- Linha de base do lint: 0 erros (`./gradlew :app:lintDebug` passa limpo). Qualquer erro novo é regressão.
