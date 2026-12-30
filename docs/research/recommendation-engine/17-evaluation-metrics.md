# Métricas e avaliação

## O problema de partida

Avaliação clássica de recomendação pressupõe rótulos de relevância e impressões. O Wave tem
um usuário por instalação, nenhum rótulo explícito em escala e **zero impressões registradas**.
Das métricas listadas no prompt original, a maioria é inaplicável aqui — não por falta de
ambição, mas por falta de dado:

| métrica | dá para medir hoje? | por quê |
|---|---|---|
| Precision@K, Recall@K | não | exige saber o que era relevante e não foi servido |
| NDCG@K, MAP, MRR | não | exige ranking ideal de referência |
| Hit Rate@K | não | exige impressão + escolha |
| CTR / taxa de aceitação | **não** | não há impressão registrada (L1) |
| Catalog/Artist Coverage | sim | sobre a fila gerada, não sobre o efeito |
| Intra-List Diversity | sim | calculável da fila |
| Repetition Rate, Artist Repetition Rate | sim | calculável da fila |
| Early Skip Rate | sim | `play_events.skippedEarly` |
| Completion Rate | sim | `play_events.completionRatio` |
| Replay Rate | sim | `play_events.repeated` (com a limitação H11) |
| Save Rate / Playlist Addition Rate | sim, após instrumentar | favoritos existem, playlist existe; falta ligar ao motor |
| Session Continuation Rate | sim, após instrumentar | precisa de `sessionId` |
| Novelty, Serendipity, Calibration | parcialmente | novidade sim; serendipidade exige rótulo de "conhecido" |
| Recommendation Latency | sim | tempo entre pedido e fila pronta |
| Playback Failure Rate | sim | métricas do player já existem |

## Conjunto mínimo proposto: cinco métricas

Escolhi cinco porque uma métrica que ninguém olha é pior que nenhuma. Todas são calculáveis a
partir de `play_events` e da fila gerada, sem servidor — e, depois da impressão local que a Fase 1
cria, com o denominador medido em vez de estimado.

| # | métrica | definição operacional | o que decide |
|---|---|---|---|
| M1 | **Taxa de skip cedo** | `skippedEarly / eventos`, por superfície | se a recomendação está errada |
| M2 | **Taxa de conclusão** | `completionRatio ≥ 0,80 / eventos` | se a recomendação é boa |
| M3 | **Repetição de artista na fila** | maior fração de um artista nas 20 primeiras posições | se a diversidade está saudável |
| M4 | **Taxa de novidade aceita** | faixas nunca ouvidas com conclusão ≥ 0,80 / faixas nunca ouvidas **iniciadas** | se a exploração vale a pena |
| M5 | **Latência de geração** | p50/p95 até a fila ficar pronta | se o motor cabe no orçamento |

M1 e M2 juntas evitam o erro clássico de otimizar uma só: uma fila de sucessos antigos tem M1
baixo e M4 zero.

**Contrato que precisa estar escrito antes de implementar** — a primeira versão deixava ambíguo:

| conceito | definição |
|---|---|
| gerado | entrou na fila produzida pelo motor |
| exibido | ficou visível ao usuário (impressão) |
| iniciado | passou de 1 s tocando (hoje: existência de `play_event`) |
| concluído | `completionRatio ≥ 0,80` |
| rejeitado | skip cedo **com** `endReason = USER_SKIP` |

M4 usa iniciado no denominador e concluído no numerador — não "não pulou", que é o que o simulador
faz e é mais generoso que a definição. M1 usa exibido quando a impressão existir; antes disso, usa
iniciado, e o documento diz qual dos dois foi usado em cada número.

### Métricas auxiliares por superfície

