# Hipóteses e limitações

As 15 hipóteses levantadas na análise preliminar, verificadas uma a uma contra o código no
commit `7aa5657`. Nenhuma foi reproduzida em aparelho nesta fase: as classificações abaixo são
de **análise estática** ou de **experimento controlado** (usuário sintético, ver
[16](16-experiments-and-benchmarks.md)). A palavra "execução" só aparece onde houve execução
— a do experimento.

| # | veredito | confiança |
|---|---|---|
| 1 | **Confirmada** (estática) | alta |
| 2 | **Confirmada** (estática) | alta |
| 3 | **Confirmada** (estática + medida) | alta |
| 4 | **Confirmada** (estática + medida) | alta |
| 5 | **Confirmada** (estática + medida) | alta |
| 6 | **Confirmada** (estática) | alta |
| 7 | **Confirmada** (estática) | alta |
| 8 | **Parcialmente confirmada** | média |
| 9 | **Confirmada** (estática) | alta |
| 10 | **Parcialmente confirmada** | média |
| 11 | **Parcialmente confirmada** | média |
| 12 | **Confirmada** (estática) | alta |
| 13 | **Confirmada** (estática + medida) | alta |
| 14 | **Parcialmente confirmada** | média |
| 15 | **Confirmada — e pior que o suspeitado** | alta |

---

## H1 — Autoplay ignora o perfil de gosto (confirmada)

`Autoplay.kt:39-48` chama `DiversityEngine.selectBatch` diretamente com as recomendações
remotas. `UserTasteProfile` não aparece no arquivo. A única entrada de histórico é
`recentHistory = current.history.asReversed()` (`:43`), consumida só por identidade de
gravação e cooldown de artista (`DiversityEngine.kt:73-84`).

**Impacto**: o autoplay é a superfície mais ouvida em uso passivo e é a única das grandes que
não sabe nada do seu gosto.
**Correção**: passar pelo mesmo ranqueador do rádio. Esforço pequeno. Ver
[14](14-proposed-architecture.md).

## H2 — Smart Radio usa personalização diferente da Home e do Autoplay (confirmada)

São três sistemas, não dois:

- **Smart Radio**: `RadioGenerator` → `UserTasteProfile.rankCandidates` → `DiversityEngine`.
- **Autoplay**: `recommendations` → `DiversityEngine`.
- **Home**: feed remoto do YTM ordenado por palavra-chave no título da prateleira
  (`HomeScreen.kt:923-969`), mais mixes locais independentes (`HomePersonalization.kt:241-288`).

**Impacto**: a Home não reflete o que o motor aprendeu, e o rádio não reflete o que a Home
mostrou. O app tem três opiniões sobre o que você gosta.

## H3 — Novidade medida contra o Top 40 (confirmada, com correção de impacto)

`UserTasteProfile.kt:234` usa `insights.topTracks`, cortado em 40 em `:210`. Medido: 96,6 %
das faixas bem ouvidas ficam fora dessa janela.

**Porém**: o experimento mostra que medir novidade contra o histórico inteiro **piora** a
conclusão no gosto estável (89,9 % → 64,9 %) porque a janela curta age como exploração acidental —
embora ajude quando o gosto muda (55,6 % → 37,5 % de skip). A hipótese está certa
sobre o mecanismo e errada sobre a consequência: não é "o motor acha que você não ouviu", é
"o motor alterna entre reexpor e explorar sem saber qual dos dois está fazendo".

**Correção correta**: separar *novidade* (nunca ouvi) de *saturação* (ouvi demais ultimamente)
e tratar as duas com sinais distintos. Ver [14](14-proposed-architecture.md).

## H4 — Artistas conhecidos considerados só em parte (confirmada)

`UserTasteProfile.kt:209` corta `topArtists` em 25. Medido: 25 artistas = 8,4 % dos artistas
ouvidos num histórico de 90 dias. Artista fora do top-25 tem familiaridade 0,0, idêntica à de
um artista nunca ouvido.

## H5 — `WhileSubscribed` + `.value` devolve perfil vazio (confirmada)

`MusicModel.kt:1925-1935`; consumidor único em `ListeningInsightsScreen.kt:58`;
uso em `MusicModel.kt:2014`. Em abertura fria o valor é `compute(emptyList())`.

