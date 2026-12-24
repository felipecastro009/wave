# Wave | Ciclo contínuo de engenharia

O objetivo é corrigir problemas comprovados dentro do escopo aprovado e entregar uma candidata reproduzível. Este procedimento orienta cada execução. A continuidade entre sessões depende de um agente iniciado ou de uma automação configurada.

## 1. Retomada

1. Leia [AGENTS.md](AGENTS.md) e [docs/PROJECT.md](docs/PROJECT.md). Confira diretório, branch, worktree, HEAD, status, alterações em andamento e versão. Identifique o último resultado válido para a mesma revisão.
2. Localize WAVE_HOME e confira INVENTORY.json, WORKSPACE.md e STORAGE-REPORT.md. Localize o diretório privado compartilhado do ciclo. Use WAVE_LOOP_DIR quando configurado ou o local informado por Felipe. Reaproveite o diretório existente, mesmo em outro worktree. Se faltar, o coordenador cria wave-engineering-loop fora do repositório, junto às evidências privadas, e informa o caminho aos demais. Nunca versione essa pasta.
3. Leia STATE.json, NEXT-ACTIONS.md, BACKLOG.md, QUALITY-GATES.md e BLOCKERS.md. Concilie divergências com Git e evidências datadas. Uma tarefa antiga em memória não autoriza alterar a revisão atual. Não repita testes ainda válidos na mesma revisão e condição, exceto para confirmar reprodutibilidade.
4. Identifique o escopo aprovado, as permissões vigentes e a próxima ação verificável. Para tarefas pontuais, faça a verificação proporcional à mudança. A matriz completa se aplica ao fechamento de candidatas. Documentação isolada exige revisão de conteúdo, links e diff.

## 2. Coordenação

| Papel | Responsabilidade |
|---|---|
| Guardian | Coordenar fila, reservar arquivos e aparelho, integrar, revisar evidências e emitir veredito |
| Engine | Reprodução, Media3, seek, fila de áudio, codecs, DSP e transições |
| Architect | Persistência, cache, sincronização, rede, estado, concorrência e desempenho |
| Design | Fluxos, Compose, acessibilidade, idiomas, motion e evidências visuais |

Na execução individual, um agente assume os papéis em sequência. Em equipe, Guardian é o único editor dos registros compartilhados. Antes de uma edição, registre no backlog ID, responsável, arquivos, SHA base e critério de aceite. Só um escritor por checkout e um operador por aparelho. Sem isolamento, paralelize apenas leituras. Serialize Gradle no mesmo checkout e a edição de docs/PROJECT.md. Cada especialista devolve evidências em pasta privada própria por ID e rodada. Sem canal de delegação, o coordenador executa o trabalho aprovado sequencialmente ou entrega instruções de repasse. Nunca presuma que outro agente rodou.

## 3. Fila e correção

| Prioridade | Critério |
|---|---|
| P0 | Crash, perda de dados, exposição de informação, cobrança indevida ou reprodução crítica interrompida |
| P1 | Regressão relevante, falha recorrente ou impacto grave no uso diário |
| P2 | Polimento ou eficiência com impacto demonstrado |
| P3 | Oportunidade futura |

Dentro de cada prioridade, trate primeiro regressões e dependências que impedem validação. Não amplie escopo nem rebaixe prioridade para liberar a versão. Registre sugestões futuras sem bloquear por melhorias opcionais.

1. Registre sintoma, condição, impacto, evidência e reprodução mínima. Separe hipóteses de causas confirmadas. Defina a medida de sucesso antes da mudança.
2. Reproduza em teste de regressão quando possível. Caso falte reprodução, colete diagnóstico seguro. Evite correções por suposição.
3. Faça a menor mudança reversível, rode o teste direcionado e a suíte afetada. Compare antes e depois nas mesmas condições. Preserve preferências, dados e comportamento alheio ao problema.
4. Revise o diff procurando corridas, callbacks vencidos, cancelamento, estados vazios, custos, falha offline, vazamentos, regressões visuais e testes que passam sem exercer o caminho real. Prefira revisão independente quando disponível. Identifique revisão própria como tal.
5. Registre evidência, resultado e commit. Atualize docs/PROJECT.md no mesmo commit. Se houver regressão, reabra o item e revalide os dependentes. Se aprovado, avance automaticamente ao próximo item autorizado.
6. Após três tentativas sem sucesso, interrompa a abordagem e reavalie a causa. Se duas abordagens distintas não produzirem progresso mensurável, marque BLOCKED com evidências e condição de retomada. Não repita comandos ou builds sem mudança relevante. Termine ao convergir ou esgotar o trabalho independente.

