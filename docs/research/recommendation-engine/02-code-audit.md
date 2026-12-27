# Auditoria de código da personalização

Método: leitura direta do código no commit `7aa5657` (branch `feat/curtidas-offline`), com
verificação cruzada na suíte de testes unitários (192 arquivos em `app/src/test`). Tudo aqui é
**análise estática**; nada foi executado no aparelho. Onde a conclusão depende de execução, o
texto diz isso e aponta o protocolo em [16-experiments-and-benchmarks.md](16-experiments-and-benchmarks.md).

## 1. Inventário de componentes

| arquivo | responsabilidade | consumidores | estado |
|---|---|---|---|
| `UserTasteProfile.kt` | perfil (decaimento duplo) e ranqueamento candidato | `RadioGenerator` | usado por 1 de 5 superfícies |
| `RadioGenerator.kt` | fan-out de seeds + interleave | `MusicModel.startSmartRadio` | único caminho com perfil |
| `DiversityEngine.kt` | identidade de gravação, cooldown, variantes ruins | Radio, Autoplay | `frozenHorizonTailStart` morto |
| `Autoplay.kt` | recarga no fim da fila | `WavePlaybackRuntime` | sem perfil |
| `RecordingVersion.kt` | qualificadores de versão na chave de gravação | `DiversityEngine`, `RecordingIdentitySet` | vivo |
| `TrackMatchingEngine.kt` | casar referência externa com gravação do YTM | importação Spotify, IA, imports | vivo; fora do histórico |
| `ListenAgain.kt` | "voltar a ouvir" da Home | `MainActivity` | vivo |
| `HomePersonalization.kt` | mixes locais, cache de feed, capas | Home | vivo |
| `AiDiscovery.kt` | fan-out de consultas de descoberta | descoberta por IA | vivo, dependente de chave |
| `ListeningSessionTracker.kt` | medição de tempo tocando | `MusicModel` | bem construído |
| `YouTubeMusic.kt` | catálogo e recomendações remotas | todos | ponto único de rede |

## 2. Achados, por gravidade

### A1 — O perfil pode chegar vazio justamente em quem mais precisa dele (crítico)

`MusicModel.kt:1925-1935` declara `listeningInsights` com
`SharingStarted.WhileSubscribed(5_000)` e valor inicial `UserTasteProfile.compute(emptyList())`.
O único coletor em todo o app é `ListeningInsightsScreen.kt:58`. `startSmartRadio`
(`MusicModel.kt:2003-2035`) lê `listeningInsights.value` no caminho normal.

Consequência: em abertura fria, ou mais de 5 s depois de sair da tela de estatísticas,
`.value` é o snapshot vazio. O rádio então ranqueia com `topArtists = []` e `topTracks = []`:
toda familiaridade vira 0 e toda faixa é "novidade". O ranqueamento degenera para a ordem do
interleave, filtrada por `DiversityEngine`.