O motor é um, as superfícies são cinco, e elas querem coisas diferentes. Comparar o skip do
autoplay com o do rádio é comparar contextos diferentes. Toda métrica deve ser lida **por
superfície**, o que exige o campo `surface` proposto em
[04](04-behavioral-signals.md#3-taxonomia-proposta).

## O contrato do evento

A tabela acima responde "o que é cada conceito". Esta seção responde a pergunta que a implementação
vai fazer: **qual coluna guarda isso, com que valor, e o que fica de fora**. Ela existe antes do
código de propósito — a [Fase 1](20-implementation-roadmap.md#fase-1--evento-confiável-e-mensurável)
depende dela, e a primeira versão do roadmap prometia números sem dizer de onde vinham.

### As colunas

Todas entram por migração aditiva, com default, e são escritas **sempre**. A flag `EVENT_V2` governa
a leitura, não a gravação: coluna fora da leitura é dado preservado, não dado descartado.

| coluna | default | escrita quando | significado |
|---|---|---|---|
| `endReason` | `UNKNOWN` | no encerramento definitivo | por que a entrada acabou |
| `playOrigin` | `''` | no início da entrada | o que o ouvinte pediu (rota ou rótulo da origem) |
| `surface` | `unknown` | no início | onde a entrada foi iniciada |
| `sessionId` | `''` | no início | agrupa entradas contíguas da mesma sessão de escuta |
| `accountScope` | `''` | no início | a mesma identidade de escopo que o `SyncStore` usa |
| `recordingKey` | `''` | no início | identidade da gravação ouvida, para consolidar uploads e versões |
| `queuePosition` | `-1` | no início | posição na fila quando a entrada começou |
| `sourceRank` | `-1` | no início | posição na resposta do catálogo que ofereceu a faixa |
| `strategyId` | `unknown` | no início | qual política produziu a entrada, versionada |

Mais a tabela de impressão, com retenção de sete dias:
`play_impressions(sessionId, strategyId, queuePosition, trackId, shownAtMs, generationLatencyMs)`.
O que a impressão acrescenta é o denominador que hoje não existe — "exibido" — e o valor de M5, que
não cabe em `play_events` porque é propriedade da fila, não da entrada.

**`generationLatencyMs` não estava na lista do roadmap.** Entra porque o contrato exigiu um lugar
para M5 e uma tabela por geração seria um segundo esquema para um único número. Repetir o valor nas
até 25 linhas de uma geração é redundância conhecida e barata; dois esquemas para medir cinco
números, não.

### `endReason`: a taxonomia

| valor | quando | quem observa |
|---|---|---|
| `COMPLETED` | a entrada chegou ao fim da faixa | o player, no fim natural |
| `USER_SKIP` | o ouvinte saiu da entrada: próxima, anterior, ou escolheu outra coisa | os caminhos de avanço e de nova escolha |
| `QUEUE_REPLACED` | uma seleção nova substituiu a fila com a entrada ainda tocando | a instalação de fila |
| `SOURCE_ERROR` | a fonte falhou; a entrada acabou por falha, não por escolha | o resolvedor de fonte |
| `ACCOUNT_CHANGED` | o escopo da conta mudou no meio da entrada | `onAccountScopeChanged` |
| `UNKNOWN` | acabou e o motivo não foi observado | default |
| `UNKNOWN_LEGACY` | escrito **só** pela migração 6→7, nas linhas que já existiam | nunca pelo app novo |

**"rejeitado" não é `endReason`.** É `USER_SKIP` **e** `skippedEarly`: o valor diz quem saiu, a
coluna antiga diz quão cedo. Manter as duas separadas é o que permite M1 continuar comparável com o
histórico inteiro, inclusive o de antes da fase.

**`APP_CLOSED` fica de fora desta fase, e é decisão, não esquecimento.** Um processo morto pelo
sistema não escreve nada. Carimbar "o app fechou" exigiria persistir a entrada aberta e reconciliar
na volta — uma tabela e um caminho de recuperação que não são os desta fase. Até lá esse caso é
`UNKNOWN`, e é exatamente o que o orçamento de ≤ 5 % paga. Se o número estourar por causa disso, a
resposta é implementar a reconciliação; inventar um motivo observado é que não.

**`COMPLETED` não é `completionRatio ≥ 0,80`.** Um avanço manual aos 90 % é `USER_SKIP` com razão de
conclusão acima de 0,80. É precisamente a distinção que a fase existe para criar; por isso M2
continua usando a coluna antiga, e não `endReason`.

O evento pode nascer com `UNKNOWN` e ser atualizado no encerramento definitivo — o que a invariante e
o orçamento cobram é o **valor final** da linha, não a ausência de `UNKNOWN` em algum instante.

### `strategyId`: versionado, porque o ranqueador vai mudar

| valor | produtor |
|---|---|
| `radio/v1/favorites`, `radio/v1/track_seed`, `radio/v1/multi_seed`, `radio/v1/discovery` | o gerador do rádio, um por `RadioMode` |
| `autoplay/v1` | o preenchimento automático da fila |
| `manual` | escolha vinda da interface: tocar, tocar fila, tocar entrada, anexar |
| `restored` | fila reconstruída depois de o processo morrer, carimbada no `restoreCheckpoint` |
| `unknown` | default, e o que sobra |

O prefixo de versão não é enfeite: quando o ranqueador mudar, o mesmo rótulo passaria a significar
duas coisas e nenhuma comparação entre antes e depois seria honesta. Política nova é rótulo novo;
comparar `radio/v1` com `radio/v2` passa a ser um ato explícito.

### `sourceRank`: a posição da fonte, não a nossa

É o índice da faixa **na resposta do seu próprio seed**, antes do escore, do interleave e da
diversidade. `-1` quando a entrada não veio do catálogo — manual, anexada do histórico, arquivo
local.

Não é o índice no `interleaved`: esse já é resultado do nosso merge, e medir a nós mesmos com a
nossa régua é a armadilha que
[16](16-experiments-and-benchmarks.md#e1e3--comparação-de-ranqueadores-com-ablação) registrou uma
vez. Também não é `queuePosition`, que é onde a faixa acabou depois de tudo.

**Limite declarado**: o seed não é guardado, então dois ranks iguais vindos de seeds diferentes são
indistinguíveis. Para a pergunta da Fase 2 — "rank baixo do catálogo vira skip?" — basta. Atribuir
seed é outra coluna, e entra se e quando a pergunta existir.

### A chave de proveniência: `queueGeneration:entryId`

A proveniência viaja com a entrada, indexada pela mesma chave que o rastreador de sessão já usa, e é
**capturada no `begin` e lida no `flush`** — no fechamento a fila já mudou: o índice, a ordem e às
vezes as faixas.

Duas consequências que a implementação precisa respeitar:

1. **Ids viajam com as entradas.** Embaralhar e mover preservam a proveniência; descartar as
   indisponíveis não a desalinha. Casar por índice de saída estaria errado nos dois casos.
2. **Fila restaurada não tem proveniência.** Depois de o processo morrer a fila volta sem mapa:
   `restored`, explícito. É isso que o relatório conta como não atribuído.

### As invariantes que um teste pode conferir

1. `skippedEarly = 1` ⇒ `endReason = USER_SKIP`.
2. `endReason = COMPLETED` ⇒ `completionRatio ≥ 0,80` (o contrário não vale).
3. `sourceRank = -1` ⇔ a entrada não veio do catálogo.
4. Todo evento escrito pela versão nova tem `strategyId` não vazio.
5. Sessão privada não escreve evento **nem** impressão; `accountScope` vazio significa "sem conta",
   nunca "privado".
6. `UNKNOWN_LEGACY` só aparece em linhas anteriores à migração.

### Denominadores

| métrica | numerador | denominador | exclui |
|---|---|---|---|
| M1 | `skippedEarly = 1` | exibido; antes da impressão, iniciado | `UNKNOWN_LEGACY` |
| M2 | `completionRatio ≥ 0,80` | iniciado | `UNKNOWN_LEGACY` |
| M3 | maior fração de um artista nas 20 primeiras posições | a fila gerada (impressão), não eventos | filas restauradas |
| M4 | nunca ouvida com `completionRatio ≥ 0,80` | nunca ouvida iniciada | `UNKNOWN_LEGACY` |
| M5 | p95 da latência até a fila pronta | gerações | gerações terminadas em falha |

Todo relatório diz **qual denominador usou** — exibido ou iniciado. Um número sem essa etiqueta é a
primeira versão deste documento outra vez.

Os números derivados de `endReason` excluem `UNKNOWN_LEGACY`. Os derivados de `skippedEarly` e
`completionRatio` não precisam: essas colunas já existem nas linhas antigas, e é por isso que M1 e M2
continuam comparáveis através da fase.

### O que a implementação fixou

O contrato não dizia tudo, e onde ele calou a implementação decidiu — registrado aqui para que a
próxima leitura não precise deduzir do código:

- **A impressão é da fila gerada.** Fila escolhida pelo ouvinte e anexo do autoplay não escrevem: o
  primeiro mediria a escolha dele com a régua do motor, o segundo não é instalação de fila. M1 na
  população "exibido" é, na prática, o rádio.
- **`recordingKey` nunca sai vazio.** Sem título ou sem crédito ela cai para o id da faixa. A coluna
  agrupa o arquivo sozinho em vez de juntar todo arquivo sem crédito num balde só.
- **`EVENT_V2` é de build, não de tela.** `WAVE_EVENT_V1=1` gera o build de rollback: esquema 7,
  colunas escritas, leitura antiga.
- **`generationLatencyMs` conta a espera do ouvinte**, do toque até a fila instalável — inclusive a
  espera do perfil, que é tempo sentido e não tempo de rede.
- **A oferta é `(sessão, faixa, produtor)`**, e a taxa de aceitação divide essas ofertas distintas: a
  mesma faixa em duas posições de uma fila é uma oferta só, e uma entrada iniciada responde pelas
  duas. O produtor entrou porque estava faltando: sem ele, uma escuta feita pela busca contava como
  aceitação do rádio que ofereceu a mesma faixa mais tarde naquela sessão, e um pulo que o rádio
  coletou era cobrado de uma seleção manual.
- **O marcador de estado diz como a entrada saiu, não se ela foi ouvida.** `Ended` e
  `advancedAutomatically` só valem `COMPLETED` com `completionRatio ≥ 0,80`; abaixo disso a linha é
  `UNKNOWN`. É a invariante 2 lida ao pé da letra: um seek para os últimos segundos termina a faixa no
  player e deixa 4 % de escuta. O preço é a entrada sem duração conhecida — sem razão, ela não pode
  afirmar conclusão —, e é o orçamento de `UNKNOWN` que paga.
- **"rejeitado" é `USER_SKIP`, e só ele.** `skippedEarly = 1` exige `endReason = USER_SKIP`: trocar de
  fila, trocar de conta ou falhar a fonte são entradas que saíram cedo, não faixas recusadas. Era o
  que a invariante 1 já dizia; até a correção, a coluna era escrita por qualquer motivo que não fosse
  falha de fonte.
- **Rota não classificada é `unknown`, não `home`.** `home` é o nome da estante, e só uma fila que
  declara ter aberto ali o carrega. Um contexto que a taxonomia não descreve entra no orçamento de
  `UNKNOWN` — é o que o mede — em vez de ir para os números da estante.
- **M1 sobre "exibido" divide por tudo o que foi exibido**, e não só pelo que foi exibido e iniciado.
  Uma oferta que ninguém tocou é parte do que a oferta produziu; deixá-la de fora faria uma fila
  ignorada embelezar a taxa. O numerador conta ofertas distintas, como o denominador.
- **A janela das impressões tem dois fins.** O passado é a retenção de sete dias; o futuro existe
  porque `shownAtMs` é o relógio de parede e um aparelho atrasado guarda linhas datadas à frente de
  agora. Elas ordenavam como as mais novas de todas e empurravam para fora da leitura justamente as
  filas que o listener tinha visto; agora ficam fora da janela, sem serem apagadas.
- **Denominador amostrado se declara amostra.** A leitura carrega um número limitado de linhas; quando
  a janela guarda mais, `shown` é um corte e a exportação carrega `shownTruncated`. Um denominador que
  é amostra e não diz é pior que um menor que diz que é menor.
- **O tempo ouvido vem do relógio monotônico.** O tempo de parede fica para o carimbo de data. Sem
  isso, adiantar o relógio do aparelho dois minutos somava dois minutos de escuta ao que estivesse
  tocando — e podia registrar 100 % de uma faixa nos primeiros segundos.
- **Falha de fonte que avança é `SOURCE_ERROR`, não `COMPLETED`.** Com próxima entrada na fila, o motor
  segue adiante em vez de parar, e o avanço é idêntico ao de uma faixa ouvida até o fim. O estado passou
  a declarar a causa (`previousEntryFailed`); antes, a mesma falha era `SOURCE_ERROR` na última entrada
  e conclusão no meio da fila.
- **Cada volta do "repetir faixa" é uma ocorrência.** O reinício mantém geração, id e índice; sem um
  contador de voltas, três reproduções viravam uma linha com `playedMs` de três e uma ocorrência na
  contagem.
- **A entrada ainda tocando não é um fim desconhecido.** A linha nasce no marco de 85 % e o motivo
  final só existe no fechamento; lida como `UNKNOWN`, ela cobrava do teto de 5 % uma entrada que não
  terminou. Ela continua no denominador — foi iniciada — e sai de todos os numeradores de motivo; o
  relatório declara `stillPlaying` para que as colunas fechem, no total e em cada superfície. Só o marco
  abre a linha: uma linha que já recebeu motivo não é "aberta" por nada.
- **A reseleção só herda a fila que o índice descrevia.** A geração de origem viaja com a declaração, e
  um comando que não moveu nada liquida com `null`: presumir que os ids são os mesmos numa fila que o
  modelo nunca declarou daria o produtor da fila anterior a uma fila que ninguém descreveu.
- **A fração pertence à faixa que está tocando, e some antes da seleção nova aparecer.** `playback` e
  `progress` são lidos em par pelo mesmo coletor, que é retomado dentro da instalação: zerada depois, a
  entrada nova era lida com a posição da anterior e abria a sessão já com metade ouvida.
- **O carimbo de motivo pertence à entrada que o motor mostra**, não à que o coletor tem aberta. O
  coletor é retomado dentro da instalação enquanto não está suspenso, e ele suspende em toda linha que
  escreve: um carimbo escrito nessa janela descrevia uma entrada que já tinha terminado.
- **A fila continua sendo a produtora quando o listener toca outra entrada dela.** Selecionar uma
  entrada já instalada muda a geração sem trocar a fila, e a declaração disso vem *antes* da chamada ao
  motor: a leitura em linha da geração nova, sem a declaração, adotava a geração como desconhecida e
  limpava o mapa inteiro — um toque numa fila do rádio tirava o produtor de todas as entradas dela.
- **O anexo do autoplay é gravado por quem anexa.** O runtime é quem mantém a fila abastecida, e
  continua abastecendo sem interface; a gravação vivia numa porta do modelo que não existe nessa hora,
  e a entrada anexada chegava ao evento como `unknown` com `sourceRank = -1` — o conselho do catálogo
  arquivado como escolha que ninguém fez.
- **Silêncio de stream travado não é escuta.** A fase acompanha a intenção do listener, então um
  travamento de rede mantinha `Playing` e os segundos parados entravam no tempo ouvido — a mesma falha
  do início não preparado, um nível abaixo. `Playback.audible` é a resposta do próprio player, e
  `isAudible` passou a exigi-la.
- **Comando de fila que não move nada não carimba motivo.** `playQueued` de um id que já saiu da fila, e
  a instalação que não instalou nada, voltam sem tocar em nada; o carimbo de `QUEUE_REPLACED` ficava e
  rotulava o fim natural da faixa que continuou tocando.
- **A conta corrente é a do modelo; a lembrada vale só sem modelo.** A resposta nula do modelo cobria
  duas coisas diferentes — não há modelo, e há modelo sem ninguém conectado — e a segunda caía no valor
  lembrado: depois de uma saída de conta, a entrada anônima saía assinada com a conta que tinha saído.

### O que a fase não mede

- impressão além dos sete dias de retenção, logo nenhuma curva de exposição longa;
- atribuição de seed, como acima;
- duas ocorrências da mesma faixa numa fila compartilham o carimbo do produtor — para o rádio, que é
  o caso real, o carimbo seria o mesmo de qualquer forma;
- se o motor melhorou. Nada aqui é melhoria, é a régua. A régua é a
  [Fase 2](20-implementation-roadmap.md#fase-2--baseline-reprodutível).

## Avaliação offline honesta: previsão temporal

O único teste offline defensável com um usuário:

1. ordenar o histórico por tempo;
2. usar os primeiros 70 % como perfil;
3. esconder os 30 % finais;
4. pedir ao ranqueador que ordene, para cada "semente" dos 30 % finais, um pool de candidatos
   que contenha a faixa real;
5. medir em que posição a faixa real cai (MRR), e quantas das 10 primeiras posições são faixas
   que de fato apareceram nos 30 % finais (Hit@10 por construção, não por rótulo).

Isso mede **previsibilidade do seu consumo passado**, não qualidade. Serve para detectar
regressão entre versões do ranqueador com o mesmo pool; não serve para afirmar melhoria.

### Armadilhas que invalidam a comparação

- **vazamento temporal**: usar eventos posteriores ao alvo no perfil;
- **pool desigual**: comparar dois ranqueadores com listas de candidatos diferentes — foi
  exatamente o erro que cometi na primeira versão do experimento e corrigi com pools pareados
  ([16](16-experiments-and-benchmarks.md#e1e3--comparação-de-ranqueadores-com-ablação));
- **laço de feedback**: o histórico contém recomendações que o próprio motor fez; medir
  previsibilidade nesse histórico premia quem repete. Mitigação: marcar `playOrigin` e rodar a
  avaliação só sobre escolhas manuais;
- **ausência ≠ rejeição**: uma faixa não tocada não é uma faixa rejeitada.

## Shadow mode: o que ele pode e não pode provar

Desenho: o motor novo gera uma fila em paralelo, grava as escolhas em uma tabela local e **não**
altera a reprodução. Compara-se a fila sombra com a fila real.

| pergunta | shadow mode responde? |
|---|---|
| a fila nova é mais diversa? | sim |
| a fila nova repete menos? | sim |
| a fila nova é mais nova/mais familiar? | sim |
| a fila nova teria sido aceita? | **não** |
| a fila nova melhora a experiência? | **não** |

Shadow mode compara **propriedades da lista**, não reação humana. É útil como teste de sanidade
e para detectar divergência grosseira antes de expor; não substitui exposição real.

## Teste A/B local, sem rastreador

Viável e recomendado, com regras duras:

- alternância por sessão (não por faixa), para não misturar contextos;
- o usuário sabe que está em teste, numa tela de laboratório — o Wave já tem precedente de
  área de laboratório privada (`RC_PRIVATE`, `QA_AUDIT`);
- resultado fica no aparelho; exportação só manual e explícita, como já acontece com o JSON de
  perfil;
- nenhum identificador de usuário sai do aparelho.

Com um usuário, o A/B tem poder estatístico baixo: para detectar uma diferença de 5 pp na taxa
de skip com 80 % de poder seriam necessárias centenas de eventos por braço. É viável no uso
diário de Felipe, inviável para afirmar efeito em usuários que ele não observa.

## Critério de aceite para qualquer mudança do motor

Uma mudança só entra se:

1. M1 e M2 não piorarem mais de 2 pp no mesmo conjunto de eventos (mesmo pool);
2. M5 (p95 de geração) ficar abaixo do orçamento definido em
   [15](15-performance-and-privacy.md);
3. passar por duas rodadas de revisão nos mesmos binários, conforme o ciclo de engenharia do
   projeto;
4. tiver comportamento definido para as quatro situações de borda: perfil vazio, sessão
   privada, modo offline e troca de conta.

O item 1 é o mais importante e o mais fácil de esquecer: **toda métrica precisa de uma
baseline medida antes**, na mesma árvore, não em uma versão lembrada.
