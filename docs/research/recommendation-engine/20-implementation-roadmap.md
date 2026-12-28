# Roadmap

Cinco fases comprometidas e uma condicional. A reorganização segue três critérios, e o terceiro
foi incorporado depois da revisão independente:

1. cada fase pode ser desfeita sem reinstalar o app;
2. nenhuma fase depende de ganho estatístico para provar valor;
3. **nenhuma fase perigosa entra antes de existir uma forma de medir o que ela fez.**

Esforço estimado: **~20 pessoa-dias** nas fases comprometidas.

## Contrato de migração e rollback

**Estado**: banco na **versão 6**, com seis migrações explícitas (`MIGRATION_1_2` a `MIGRATION_5_6`,
`LocalLibrary.kt:236-444`) e `addMigrations(…)` sem fallback destrutivo (`LocalLibrary.kt:447`) — o
`fallbackToDestructiveMigration` nunca foi ligado, e a regra é que continue assim. Os esquemas são
exportados (`app/schemas/com.wave.music.LocalLibrary/1..6.json`) e entregues como asset dos testes
instrumentados.

### Por que reverter o APK deixa de ser seguro

O Room guarda a versão e a identidade do esquema no próprio arquivo. Um arquivo em 7 aberto por um
build que declara 6 não é ignorado: a abertura lança exceção, e sem fallback destrutivo o app não
abre. No celular que Felipe usa todos os dias isso não é um teste que falhou — é o app parado.

Daí três regras, e a primeira é a que muda hábito:

- **Rollback é por comportamento.** Um build que continua declarando 7, com a flag de leitura
  (`EVENT_V2`) desligada, devolve o comportamento antigo com o esquema novo.
- **Nunca instalar um build que declare menos que 7** num aparelho onde 7 já rodou. Isso inclui
  reinstalar a beta.24 publicada: ela não abre mais ali sem desinstalar e perder o banco.
- **Remover esquema é migração futura**, uma 7→8 que descarta colunas — nunca uma volta de número de
  versão.

### O que a 6→7 faz, nominalmente

Aditiva e só aditiva. Nenhum `DROP`, nenhum rename, e o único `UPDATE` em dado existente é o carimbo
do legado.

```sql
ALTER TABLE `play_events` ADD COLUMN `endReason` TEXT NOT NULL DEFAULT 'UNKNOWN'
ALTER TABLE `play_events` ADD COLUMN `playOrigin` TEXT NOT NULL DEFAULT ''
ALTER TABLE `play_events` ADD COLUMN `surface` TEXT NOT NULL DEFAULT 'unknown'
ALTER TABLE `play_events` ADD COLUMN `sessionId` TEXT NOT NULL DEFAULT ''
ALTER TABLE `play_events` ADD COLUMN `accountScope` TEXT NOT NULL DEFAULT ''
ALTER TABLE `play_events` ADD COLUMN `recordingKey` TEXT NOT NULL DEFAULT ''
ALTER TABLE `play_events` ADD COLUMN `queuePosition` INTEGER NOT NULL DEFAULT -1
ALTER TABLE `play_events` ADD COLUMN `sourceRank` INTEGER NOT NULL DEFAULT -1
ALTER TABLE `play_events` ADD COLUMN `strategyId` TEXT NOT NULL DEFAULT 'unknown'

CREATE TABLE IF NOT EXISTS `play_impressions` (
    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    `sessionId` TEXT NOT NULL,
    `strategyId` TEXT NOT NULL,
    `queuePosition` INTEGER NOT NULL,
    `trackId` TEXT NOT NULL,
    `shownAtMs` INTEGER NOT NULL,
    `generationLatencyMs` INTEGER NOT NULL
)
CREATE INDEX IF NOT EXISTS `index_play_impressions_shownAtMs` ON `play_impressions` (`shownAtMs`)
CREATE INDEX IF NOT EXISTS `index_play_impressions_sessionId` ON `play_impressions` (`sessionId`)

UPDATE `play_events` SET `endReason` = 'UNKNOWN_LEGACY'
```

**O default precisa existir dos dois lados.** Cada campo novo da entidade leva
`@ColumnInfo(defaultValue = …)` idêntico ao DDL. Com default só no Kotlin, o Room espera a coluna sem
default e a validação pós-migração falha; com default só no DDL, a entidade compila uma coluna sem
default e falha igual. É o detalhe que custa uma tarde quando descoberto no teste.