Efeito medido: skip 23,3 % vs 7,6 %, conclusão 72,9 % vs 89,9 % — ver [16 §E1](16-experiments-and-benchmarks.md#e1--custo-do-perfil-vazio).

**Correção da primeira versão desta análise**: eu havia escrito que, 5 s depois de sair da tela
de estatísticas, o fluxo voltava ao vazio. Está errado. `SharingStarted.WhileSubscribed` controla
quando a fonte está ativa; o `StateFlow` **preserva o último valor**. Depois de visitar a tela, o
defeito muda de forma: o perfil não desaparece, ele **congela** — no período que estiver
selecionado — e não se atualiza mais até alguém voltar a coletar. É pior do que eu havia
descrito em um aspecto (o congelamento não tem prazo) e melhor em outro (não é vazio).

## H6 — O período da tela de estatísticas vaza para as recomendações (confirmada)

`_insightPeriod` entra no `combine` que produz `listeningInsights` (`MusicModel.kt:1926-1934`).
O único setter é `ListeningInsightsScreen.kt:119`. Como o mesmo fluxo alimenta o rádio, escolher
"Semana" na tela de estatísticas passa a filtrar o perfil usado para recomendar.

**Impacto**: um controle de visualização muda o comportamento do motor, sem que nada na
interface diga isso. É o tipo de acoplamento que o usuário nunca descobre sozinho.

## H7 — Pesos estáticos (confirmada)

Todos os pesos são constantes de código: `eventWeight` (`UserTasteProfile.kt:91-97`),
`0,55/0,45` entre curto e longo (`:173`), `discoveryRatioFor` por modo
(`RadioGenerator.kt:74-79`), cooldown 4 (`DiversityEngine.kt:12`), meias-vidas 7 e 180
(`UserTasteProfile.kt:81-82`). Nada é estimado a partir do seu comportamento — nem a meia-vida,
nem a proporção de descoberta, nem o peso do skip.

Consequência medida: quando o gosto muda no meio da sessão, essa rigidez custa caro. Ver H13.

## H8 — Falha de reprodução confundida com rejeição musical (parcialmente confirmada)

O que está protegido:

- Buffering e pausa não acumulam tempo: `playedMs` só cresce enquanto `wasPlaying`
  (`ListeningSessionTracker.kt:88-101`).
- Falha antes de 1 s não gera evento nenhum (`MusicModel.kt:1651` exige `playedMs >= 1 s`).

O que não está:

- Uma falha de resolução de fonte **entre 1 s e 30 s** produz `skippedEarly = true`
  (`ListeningSessionTracker.kt:123`) e peso −0,45, sem nenhuma consulta ao estado de erro — mas
  **apenas se a entrada for encerrada nessa janela**. Se a reprodução se recuperar na mesma
  entrada, não há skip nenhum. A hipótese vale para o caso em que a falha leva ao encerramento,
  que é o caso comum quando a pessoa desiste e pula.
- Interrupção externa (chamada, desconexão de Bluetooth) que termina em skip manual cai na
  mesma regra.
- `PlaybackRecoveryPolicy` e `onAudioResolutionFailed` existem no player e **não** são
  comunicados ao rastreador de sessão.

**Correção**: carregar o motivo do encerramento para dentro do evento (`endedByUser`,
`failed`, `interrupted`) e não pesar skip com falha. Esforço médio, ganho de qualidade de
sinal alto.

## H9 — Seleção manual vs automática não é diferenciada (confirmada)

Ver A6 em [02](02-code-audit.md#a6--o-evento-não-distingue-escolha-manual-de-escolha-do-motor-alto).
`sourceType` descreve a tela, não a autoria da escolha. Não há como saber, no histórico, se
uma reprodução confirma uma recomendação ou é você procurando o que já gosta.

## H10 — Aprendizado errado em sessão privada, troca de conta ou offline (parcialmente)

- **Sessão privada**: correto. `privateSeen` é OR sobre a entrada e nenhum destino é escrito
  (`ListeningSessionTracker.kt:68-71`, `MusicModel.kt:1634-1640`). Hipótese refutada aqui.
- **Troca de conta**: errado. `play_events` não tem `accountScope` (`LocalLibrary.kt:52-64`),
  então o histórico de duas contas se mistura no mesmo perfil.
- **Offline**: o evento é gravado normalmente, o que é desejável; mas ganha
  `sourceType = "local_audio"` quando o áudio veio de fonte local (`MusicModel.kt:1665`),
  misturando "baixado do YTM" com "arquivo meu" na mesma categoria.

## H11 — IDs diferentes para a mesma gravação (parcialmente confirmada)

- **Deduplicação de fila**: correta. `RecordingIdentitySet` usa `canonicalTrackKey`
  (título|artista|versão) e não o id (`DiversityEngine.kt:43-47`, `RecordingVersion.kt:88`).
- **Aprendizado**: quebrado. O perfil agrega por `trackId` (`UserTasteProfile.kt:159-163`), então
  a mesma gravação em dois uploads divide a afinidade e passa pela checagem de novidade duas
  vezes. `repeated` também compara `trackId` (`ListeningSessionTracker.kt:141`), então um
  replay em outro upload não conta como repetição.

**Correção**: usar a chave canônica como chave do perfil, mantendo o `trackId` apenas para
reproduzir. É a mudança de maior alcance por menor esforço depois de A1.

## H12 — Posição e relevância originais do YTM descartadas (confirmada, com nuance importante)

`YouTubeMusic.kt:608-611` devolve a lista sem rank; `UserTasteProfile.kt:251-256` reordena por
escore.

A nuance muda a leitura: `novidade` é binária (0,15 ou 1,0) e `familiaridade` é 0 para todo
artista fora do top-25, então **a maioria dos candidatos empata**; com ordenação estável, a
ordem do YTM sobrevive como desempate e acaba sendo a ordenação efetiva de tudo que é novo.
O problema não é que o rank se perde — é que ele entra **sem escala comum entre seeds** e sem
ser reconhecido como sinal. Ver [08 §6](08-youtube-music-capabilities.md#6-onde-a-ordem-original-do-ytm-se-perde).

## H13 — A extensão automática se afasta da intenção inicial (confirmada)

`Autoplay.kt:16-20` define a semente como a **faixa atual**, e cada recarga usa
`recommendations(seed.third)`. Não há âncora na faixa que abriu a sessão nem no artista
original. É uma cadeia de Markov de primeira ordem, que por construção pode andar
indefinidamente.

Medido: com o gosto mudando no meio da sessão, o ranqueador atual mantém ~56 % de skip depois
da mudança (contra ~0 % antes). O que reduz esse número, na ablação, é a definição de novidade
(para ~37 %) e a combinação dela com o bloqueio de rejeições (para ~21 %) — **não** o perfil de
sessão, que isolado deixa a deriva em ~58 %. Ver
[16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado).

## H14 — Ciclos de retroalimentação (parcialmente confirmada)

O laço existe: a faixa servida pelo motor gera `play_events`, que alimenta o perfil, que
influencia o próximo ranqueamento. E é **assimétrico**: aceitar vale +1,05 (ou +1,45 com
repetição), rejeitar vale −0,45. Uma faixa recomendada dez vezes e aceita cinco sai com saldo
positivo mesmo tendo sido pulada cinco vezes.

O que **não** existe é o pior caso: viés de exposição puro. Não há registro de impressão —
nada é aprendido de uma recomendação que você nem viu. O laço é mediado por audição real.

## H15 — Atualização adaptativa insuficiente (confirmada, e o problema é maior)

Não é insuficiente: **não existe**. `frozenHorizonTailStart` (`DiversityEngine.kt:55-59`) não é
chamado em lugar nenhum. A fila só cresce no fim (`Autoplay.kt:52-55`). Rejeitar cinco
recomendações seguidas não altera a próxima faixa já enfileirada.

O único efeito de uma rejeição é entrar em `sessionEarlySkippedIds`
(`MusicModel.kt:1637-1640`), limitado às 64 últimas e usado para filtrar candidatos futuros.

---

## Limitações adicionais não levantadas nas hipóteses

**L1 — Não há registro de impressão.** O motor nunca sabe o que mostrou e não foi escolhido.
Isso impede calcular taxa de aceitação, e portanto impede qualquer bandit honesto.

**L2 — `sessionEarlySkippedIds` não expira.** Limitado a 64 entradas dentro da sessão
(`MusicModel.kt:1638-1640`), mas uma faixa rejeitada de manhã continua bloqueada à noite, e o
único reset é o processo morrer.

**L3 — Bloqueio de artista existe, mas é invisível no motor.** `excludedArtistKeys`
(`MusicModel.kt:1493-1507`) filtra candidatos no rádio e no autoplay, mas não é consultado por
`UserTasteProfile.compute` — o artista bloqueado continua somando afinidade no perfil.

**L4 — O perfil é recalculado inteiro a cada emissão.** `combine(...)` roda
`UserTasteProfile.compute` sobre até 10 000 eventos a cada mudança de `play_events` ou de
período (`MusicModel.kt:1926-1934`). É O(n) com n até 10 000, em thread de Flow. Cabe no
orçamento hoje, mas é o tipo de custo que cresce sem aviso.

**L5 — O mix mensal vive em SharedPreferences.** `MonthlyPlayStats` guarda no máximo 120
faixas por mês (`HomePersonalization.kt:215`), serializa um JSON a cada reprodução (`:211-223`)
e não é consultável por período. É um segundo sistema de contagem, paralelo ao Room, com
semântica própria.

**L6 — A Home não deduplica contra o motor.** A mesma faixa pode aparecer numa prateleira do
YTM, no "Voltar a ouvir" e numa estação, sem nenhuma coordenação entre as seções.