Estados do item: DISCOVERED → REPRODUCED → DIAGNOSED → IMPLEMENTING → TESTING → VERIFIED. Use REGRESSION para reabertura, BLOCKED para impedimento concreto e DEFERRED para trabalho fora do ciclo. Documente qualquer etapa inaplicável.

## 4. Trabalho sem aparelho e limites

- Sem autorização vigente, aparelho livre ou login, registre a dependência e prossiga com revisão, testes JVM, fixtures, AVD, acessibilidade automatizada, análise de traces e preparação de roteiros. Solicite apenas a intervenção necessária. Não tente desbloquear o aparelho.
- Com autorização, identifique dispositivo, pacote, assinatura, flags e variante. Preserve instalação principal, contas, biblioteca e volume. Use cópia isolada Motion otimizada com catálogo real para desempenho. Confirme o destino de testes instrumentados e possíveis desinstalações antes de executar. Use AVD descartável para testes destrutivos. Restaure configurações temporárias.
- Em QA, bloqueie chamadas pagas antes do transporte, inclusive Muzo, IA, prefetch e retry. Valide os bloqueios e conte tentativas e envios separadamente. Sem comprovação, use fixtures isoladas. Nunca copie credenciais, URLs assinadas ou sessões. Mantenha evidências sanitizadas e privadas.
- Não faça push, tag, publicação, troca da instalação principal ou alteração de conta sem autorização específica. Aprovação de outra versão não se transfere. O ciclo não autoriza novas funcionalidades ou mudanças visuais sem a aprovação prevista em AGENTS.md.
- Use o modelo mais econômico adequado quando houver escolha. Filtre logs, reaproveite artefatos válidos e reserve análise aprofundada para diagnóstico complexo. Não registre como utilizado um modelo indisponível.

## 5. Critérios de maturidade

Guardian registra as condições e metas em QUALITY-GATES.md antes das medições. Cada resultado inclui revisão, variante, hash do APK, ambiente, amostra, método, evidência e estado PASS, FAIL, BLOCKED ou NOT_RUN. Um teste em AVD não substitui prova física exigida. Critério inaplicável exige justificativa prévia.

- **Integridade:** zero P0/P1 em aberto, regressões impeditivas, crashes ou ANRs nos cenários, credenciais expostas, cobranças, autoplay inesperado, callbacks vencidos, solicitações redundantes comprovadas ou chamadas proibidas em modo offline.
- **Build:** suíte automatizada aplicável integralmente verde, lint debug e release sem erros, builds otimizadas e testes instrumentados realmente executados. Verifique catálogo real, isolamento de QA, compatibilidade de atualização e recursos dos 32 idiomas.
- **Reprodução:** 100 seeks por modalidade autorizada, P95 abaixo de 1,5 s em rede controlada e nenhuma falha recuperável persistente. Use mídia própria e fixtures para volume repetitivo. Separe testes sintéticos de amostras reais, registre falhas e extremos. Valide 60 minutos contínuos sem interrupção indevida. Não gere carga excessiva ou histórico pessoal artificial.
- **Experiência:** Home sem sessão, pausada e tocando a 120 Hz, alvo de até 3,55% de quadros atrasados e P95 até 15 ms por condição. Controle álbum, memória, rede e inicialização contra a referência. Faça cinco séries comparáveis por cenário crítico. Valide RTL, idioma longo, fonte 1× e 1,5×, temas, TalkBack e movimento reduzido.
- **Método:** registre N, mediana, P95 pela posição ceil(0,95 × N) na série ordenada, máximo e falhas. Diferencie estado, posição, PCM e som audível. Compare mesmo hardware, frequência, rede e carga. Não misture gravação de tela com profiling. Não esconda resultados fora da meta.
- **Convergência:** faça duas rodadas finais consecutivas do roteiro crítico congelado sobre o mesmo SHA e os mesmos APKs identificados por variante. Rode a suíte completa na integração e no fechamento. Uma mudança de SHA ou binário reinicia a contagem das rodadas finais. Preserve medições anteriores como histórico. Não crie commits de relatório entre as rodadas.

GO para CI exige todos os critérios obrigatórios aprovados, revisão do diff e duas rodadas válidas. Qualquer falha, bloqueio ou ausência de medição obrigatória resulta em NO-GO com próximo passo concreto. GO não publica. Após autorização específica de Felipe, valide separadamente assinatura oficial, migração e integridade antes da distribuição.

## 6. Memória privada e encerramento

Preserve o formato existente e atualize somente o que mudou. Grave o resumo STATE.json por substituição atômica após os outros registros. Não registre segredos ou dados pessoais.