**Sem índice novo em `play_events`.** O relatório filtra por `surface` e ordena por `startedAtMs`, que
já tem índice; `surface` tem cardinalidade baixa e um índice nela só ocuparia espaço.

### Como a migração é provada

O atalho da 5→6 não serve aqui: lá a migração não mudava esquema, e o teste podia montar o arquivo v5
com as entidades de hoje. Agora as entidades são as de 7, e o passado tem de vir do `6.json`
exportado.

`MigrationSixToSevenTest`, com `MigrationTestHelper`: cria o banco em 6 a partir do esquema exportado,
insere uma fixture representativa (eventos, favorito, playlist com entradas, feedback e uma linha do
outbox), abre pelo caminho de produção (o `addMigrations` completo) e assere: abre, valida, preserva
as contagens, carimba `UNKNOWN_LEGACY` **só** nas linhas antigas e deixa os defaults nas colunas
novas.

**Dependência que falta**: `androidx.room:room-testing` não está declarado no build. O comentário em
`app/build.gradle.kts:203-207` diz que os schemas são asset do `MigrationTestHelper`, mas a
dependência não existe — o `MigrationFiveToSixFileTest` contornou por texto, como ele mesmo registra.
Entra como `androidTestImplementation` na mesma versão do runtime (2.8.5). A alternativa — montar o
banco 6 lendo o `createSql` do JSON com um helper próprio — é mais uma peça para ficar errada.

### Portas de mão única

A variante de laboratório (`-PwaveSyncTest=true`, sufixo `.synctest`) tem pacote e banco próprios: é
onde a migração roda primeiro, sem risco para a instalação principal. A primeira execução do esquema 7
**no aparelho**, porém, fecha a porta — a partir dali a beta.24 publicada não abre mais ali. Isso
precisa ser decisão explícita de Felipe, com o banco copiado de antemão, e não efeito colateral de um
`connectedAndroidTest`.

### Regras que valem para as fases seguintes

1. Toda coluna nova é aditiva, com default, e escrita independentemente da flag.
2. A flag governa a leitura; desligar devolve o comportamento antigo sem tocar no esquema.
3. O esquema só encolhe numa migração própria, quando a flag já não existir há tempo suficiente.
4. Todo upgrade é provado a partir do esquema exportado anterior, com fixture — nunca do banco vazio.

É a parte do plano que protege o aparelho de quem usa.

## Fase 0 — Estancar — **EXECUTADA em 2026-12-27**

**Objetivo**: eliminar defeitos que não exigem desenho novo.

| item | arquivo | mudança |
|---|---|---|
| perfil sempre populado | `MusicModel.kt:1925-1935` | hidratar do Room e não depender de coletor; `flowOn(Default)` |
| período não vaza para o motor | `MusicModel.kt:1926` | tirar `_insightPeriod` do fluxo que alimenta o rádio |
| normalização de artista | `MusicModel.kt:1590`, `:1652` | usar `DiversityEngine.primaryArtistKey`, com normalização também na leitura para o histórico legado |

**Está na `main`, mas não pelo commit que esta seção citava.** O SHA original (`0f3f4206`) ficou
órfão: era um commit na `feat/curtidas-offline`, e o `git reset --hard` que usei para separar os
commits de rádio e exportação o deixou fora de toda branch — `git branch -a --contains` não devolve
nada para ele. O conteúdo foi refeito e chegou à `main` em `99f6ba1a` (a semente do perfil fora da
thread principal, com o rádio esperando por ela) e `ab11e1fc` (histórico e ranker com a mesma junção
de crédito). Os três itens da tabela estão no código da `main`; o commit que os continha, não.

**Fora de escopo, de propósito**: agregar o perfil por chave de gravação. `PlayEventRow` guarda
apenas `trackId` e `artistKey` (`LocalLibrary.kt:52-64`), sem título nem versão, e
`canonicalTrackKey` precisa de um `Track` completo (`DiversityEngine.kt:43-47`). Fazer isso na
Fase 0 exigiria uma coluna que só chega na Fase 1 — a primeira versão deste roadmap prometia o
impossível.

**Alcance da normalização**: cooldown e bloqueio no rádio já comparam os dois lados de forma
consistente; o defeito está na afinidade e no bloqueio dentro do autoplay. E corrigir apenas a
gravação fragmenta o histórico antigo — é preciso normalizar na leitura ou migrar as linhas.