Medido no experimento controlado: taxa de skip 23,3 % contra 7,6 % com o perfil real
(3× pior); conclusão 72,9 % contra 89,9 %. Ver [16](16-experiments-and-benchmarks.md#e1--custo-do-perfil-vazio).

### A2 — Quatro ranqueadores onde deveria haver um (alto)

Ver a tabela em [01 §3](01-current-architecture.md#3-cinco-implementações-de-recomendação-quatro-cérebros-diferentes).
O mesmo usuário recebe quatro políticas incompatíveis:

- Smart Radio aplica gosto e cooldown;
- Autoplay aplica cooldown e ignora o gosto;
- "Tocar similar" não aplica nem um nem outro (`NowPlaying.kt:1870-1878`);
- Home não aplica nada e nem ordena.

O sintoma observável para quem usa: a música que o autoplay escolhe parece não ter relação
com o que o rádio escolheria no mesmo momento.

### A3 — `frozenHorizonTailStart` é código morto; não existe fila adaptativa (alto)

`DiversityEngine.kt:55-59` define a função e `:13` a constante; nenhum outro arquivo as
referencia (verificado por grep em `app/src/main`). Ela descreve exatamente o comportamento
que o comentário promete ("adaptive queue updates never mutate the next two tracks") e que o
app não implementa. A única mutação automática de fila é `enqueue` no fim, em `Autoplay.kt:52-55`.

Consequência: rejeitar recomendações não altera nada da fila já montada. O sistema só aprende
para a *próxima* recarga, e apenas se o perfil estiver populado (ver A1).

### A4 — A novidade é medida contra 40 faixas, não contra o histórico (alto)

`UserTasteProfile.kt:234`: `playedTrackIds` vem de `insights.topTracks`, que é
`topTracks.take(40)` (`:210`). Uma faixa que você ouviu 30 vezes no mês passado e que saiu do
top-40 volta a ser tratada como novidade (peso 1,0 em vez de 0,15).

Medido no histórico sintético: 96,6 % das faixas bem ouvidas (conclusão ≥ 50 %) ficam fora do
top-40 (1.138 de 1.178). Ou seja, na prática a checagem de novidade quase nunca reconhece o
que você já ouviu.

**Mas o efeito no resultado é menor do que parece**: o experimento mostra que medir novidade
contra o histórico inteiro *piora* a conclusão no gosto estável (89,9 % → 64,9 %), porque a janela
curta funciona como mecanismo acidental de exploração — embora essa mesma mudança ajude quando o
gosto muda. Ver [16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado).
O bug é real; a correção ingênua é errada.

### A5 — A familiaridade só enxerga 25 artistas (alto)

`UserTasteProfile.kt:209` corta `topArtists` em 25; `rankCandidates` (`:232`) monta
`artistScore` só com esses. No histórico sintético, 25 artistas são 8,4 % dos artistas ouvidos.
Todo artista fora do top-25 tem familiaridade 0 — indistinguível de artista nunca ouvido.

Para quem ouve 200 artistas num trimestre, isso significa que dois terços do seu gosto não
consegue influenciar a ordenação.

### A6 — O evento não distingue escolha manual de escolha do motor (alto)

`PlayEventRow` não tem campo de origem da seleção; `sourceType` (`MusicModel.kt:1605-1614`)
classifica pela **rota da tela**, não por quem escolheu a faixa. Uma faixa que o autoplay
enfileirou e você aceitou é gravada como `AUTOPLAY` ou `HOME` conforme a tela; uma faixa que
você escolheu na mão dentro de uma rádio é gravada como `RADIO`.

Sem isso, o motor não consegue separar "esta recomendação funcionou" de "esta música é boa".
É a limitação que mais limita qualquer aprendizado futuro.

### A7 — O histórico não é isolado por conta (médio-alto)

`play_events` e `track_feedback` não têm `accountScope` (`LocalLibrary.kt:52-72`), enquanto as
tabelas de sincronização têm (`SyncStore.kt`). Trocar de conta no YouTube Music mantém o
histórico local — de propósito ou não, o perfil de duas pessoas diferentes vira um só.

### A8 — A ordem original da fonte não é usada como sinal — mas decide na prática (médio)

`recommendations()` devolve a lista já deduplicada, sem rank (`YouTubeMusic.kt:608-611`).
`rankCandidates` reordena por `familiaridade/novidade` (`UserTasteProfile.kt:251-256`).

O efeito real é mais sutil do que "a ordem foi descartada". Como `novidade` é binária (0,15 ou
1,0, `:254`) e `familiaridade` é 0 para todo artista fora do top-25, **a maioria dos candidatos
empata**; `sortedByDescending` é estável em Kotlin, então a ordem do YTM sobrevive como
desempate e acaba sendo, de fato, a ordenação de tudo que é novo para você.

Ou seja: o Wave tem uma **ordenação herdada**, não um ranking. O rank do YouTube — resultado de
um modelo que o app nunca vai treinar no aparelho — entra de gaiato e sem escala entre seeds
(ver [08 §6](08-youtube-music-capabilities.md#6-onde-a-ordem-original-do-ytm-se-perde)).

### A9 — `hourBucket` é gravado e nunca lido como foi gravado (baixo)

`MusicModel.kt:1664` grava o bucket de 3 h. `compute` **recalcula** o bucket a partir de
`startedAtMs` (`UserTasteProfile.kt:139-141`) justamente porque a coluna tem legado de 6 h. A
coluna é morta na leitura; só ocupa espaço.

### A1.1 — Toda afinidade de artista com acento é descartada (crítico)

`play_events.artistKey` é gravado como `trim().lowercase()` (`MusicModel.kt:1652-1653`, e o mesmo
em `:1590`). `UserTasteProfile.rankCandidates` consulta a afinidade com
`DiversityEngine.primaryArtistKey(track)` (`UserTasteProfile.kt:252`), que faz NFD, remove
diacríticos e colapsa pontuação (`DiversityEngine.kt:26-39`).

As duas chaves nunca são iguais quando o nome tem acento:

| artista | gravado em `play_events` | consultado no ranqueamento | casa? |
|---|---|---|---|
| Zé Ramalho | `zé ramalho` | `ze ramalho` | **não** |
| Cássia Eller | `cássia eller` | `cassia eller` | **não** |
| Djavan | `djavan` | `djavan` | sim |
| Anitta | `anitta` | `anitta` | sim |

Consequência: para todo artista acentuado, `familiaridade = 0`, exatamente como se você nunca
tivesse ouvido. Num app cujo público principal é brasileiro, isso é a maior parte do catálogo.

É a correção de maior impacto por linha alterada de toda a auditoria: duas chamadas de função em
`MusicModel.kt`, sem migração, sem dependência nova.

**Precisão sobre o alcance** (o resto do motor não tem o mesmo defeito, e vale não exagerar):

| uso da chave | comparação | tem o defeito? |
|---|---|---|
| afinidade do artista no perfil | gravado cru × consultado sem acento | **sim** |
| cooldown de artista | `primaryArtistKey` dos dois lados (`DiversityEngine.kt:79-92`) | não |
| bloqueio de artista no rádio | cru × cru (`RadioGenerator.kt:51`) | não |
| bloqueio de artista no autoplay | cru × sem acento (`DiversityEngine.selectBatch`) | **sim** |

Ou seja: o bloqueio funciona no rádio e falha no autoplay, para o mesmo artista. E corrigir
apenas a gravação deixaria o histórico antigo fragmentado — a correção precisa incluir
normalização na leitura ou migração das linhas existentes. `artistExclusionKey` é
`trim().lowercase()` (`MusicModel.kt:1498`) e as exclusões já persistidas em preferências seguem a
mesma forma.

### A10 — Duas normalizações de artista diferentes (crítico — ver A1.1)

`PlayEventRow.artistKey` é `trim().lowercase()` (`MusicModel.kt:1652-1653`), enquanto
`DiversityEngine.primaryArtistKey` faz NFD + remoção de diacrítico + colapso de pontuação +
corte de créditos (`DiversityEngine.kt:26-39`). A chave do histórico e a chave do cooldown não
são a mesma string: "Anitta" e "ANITTA" colidem no evento mas não necessariamente na
comparação com a saída de `primaryArtistKey`, e "Djavan feat. X" vira duas chaves distintas
nas duas rotas.

Efeito prático: parte do cooldown de artista e parte do `excludedArtistKeys`
(`MusicModel.kt:1493-1507`) simplesmente não casa com o que está gravado.

### A11 — `repeated` só olha uma faixa atrás (baixo)

`ListeningSessionTracker.kt:141`: `repeated = lastEndedTrackId == track.id`. Um replay que
passa por outra faixa no meio não conta. O peso 1,45 do perfil depende desse campo.

### A12 — O modo "descoberta por gravação" só existe em build privado (baixo, intencional)

`RadioGenerator.kt:69-70`: `confirmedRecordingNovelty` exige
`BuildConfig.RC_PRIVATE || (DEBUG && QA_AUDIT)`. É um experimento que nunca roda no app
publicado. Não é bug; é funcionalidade que existe pela metade e precisa de decisão.

### A13 — Testes cobrem funções puras, não o caminho integrado (médio)

`UserTasteProfileTest` cobre decaimento, esquecidos, descoberta e streak. `SmartRadioTest`
cobre razões por modo, filtro de seeds e artistas excluídos. **Não existe** teste que exercite
`startSmartRadio` com `listeningInsights` vazio — exatamente A1. A suíte testa as peças e não
a montagem, e o defeito está na montagem.

## 3. O que está bem feito e não deve ser refeito

Vale registrar, porque a tentação de reescrever tudo é o maior risco desta investigação:

- **`ListeningSessionTracker`** é sólido: mede tempo monotônico tocando, então seek não infla
  conclusão; pausa e buffering não acumulam; a marca de sessão privada é OR sobre a entrada
  inteira e não pode ser desfeita (`ListeningSessionTracker.kt:68-71`, `:124`).
- **A marcação de privacidade é conservadora de propósito**: nenhum destino é escrito para
  entrada que viu sessão privada (`MusicModel.kt:1634-1640`).
- **`DiversityEngine.selectBatch`** resolve bem o problema de "o mesmo artista três vezes
  seguidas" sem custo de memória, e a identidade por gravação já evita recomendar outro
  upload da mesma faixa.
- **O autoplay revalida a semente antes de aplicar** a resposta (`Autoplay.kt:36-38`, `:50-52`),
  evitando estender uma fila que já mudou.
- **A Home usa cache de disco por escopo de conta** e não mistura contas no cache
  (`HomePersonalization.kt:296-303`).

## 4. Divergências internas que precisam de decisão explícita

| pergunta | estado hoje | decisão necessária |
|---|---|---|
| unificar superfícies? | 4 políticas | sim — ver [14](14-proposed-architecture.md) |
| fila adaptativa? | inexistente | decidir se entra no escopo ou se morre o código morto |
| novidade | top-40 | decidir entre corrigir, remover ou substituir por saturação |
| identidade de artista | 2 normalizações | unificar antes de qualquer aprendizado novo |
| escopo por conta | ausente no histórico | decidir se o histórico é do aparelho ou da conta |