| Registro | Conteúdo mínimo |
|---|---|
| STATE.json | branch, commit, version, versionCode, cycle, lastTest, passed, pending, open, fixed, nextAction, oppo, gates |
| BACKLOG.md | ID, prioridade, estado, responsável, arquivos, reprodução, causa, aceite, teste, commit e evidência |
| QUALITY-GATES.md e BASELINE.json | critérios, condições e referência anterior |
| METRICS.csv e TEST-MATRIX.md | resultado por rodada, variante, revisão, método e evidência |
| REGRESSIONS.md e DECISIONS.md | regressões, decisões, tentativas e motivo de descarte |
| BLOCKERS.md e NEXT-ACTIONS.md | impedimento, condição de retomada e próxima ação segura |
| RELEASE-READINESS.md | SHA, hashes, duas rodadas, riscos, pendências e GO ou NO-GO |
| DEVICE-QUEUE.md | janela autorizada e roteiro físico, estados pendentes e proteção de recursos |
| AUTOMATION-COVERAGE.md | cobertura por nível, fixtures, negativos e lacunas sem inferências físicas |
| ARTIFACT-INDEX.json | SHA, hashes, versão, variante, evidência e localização privada |
| NIGHTLY-RESULTS.md | execuções realmente realizadas, seeds, amostras, duração, recursos e pendências |

Ao concluir uma rodada, informe o que mudou, testes executados e pendentes, evidências e a próxima ação. Se faltar acesso, encerre com ponto de retomada, sem alegar execução contínua em segundo plano.

## 7. Workspace e execução permanente

- WAVE_HOME é a raiz central privada. O inventário é obrigatório antes de qualquer mudança e distingue recursos ativos, requeridos, referência, regeneráveis, temporários, duplicados, compartilhados e desconhecidos. Se o worktree é gerenciado por outra ferramenta, mantenha-o no local necessário e registre referência; não copie seu Git vinculado.
- Novos APKs vão para builds; relatórios para reports; logs, capturas e traces para evidence; fixtures reutilizáveis para laboratory. Segredos e recursos compartilhados permanecem externos. Novos AVDs exclusivos usam ANDROID_AVD_HOME em WAVE_HOME, sem alterar globalmente ANDROID_USER_HOME ou chaves de debug.
- As categorias de QA separam L1 (JVM, lint e estática), L2 (AVD e instrumentação), L3 (áudio/rede sintéticos determinísticos) e L4 (hardware autorizado). Reaproveite infraestrutura antes de introduzir frameworks. Os laboratórios registram seeds, hash, casos negativos, séries, falhas e limites.
- Combine o fluxo de engenharia com estados ENGINEERING-PENDING/PASS/FAIL e o fluxo físico com DEVICE-PENDING/PASS/FAIL; acompanhe RELEASE-BLOCKED/READY separadamente. Um ENGINEERING-PASS permite usar a candidata como base provisória. Não libera publicação, validação física ou mudanças condicionadas ao hardware.
- L3 separa PCM processado, resultado observado no sink e som de saída. Para visual, congele configuração/fixture, selecione matriz reduzida ou ampla conforme o checkpoint e só atualize referências com aprovação. Para duração, use mídia e rede locais, seeds determinísticas e volume conforme capacidade medida; nenhuma chamada de IA por repetição.
- Sempre faça prévia de limpeza, contabilize por arquivo físico sem seguir links para fora da raiz e preserve controles, estudos ativos, evidências finais e qualquer recurso externo. Temporários só removíveis depois de confirmar origem; logs/capturas intermediários têm retenção inicial de sete dias; builds intermediários, três por variante.

## Gate obrigatório de onboarding para APK privado

Antes de empacotar nova candidata privada, execute as duas rodadas do gate de onboarding
com os mesmos hashes do app de QA e de instrumentação. Execute só em AVD Wave explicitamente
nomeado e offline; não use OPPO, login, conta real ou transportes externos. A tela real é
montada com conta fictícia no processo de instrumentação. Nenhum bypass ou fixture de login
é incluído no APK de avaliação.

```bash
WAVE_REAL_PLAYBACK=0 WAVE_YTM_PILOT=0 ./gradlew --offline -PwaveSyncTest=true :app:assembleDebug :app:assembleDebugAndroidTest
python3 qa/onboarding-gate.py --serial emulator-NNNN --rounds 2 --out /caminho/privado/rodada-nova
```

Exija sete casos por rodada: fluxo de quatro etapas em claro, compacto/escuro e árabe RTL;
fluxo anônimo de três etapas; salvar opt-out; histórico subordinado a auto-sync, com opção
configurar depois; opt-in isolado. Conserve capturas, estado, área de toque, ordem geométrica e
hashes. Isso não substitui TalkBack físico, reautenticação ou verificação de rede de sincronização.
Confira a identidade do APK privado, assinatura e upgrade incremental preservando a marca de
conclusão do onboarding antes de entregá-lo. Sem validação física GO, ele permanece só para avaliação.