**Testes obrigatórios**: `startSmartRadio` com perfil vazio (hoje inexistente — A13); período da
tela de estatísticas não altera a fila; artista acentuado presente e ausente do perfil; eventos
legados sem normalização continuam contando.
**Aceite**: os quatro testes passam; `:app:lintDebug testDebugUnitTest` limpo.
**Rollback**: revert direto, sem tocar no banco.
**Custo**: ~2 dias.
**Resultado medido nos gates**: `:app:testDebugUnitTest` 1055 testes / 0 falhas,
`:app:lintDebug` 0 erros (403 avisos), `:app:assembleDebug` monta. Três testes novos cobrem a
normalização de acento e a exclusão com acento. Prova em aparelho: `NOT_RUN` — os dois defeitos
foram corrigidos por análise estática, não por medição de campo.

## Fase 1 — Evento confiável e mensurável

**Objetivo**: fazer o evento dizer a verdade, e existir uma forma de medir o que o motor faz.

**Escopo de dados**: `endReason`, `playOrigin`, `surface`, `sessionId`, `accountScope`,
`recordingKey`, `queuePosition`, `sourceRank`, `strategyId`; tabela de impressão com retenção de
7 dias.

**Escopo de ciclo de vida** (o que a revisão apontou e a primeira versão ignorava): hoje o evento é
fechado ao atingir 85 % da duração e `flushed = true` passa a ignorar tudo depois disso
(`MusicModel.kt:1699`, `ListeningSessionTracker.kt:44-45`, `:103-115`). Uma conclusão natural, um
avanço manual aos 90 % e uma falha aos 95 % são indistinguíveis. Corrigir exige separar **o marco
de elegibilidade** (estatística já pode contar) do **encerramento definitivo** (a entrada acabou e
o motivo é conhecido), com idempotência por entrada.

**Contrato de métricas antes de codar** ([17](17-evaluation-metrics.md)): distinguir gerado,
exibido, iniciado, concluído e rejeitado; definir o que é denominador de M1..M5; excluir eventos
legados `UNKNOWN` do denominador de qualidade.

**Por que antes do motor**: sem `endReason`, a Fase 4 aprende com falha de rede; sem impressão,
não existe taxa de aceitação; sem `recordingKey` gravada, o perfil não consolida uploads.

**Testes**: falha de fonte entre 1 s e 30 s não gera peso negativo; avanço manual aos 90 % é
distinguível de conclusão; sessão privada não grava impressão; upgrade a partir do banco da versão
anterior abre e preserva as linhas antigas.
**Aceite**: após uma semana, ≤ 5 % dos eventos novos com `endReason = UNKNOWN`.
**Rollback**: flag de leitura; colunas permanecem.
**Custo**: ~6 dias — mais que os 3 da primeira estimativa, por causa do ciclo de vida.

### Estado — implementada na branch `feat/motor-fase-1` (2026-12-27)

Doze commits sobre `8012a1bc`, locais e não publicados: contrato (3), esquema 7 (1), ciclo de vida
(2), procedência (2), `recordingKey` (1), impressão (1), relatório (1), docs (1). A sequência está em
`docs/PROJECT.md`, um registro por commit.

**O que roda de ponta a ponta**, com prova no emulador `wave_api34_qa`:

- a impressão nasce na instalação da fila gerada, uma linha por entrada, com retenção de sete dias
  conferida na mesma escrita, e nada em sessão privada;
- o relatório `EventAudit` lê os eventos e as impressões e sai no export de dados (`engineAudit`),
  inclusive no pacote isolado, onde o export é testado de verdade;
- a migração 6→7 é provada contra o `6.json` exportado, e a 5→6 contra o fixture real de um build de
  versão 5.

**O que continua `NOT_RUN`, e por quê:**

- **a escrita do evento no coletor** — `endReason`, `surface`, `playOrigin`, `sessionId`,
  `accountScope`, `recordingKey`, `queuePosition`, `sourceRank`, `strategyId` são capturados e escritos
  num coletor que só existe com transporte real. O teste instrumentado prova o mapeamento no modelo,
  não o disparo;
- **a migração num arquivo real do OPPO** — a primeira abertura de esquema 7 no aparelho é porta de mão
  única (ver [acima](#o-que-a-67-faz-nominalmente));
- **a prova física**: áudio real, desempenho do ColorOS e o comportamento sob conta de verdade.

**Decisões que o contrato deixou em aberto e a implementação fixou** (registradas em `PROJECT.md`):

1. impressão só para fila **gerada**; fila escolhida pelo ouvinte e anexo do autoplay não escrevem;
2. `recordingKey` cai para o id da faixa quando falta título ou crédito, nunca para `''`;
3. `EVENT_V2` é `buildConfigField`, e o build de rollback é `WAVE_EVENT_V1=1`;
4. `generationLatencyMs` é a espera do ouvinte, do toque até a fila instalável;
5. `sourceRank` é a posição na resposta do próprio seed; faixa oferecida por dois seeds fica com a
   melhor.

**O que a semana de dados precisa responder**, nesta ordem: a fatia de `UNKNOWN` dos eventos novos
(aceite ≤ 5 %); a mesma fatia por superfície, para saber se o buraco é de uma rota só; e a taxa de
aceitação (`tried / shown`) das filas geradas — o primeiro número que a impressão existe para produzir.
Se `UNKNOWN` estourar, a resposta é a reconciliação de processo morto que a fase deixou de fora, não um
motivo inventado.

## Fase 2 — Baseline reprodutível

**Objetivo**: saber quanto o motor acerta **antes** de mexer nele.

**Escopo**: avaliação temporal 70/30 ([17](17-evaluation-metrics.md)); relatório de M1..M5 por
superfície a partir do histórico real; fixtures de paridade entre o código Kotlin e o simulador
(`experiments/ranker_sim.py`).

**Por que aqui, e não depois**: a primeira versão colocava a avaliação depois das mudanças mais
arriscadas. Sem baseline medida, nenhuma mudança posterior pode ser julgada — só sentida.

**Aceite**: o relatório roda e reproduz o mesmo número duas vezes seguidas na mesma árvore.
**Custo**: ~3 dias.

## Fase 3 — Um motor, políticas por superfície

**Objetivo**: acabar com as quatro políticas concorrentes.

**Escopo**: `SurfacePolicy` com **os quatro modos do Smart Radio preservados como estão hoje**
(0,20 em Favoritos, 0,85 em Descoberta), autoplay passando pelo escore, "tocar similar" ganhando
cooldown de artista, Home com política própria.

**Aceite**: as cinco superfícies chamam o mesmo ponto de entrada; teste que muda uma política e
confirma que só aquela superfície mudou; latência dentro do orçamento de
[15](15-performance-and-privacy.md).
**Risco**: regressão percebida no autoplay. Mitigação: flag por superfície, ligada uma de cada vez.
**Rollback**: flag.
**Custo**: ~5 dias.

## Fase 4 — Novidade, saturação e sessão — medidas, não presumidas

**Objetivo**: melhorar o ranqueamento com evidência, e não com convicção.

**Escopo**: separar `novelty` de `saturation`; perfil de sessão atrás de flag; âncora de sessão no
autoplay.

**O que a ablação já disse (e limita o escopo)**: sessão isolada melhora 1,3 pp no gosto estável e
piora 2,7 pp na deriva; novidade sobre o histórico inteiro move a deriva (55,6 % → 37,5 %) e custa
21,9 pp no estável; o pacote dos dois é pior que o atual no agregado
([16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado)).
Portanto: **as três coisas entram separadas, com flag separada, e cada uma só fica se melhorar M1
e M2 na medição da Fase 2** — não porque a teoria é boa.

**Reescrita de fila**: só depois de existir proveniência por entrada (`strategyId` e origem), e
preservando itens que a pessoa adicionou, moveu ou embaralhou à mão — `Playback` tem `enqueue`,
`move`, `remove`, `shuffle` e `clearUpcoming` (`Playback.kt:816-819`), e proteger duas posições não
protege nada disso. Enquanto isso não existir, a fila só é estendida no fim, como hoje.

**Aceite**: cada flag liga e desliga sem alterar o comportamento das outras; nenhum item de origem
manual é removido por reescrita.
**Custo**: ~4 dias.

## Fora do compromisso

| item | estado |
|---|---|
| bandit sobre estratégias | só com impressão registrada e ≥ 8 semanas de dados |
| coocorrência em tabelas | só se a Fase 2 mostrar que o ranqueador não explica a repetição |
| adaptação do peso de sessão | depois de a Fase 4 provar que a sessão ajuda |
| embeddings acústicos | [12](12-audio-embeddings.md) |
| back-end | [14 §9](14-proposed-architecture.md#9-app-ou-back-end--a-decisão) |

Nada aqui está prometido. São hipóteses com porteira, e a porteira é medida.

## Se o tempo for curto

Só a **Fase 0**: dois dias, reversível, sem tocar no banco, e ataca o defeito que mais custa.

Depois dela, **Fase 1**, que é a que decide se o resto vale algo. A tentação de pular direto para a
sessão é a que a ablação desmontou.
