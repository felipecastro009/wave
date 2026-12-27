# Benchmark: inteligência de recomendação nos clientes concorrentes

Verificação feita em **2026-12-27** pela API do GitHub (`/repos/{owner}/{repo}` e
`/repos/{owner}/{repo}/git/trees/HEAD?recursive=1`), mais leitura de código-fonte em
`raw.githubusercontent.com`. Não usei README nem captura de tela como prova de funcionalidade: toda
afirmação sobre comportamento vem de arquivo citado com URL.

Este documento responde a uma pergunta só: **quanto dos concorrentes é motor próprio e quanto é
repasse do `next` do InnerTube?** A resposta curta, que o resto do documento sustenta linha a linha:
quase tudo é repasse. O único projeto que construiu um motor de gosto local de verdade é o
Echo-Music (3.472★ — menos da metade do Metrolist, que não tem motor nenhum). Ele é melhor do que a
posição dele no ranking sugere, e o Wave ganha dele em modelagem de evento, decaimento e diversidade,
mas perde em quatro mecanismos concretos que a seção 6 lista.

Advertência metodológica: uma primeira passagem deste documento afirmou que o Echo não modelava skip.
A leitura do `LocalTasteEngine.kt` desmentiu. Onde há correção, ela está marcada no texto — e o
episódio é o resumo do que este benchmark ensina: **nome de repositório, contagem de estrelas e
descrição de README não são evidência de nada**. Só o arquivo é.

---

## 1. Correção do elenco de candidatos

Vários nomes do prompt não batem com o repositório real. Antes de comparar qualquer coisa:

| Nome no prompt | Situação em 2026-12-27 | Endpoint correto |
|---|---|---|
| OuterTune | existe, ativo | `OuterTune/OuterTune` |
| InnerTune | `InnerTune/InnerTune` **não existe**; o original é `z-huang/InnerTune` | `z-huang/InnerTune` |
| Metrolist | `mostafaalagamy/Metrolist` **redireciona** (301) para a organização | `MetrolistGroup/Metrolist` |
| SimpMusic | existe, ativo | `maxrave-dev/SimpMusic` |
| RiMusic | `fast4x/RiMusic` existe mas está **arquivado**, e o repo é marcado `fork: true` | — |
| ViMusic | `vijaykumar9639/ViMusic` **não existe**. O original de vijaykumar não está sob esse caminho | — |
| Harmony Music por zenqiu | `zenqiu/Harmony-Music` **não existe** | — |
| Harmony Music | existe, mas é o de `anandnet`, e é Flutter/Kotlin Multiplatform, não Android nativo | `anandnet/Harmony-Music` |
| "Bitchord" | o projeto se chama **BitChord** | `TeamBitChord/BitChord` |
| Barr Music | `hanzeroe-lang/Barr-Music` existe com 22 estrelas e **é um fork do BitChord**: mesmo package `com.music.bitchord` em `app/src/main/java/com/music/bitchord/playback/Autoplay.kt` | — |
| Musify | nenhum `Musify` relevante encontrado; os homônimos têm 1 a 3 estrelas | — |

Dois candidatos vivos que o prompt não listou e que são os mais interessantes para esta análise:

- **Echo-Music** (`EchoMusicApp/Echo-Music`, GPL-3.0, 3.472 estrelas, push 2026-12-26) — tem
  `RecommendationEngine`, `LocalTasteEngine`, `SongPlayStatsDao`, `RecommendationExclusionDao` e
  integração com a API de gosto do Last.fm.
- **LastWave-Native** (`Clash-Projects/LastWave-Native`, GPL-3.0, 8.089 estrelas, push 2026-12-27) —
  tem `RelatedGraphRepository`, `RecommendationRepository` e usa a Web API do Spotify como fonte
  opcional de recomendação.

Provável motivo de tanta confusão: **quase todos os projetos Android da lista derivam do InnerTune**,
e a maioria é fork literal da árvore do app. OuterTune, Metrolist, vivi-music e AuraMusic mantêm
`models/SimilarRecommendation.kt`, `db/entities/RelatedSongMap.kt` e `playback/queues/` com
praticamente os mesmos caminhos de arquivo. Echo-Music é o caso intermediário: manteve o módulo
`innertube/` (mesmo pacote `com.music.innertube`) mas reescreveu a camada de app (pacote
`echo.music.iad1tya`). LastWave-Native e SimpMusic têm estrutura própria.

A "diversidade" do ecossistema é muito menor do que o número de repositórios sugere, e isso importa
para o benchmark: eles repetem os mesmos acertos e os mesmos buracos. Contar licenças e estrelas de
cinco forks do mesmo projeto e classificar como "cinco projetos independentes concordam" é inflar
evidência — a concordância é ascendência comum, não validação.

---

## 2. Matriz de comparação

Todas as licenças abaixo foram lidas de `license.spdx_id` na API do GitHub, não do README.
"Atividade" é `pushed_at`. Estrelas são `stargazers_count`.

| Projeto | Licença | Atividade | Fonte de recomendação | Ranking local | Histórico local | Uso offline | Sinais usados | O que o Wave não tem hoje |
|---|---|---|---|---|---|---|---|---|
| **z-huang/InnerTune** | GPL-3.0 | 2025-11-13 · 6.172★ | `YouTube.next(endpoint, continuation)` puro; `wAEB` para rádio de álbum local | não | só `SearchHistory` (texto de busca) | não | nenhum sinal do usuário | nada de relevante — o Wave já vai além |
| **OuterTune/OuterTune** | GPL-3.0 | 2026-10-12 · 5.497★ | idem InnerTune + `SimilarRecommendation` montado a partir do `next` | **nenhum** — `AutoPlaylistViewModel` só ordena curtidas e downloads | `HistoryViewModel` sobre tabela de eventos local | parcial | nenhum | — |
| **MetrolistGroup/Metrolist** | GPL-3.0 | 2026-12-27 · 16.765★ | `YouTube.next` + `RadioQueueBootstrap` + `RadioRecommendationHistory` | `varyRadioRecommendations` (embaralhamento, sem score) | `PlayHistoryRepository` | não | memória de "já recomendei nesta estação" | deduplicação de recomendação **por sessão de rádio**, com memória de 500 ids |
| **maxrave-dev/SimpMusic** | GPL-3.0 | 2026-12-26 · 15.236★ | radio builder do próprio YTM: N `seedTokens` (`RDATv…`, `RDATG…E`) + chips → um id de rádio | não | `RecognitionHistory`, RSS; Replay Mix local (semana/mês) alimenta a grade | não | escuta local como semente, filtros explícitos, gêneros | semente de rádio escolhida pela escuta local, com multi-seed numa chamada só |
| **EchoMusicApp/Echo-Music** | GPL-3.0 | 2026-12-26 · 3.472★ | `RecommendationEngine` = sementes locais por `SongPlayStats` + `next` por seed + Last.fm similar | **sim**: `scoreStats` + bônus somáveis | `SongPlayStatsDao` (agregado, 30 dias) | parcial | play count, curtidas, gênero, hora do dia, similaridade Last.fm, exclusões | exclusão explícita de faixa; bônus de sinal externo |
| **Clash-Projects/LastWave-Native** | GPL-3.0 | 2026-12-27 · 8.089★ | Spotify Web API quando conectado; senão `innerTube.fetchRadio` | `RelatedGraphRepository` com grafo de relacionados | `ListeningHistoryEntity` | não | gosto do Spotify (conta), grafo de relacionados cacheado | fonte de sinal plugável com fallback |
| **vivizzz007/vivi-music** | GPL-3.0 | 2026-12-27 · 4.495★ | `YouTubeAlbumRadio` / `LocalAlbumRadio` do InnerTune, sem alteração | não | `DetailedListeningHistoryScreen` | não | nenhum | nada |
| **TeamAuraMusic/AuraMusic** | GPL-3.0 | 2026-12-24 · 149★ | idem InnerTune + `TvRecommendationHelper` para Android TV | não | `HistoryViewModel` | não | nenhum | recomendação para tela de TV |
| **TeamBitChord/BitChord** | GPL-3.0 | 2026-12-26 · 9.299★ | `playback/Autoplay.kt` sobre `next` | não | `QueueHistory` (ordem da fila, não gosto) | não | nenhum | testes de autoplay e de fila notavelmente completos |
| **anandnet/Harmony-Music** | GPL-3.0 | 2025-12-08 · 3.084★ | **não verificado** (stack Flutter/KMP, incompatível com o Wave) | não verificado | não verificado | não verificado | não verificado | — |
| **fast4x/RiMusic** | GPL-3.0 | 2025-07-30 · 3.887★ **arquivado** | não analisado (morto) | — | — | — | — | — |
| **hanzeroe-lang/Barr-Music** | GPL-3.0 | 2026-12-27 · 22★ | fork do BitChord | — | — | — | — | — |

**Rastreabilidade dos dados da matriz.** Cada linha foi conferida em
`https://api.github.com/repos/<owner>/<repo>` em 2026-12-27, com os campos `license.spdx_id`,
`pushed_at`, `stargazers_count` e `archived`. Os repositórios na ordem da tabela:

```
z-huang/InnerTune · OuterTune/OuterTune · MetrolistGroup/Metrolist · maxrave-dev/SimpMusic
EchoMusicApp/Echo-Music · Clash-Projects/LastWave-Native · vivizzz007/vivi-music
TeamAuraMusic/AuraMusic · TeamBitChord/BitChord · anandnet/Harmony-Music
fast4x/RiMusic · hanzeroe-lang/Barr-Music
```

Reproduza com:
`curl -s https://api.github.com/repos/OWNER/REPO | python3 -c "import sys,json; d=json.load(sys.stdin); print(d['license']['spdx_id'], d['pushed_at'], d['stargazers_count'], d['archived'])"`

Atenção: a API do GitHub sem autenticação limita a 60 requisições por hora e por IP. Esta sessão
atingiu o limite na verificação do Harmony Music, que ficou sem análise de código por isso.

Notas de honestidade da tabela:

- **Não verificado**: Harmony Music. A árvore do repositório não pôde ser lida porque a API do GitHub
  atingiu o limite de requisições não autenticadas durante esta verificação. O projeto é Flutter/KMP
  e está sem push desde 2025-12-08, então a lacuna não afeta nenhuma conclusão.
- **OuterTune**: a primeira versão desta tabela dizia que o `AutoPlaylistViewModel` tinha "heurística
  de similaridade local". Não tem. O arquivo é só um `flatMapLatest` que ordena curtidas e downloads
  por `SongSortType`/`SongSortDescendingKey`. Corrigido.
- As colunas "Ranking local" e "Sinais usados" só afirmam o que está no arquivo citado na seção 3.
- **RiMusic**: 3.887 estrelas e arquivado em 2025-07-30. Um fork com 3,9 mil estrelas morto é uma
  armadilha de pesquisa — muita documentação de terceiros ainda o recomenda como referência.

---

## 3. O que o código realmente faz

### 3.1 InnerTune: o ancestral, e ele é só um repassador

`z-huang/InnerTune`, branch `dev`,
[`app/src/main/java/com/zionhuang/music/playback/queues/YouTubeQueue.kt`](https://github.com/z-huang/InnerTune/blob/dev/app/src/main/java/com/zionhuang/music/playback/queues/YouTubeQueue.kt):

```kotlin
private var continuation: String? = null
override suspend fun getInitialStatus(): Queue.Status {
    val nextResult = withContext(IO) { YouTube.next(endpoint, continuation).getOrThrow() }
```

Toda a "inteligência" da fila é: chamar `next`, guardar o `continuation`, chamar `next` de novo. Não
existe score, não existe preferência, não existe memória. O usuário escolhe uma semente e o servidor
decide o resto.

O rádio de álbum local é o truque mais copiado do ecossistema. Mesmo arquivo de InnerTune,
[`LocalAlbumRadio.kt`](https://github.com/z-huang/InnerTune/blob/dev/app/src/main/java/com/zionhuang/music/playback/queues/LocalAlbumRadio.kt):

```kotlin
private val endpoint: WatchEndpoint
    get() = WatchEndpoint(playlistId = playlistId, params = "wAEB")
```

Ou seja: pega o `playlistId` do álbum no YTM e injeta `params = "wAEB"`, que é o parâmetro que
converte "tocar este álbum" em "tocar rádio deste álbum". Isso resolve um problema real — o usuário
tem os arquivos locais e quer rádio a partir deles — sem baixar um único byte de modelo. **O Wave
não precisa disso**: ele já tem `RadioGenerator` com fan-out de seeds, que é estritamente mais
sofisticado.

**Conclusão sobre InnerTune**: nada a copiar. É a linha de base, não a referência.

### 3.2 Metrolist: a única ideia de fila que o Wave não tem

`MetrolistGroup/Metrolist` é o maior projeto do ecossistema (16.765★) e o que mais investiu em
comportamento de rádio — mas investiu em **estabilidade de sessão**, não em gosto.

[`shared/src/commonMain/kotlin/com/metrolist/shared/model/RadioRecommendationHistory.kt`](https://github.com/MetrolistGroup/Metrolist/blob/main/shared/src/commonMain/kotlin/com/metrolist/shared/model/RadioRecommendationHistory.kt):

```kotlin
private val recentIds = MutableStateFlow<List<String>>(emptyList())

fun remember(songs: List<SongItem>) {
    val ids = songs.map(SongItem::id).filter(String::isNotBlank).distinct()
    recentIds.update { previous -> (previous.filterNot { it in ids } + ids).takeLast(500) }
}
```

A memória é de **500 ids de faixas já recomendadas**, e a seleção rejeita páginas inteiras até achar
uma que traga algo fora dessa memória:

```kotlin
val eligible = filter(page.songs).filter { it.id.isNotBlank() }.distinctBy(SongItem::id)
val fresh = eligible.filterNot { it.id in previous }
```

Dois detalhes de engenharia que merecem atenção:

1. **`seenContinuations`** — um `MutableSet` de tokens já consumidos. É um guarda contra loop de
   paginação: se o servidor devolver o mesmo `continuation`, o laço morre em vez de girar 10 vezes
   em cima da mesma página. O Wave depende de timeout de 6,5 s; um guarda de token é mais barato e
   mais determinístico.
2. **`repeatedPages`** — depois de 3 páginas sem nada novo, aceita o que tem em vez de insistir. É
   uma política de degradação explícita.

O arquivo irmão
[`androidApp/.../playback/RadioQueueBootstrap.kt`](https://github.com/MetrolistGroup/Metrolist/blob/main/androidApp/src/main/kotlin/com/metrolist/android/playback/RadioQueueBootstrap.kt)
faz o mesmo tipo de guarda com `repeat(10)` e `nextContinuation(page)?.takeIf(seenContinuations::add)`.

**Isto é copiável como ideia e o Wave não tem equivalente.** `DiversityEngine` deduplica *dentro* de
um lote; não há memória de "o que já foi recomendado nesta estação ao longo do tempo". Para uma rádio
que roda 4 horas, isso é a diferença entre variedade aparente e variedade real.

### 3.3 Echo-Music: o único motor de gosto local do ecossistema

A primeira versão deste documento dizia que o Echo não modelava skip. **Estava errado**, e a
correção importa porque muda o veredito sobre ele. Ele modela, e modela bem.

`EchoMusicApp/Echo-Music`,
[`app/src/main/kotlin/com/music/echo/generate/LocalTasteEngine.kt`](https://github.com/EchoMusicApp/Echo-Music/blob/main/app/src/main/kotlin/com/music/echo/generate/LocalTasteEngine.kt):

```kotlin
internal const val PLAY_WEIGHT = 2.0f
internal const val SKIP_PENALTY = 3.0f
internal const val LIKED_BONUS = 5.0f
internal const val RECENCY_BONUS = 1.5f
internal const val TIME_OF_DAY_BONUS = 1.3f

internal fun scoreStats(stats: SongPlayStatsEntity, likedKeys: Set<String>, timeOfDay: String): Float {
  val playMinutes = (stats.totalPlayTimeMs.coerceAtLeast(0L) / 60_000.0)
  val normalizedPlayTime = kotlin.math.ln(1.0 + playMinutes).toFloat()
  var score = normalizedPlayTime * PLAY_WEIGHT
  score -= stats.skipCount.toFloat() * SKIP_PENALTY
  if (isLiked) score += LIKED_BONUS
  if (isRecent) score += RECENCY_BONUS
  ...
  score *= hourBonus
  return score.coerceAtLeast(0f)
}

internal fun applyCandidateFilter(stats: SongPlayStatsEntity): Boolean =
  stats.skipCount < 2 || stats.totalPlayTimeMs > 45_000L
```

Quatro decisões de design que valem registro:

1. **`ln(1 + minutos)` em vez de contagem de plays.** Compressão logarítmica do tempo tocado. Uma
   faixa ouvida 200 vezes não vale 100× uma ouvida 2 vezes. O Wave consegue o mesmo efeito por outro
   caminho — decaimento exponencial com meia-vida de 7 d/180 d — mas a compressão logarítmica é mais
   barata de calcular e funciona sem relógio de parede confiável. As duas juntas divergem rápido;
   escolher uma é decisão de produto, não de código.
2. **`skipCount × 3,0` subtraído, e não proporção.** Skip é penalizado de forma absoluta, não
   relativa à quantidade de escuta. É mais simples que a regra do Wave (`skippedEarly` = tocado entre
   1 s e 30 s e menos de 50% — `ListeningSessionTracker`) e mais grosseira: o Wave distingue "pulei
   em 2 s" de "ouvi 45% e desisti", o Echo trata os dois igual.
3. **`applyCandidateFilter` como pré-filtro, não peso**: 2 skips elimina a faixa das sementes, a menos
   que tenha mais de 45 s acumulados. Isso é **exclusão automática por comportamento** — um mecanismo
   que o Wave não tem e que é diferente da exclusão explícita pelo usuário.
4. **`coerceAtLeast(0f)`** ao final: score nunca fica negativo. Impede que uma faixa muito pulada
   "conte negativamente" contra si e vire um buraco no ranking.

O `RecommendationEngine` (subclasse) mantém o mesmo `scoreStats` e acrescenta bônus externos somáveis:

```kotlin
const val SIMILAR_TRACK_BONUS = 2.0f
const val SIMILAR_ARTIST_BONUS = 1.0f
const val TAG_MATCH_BONUS = 1.5f
const val GENRE_MATCH_BONUS = 1.0f

fun scoreCandidateWithExternals(
  baseScore: Float, isSimilarTrack: Boolean = false, ...
): Float {
  var score = baseScore
  if (isSimilarTrack) score += SIMILAR_TRACK_BONUS
  ...
```

O pipeline é: sementes locais por `SongPlayStatsDao.mostPlayedSince(30 dias, limit=100)` (com
fallback para `recentlyPlayed(limit=20)`) → ordena por `scoreStats(stats, likedKeys, timeOfDay)` →
pega as melhores sementes → expande com `next` por seed **e**, no `RecommendationEngine`, em paralelo
com o Last.fm (`getSimilarTracks`, `getSimilarArtists`) → resolve os resultados do Last.fm no YTM via
`YouTube.search(..., FILTER_SONG)` → pontua com bônus somáveis.

Atenção a uma diferença entre as duas classes, que é fácil confundir: o `RecommendationEngine` usa
`eligibleSeeds.take(3)` como sementes para o Last.fm, enquanto o `LocalTasteEngine` usa
`seedVideoIds(...).take(5)` para o fan-out de `next`. São dois números diferentes com propósitos
diferentes (Last.fm é caro por chamada; `next` é barato), e nenhum dos dois é o limite do Wave.

O segundo truque dele está na expansão de sementes. Para cada uma das até 5 sementes consultadas ele
usa **dois** endpoints, não um:

```kotlin
val nextResult = runCatching { YouTube.next(WatchEndpoint(videoId = videoId)).getOrNull() }.getOrNull()
nextResult?.items?.filterIsInstance<SongItem>()?.let { candidateSongs.addAll(it) }
nextResult?.relatedEndpoint?.let { endpoint ->
  runCatching { YouTube.related(endpoint).getOrNull()?.songs }.getOrNull()
    ?.let { candidateSongs.addAll(it) }
}
```

A fila do `next` **e** a aba de relacionados da mesma seed, unidas. É um pool maior com um request
extra por seed, e as duas listas têm distribuições diferentes: `next` é a rádio (contínua, parecida),
`related` é a aba "Relacionados" (mais cross-sell, mais salto de artista). Misturar as duas é uma
decisão de diversidade sem precisar de `discoveryRatio` computado.

O resultado é materializado como playlist fixa, não gerado a cada play:
`persistPlaylist("local_taste_daily_mix", "My Taste Mix", finalSongs)`. Com fallback: se a expansão
render menos de 5 faixas, completa com as próprias sementes locais. Note que a playlist é regerada por
inteiro (`clearPlaylist` + `insert` dentro de uma transação), o que é o "daily mix" materializado.

O que ele tem que o Wave não tem:

- **`RecommendationExclusionDao`** — o usuário marca "nunca me recomende esta faixa", e a exclusão
  persiste entre sessões e é consultada no começo de tudo, inclusive para envenenar `seenKeys` e
  impedir que a faixa volte pela expansão. O Wave não tem botão de "não quero isso" na recomendação.
- **Exclusão automática por comportamento** (`applyCandidateFilter`) — a faixa que o usuário pula
  muito sai das sementes sozinha. O Wave pune o skip em −0,45, mas punir não é o mesmo que remover:
  uma faixa com afinidade alta por outros motivos continua podendo ser sorteada.
- **Compressão logarítmica do tempo tocado**, que é robusta sem depender de decaimento temporal.
- **Sinal externo dentro do caminho de recomendação** — Last.fm similar tracks/artists, resolvidos no
  YTM por busca com filtro de música.

O que o Wave tem que ele não tem:

- **Evento cru em vez de agregado.** `PlayEventRow` guarda 11 colunas por reprodução; o Echo guarda
  uma linha por `trackKey` com contadores. O Echo não consegue responder "quantas vezes pulei esta
  faixa nas últimas duas semanas" nem "ouço isto mais de manhã ou à noite" com granularidade — o
  agregado já perdeu a informação.
- **Decaimento temporal.** A janela do Echo é fixa de 30 dias e o `scoreStats` não conhece meia-vida.
  Um usuário que mudou de gênero há 6 meses continua com o perfil antigo, e a `RECENCY_BONUS` de 7
  dias só afeta a *ordem das sementes*, não o esquecimento.
- **`DiversityEngine`**: identidade de gravação, cooldown de artista 4, filtro de karaoke/slowed/
  nightcore. O Echo deduplica só por `trackKey` (título + artista normalizados). Ele não sabe que a
  versão "sped up" é a mesma gravação — e `trackKey` como chave de agregado significa que sped-up e
  original somam para a mesma linha, o que é acerto acidental para uns casos e erro para outros.
- **`sourceType`/`hourBucket` por evento**, que dão ao Wave contexto que o Echo não tem.

**Diagnóstico honesto**: o Echo-Music é o único concorrente com arquitetura de recomendação própria de
verdade, e ela é melhor do que eu esperava encontrar. Ainda assim, é uma **agregação com pesos fixos
e janela fixa** — não é aprendizado, e a modelagem de evento do Wave é superior. O que o Echo acertou
e o Wave não tem: exclusão explícita, exclusão automática por comportamento, sinal externo no
caminho de recomendação, e o pool duplo `next` + `related`.

### 3.4 LastWave-Native: a fonte de sinal plugável

`Clash-Projects/LastWave-Native`,
[`app/src/main/java/com/lastwave/app/data/recommend/RecommendationRepository.kt`](https://github.com/Clash-Projects/LastWave-Native/blob/main/app/src/main/java/com/lastwave/app/data/recommend/RecommendationRepository.kt):

```kotlin
/** The player's radio: Spotify's picks when there are any, else YouTube Music's own radio. */
suspend fun radioFor(seedVideoId: String, title: String, artist: String, durationMs: Long?): YtRadioResult {
    val spotify = spotifyTracks(...)
    return if (spotify.isNotEmpty()) YtRadioResult(spotify) else innerTube.fetchRadio(seedVideoId)
}
```

A ideia estrutural: uma `RecommendationSource` selecionável, com o catálogo do YTM sempre como
resolvedor final (`findOnYouTube` mapeia uma faixa do Spotify para o `videoId` do YTM, com
`findBestMatchOrNull` e duração esperada como desempate). Duas escolhas defensáveis:

- **`stationsAccount` / `stations.clear()`** quando a conta do Spotify muda:
  > `// Picks are per Spotify account: a different session must never be served the previous one's station.`

  É exatamente o tipo de vazamento que o Wave não pode ter — e o Wave hoje não tem o problema porque
  não tem escopo de conta nenhum. Se um dia houver, este é o padrão.
- **`STATION_TTL_MS`** e `MAX_STATIONS`: TTL por estação de rádio, com `compute` em
  `ConcurrentHashMap`. Os picks do Spotify são cacheados por (título, artista) e reaproveitados.

**Não recomendo copiar a dependência do Spotify.** A Web API exige conta, client id/secret, e as
políticas de desenvolvedor do Spotify são restritivas e já mudaram de regra mais de uma vez (ver
seção 6). Mas a **forma** — fonte plugável com o YTM como resolvedor e fallback sempre presente — é a
arquitetura correta, e é a que o Wave deveria ter quando a investigação de sinal externo (Last.fm /
ListenBrainz, que o Wave já integra) estiver madura.

### 3.5 SimpMusic: o `RadioBuilder` do próprio YTM, alimentado pela escuta local

`maxrave-dev/SimpMusic`,
[`composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/RadioBuilderViewModel.kt`](https://github.com/maxrave-dev/SimpMusic/blob/main/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/RadioBuilderViewModel.kt).
O comentário de classe é a documentação mais útil que encontrei em qualquer concorrente sobre superfícies
do YTM:

> `A web sign-in gets only artists from YouTube, so the grid adds the top of the local Replay Mix
> (RDATv<videoId>) and the genres YouTube puts on their radios (RDATG<id>E), as the iOS app shows.`

Duas coisas a extrair:

1. **`RDATv<videoId>` é o token do "Replay Mix"** — o mix de "tocadas recentemente" do YTM, para uma
   faixa. **`RDATG<id>E` é o token de rádio de gênero.** Esses tokens vão para o **endpoint de radio
   builder do próprio YTM**, que devolve um único id de rádio:

   ```kotlin
   val id = homeRepository.radioId(
       seedTokens = _selectedSeeds.value,
       selectedChipIds = page.groups().indices.mapNotNull { chips[it] },
   )
   ```

   Ou seja: não é um token que se passa para `next` diretamente (eu supus isso na primeira leitura e
   estava errado); é uma chamada ao construtor de rádio do servidor, com N sementes e M chips, que
   responde com **um** id de rádio. O ganho real não é economizar uma chamada — é que o servidor
   aceita *múltiplas* sementes e filtros de uma vez, enquanto `?videoId=X&params=wAEB` aceita uma. O
   `RadioGenerator` do Wave emula multi-seed fazendo fan-out local de 5 chamadas e intercalando. Se o
   construtor de rádio do YTM aceitar as sementes do Wave numa única chamada, o fan-out inteiro vira
   desnecessário. **Não testei se aceita** — é hipótese a medir, não achado.
2. **A grade de sementes do `RadioBuilder` mistura artistas do YouTube com as faixas mais tocadas
   desta semana e do mês neste aparelho** (`loadReplayMixSongs`, "this week's most played, then this
   month's"), embaralhadas, com `distinctBy { it.token }`. É personalização no ponto de entrada, não no
   ranking: o motor de recomendação continua sendo o do YTM, mas a semente que o usuário vê primeiro
   é a dele. `runCatching(...).getOrDefault(emptyList())` em cada fonte: fonte que falha é omitida,
   nunca bloqueia.

A lição para o Wave não é "copie o RadioBuilder". É que **dá para injetar escuta local no motor
remoto sem construir ranking nenhum**, escolhendo a semente. O Wave tem o dado (`PlayEventRow`,
`MonthlyPlayStats`) e já faz algo parecido em `buildListenAgain`/`rewindMix`; o que falta é a ponte
para o token de rádio do servidor.

### 3.6 BitChord: fila sólida, recomendação inexistente

`TeamBitChord/BitChord` tem a suíte de testes de fila mais completa do ecossistema — 20+ arquivos em
`app/src/test/java/com/music/bitchord/`, incluindo `QueueShuffleTest`, `QueueHandoffPruneTest`,
`AutoQueueChurnTest`, `BoundedQueuePlannerTest`. E `playback/Autoplay.kt` existe, mas o autoplay dele é
preenchimento de fila via `next`, não ranqueamento.

O valor aqui é de engenharia de testes, não de recomendação: `AutoQueueChurnTest` e
`BoundedQueueEdits` sugerem que eles trataram o problema de a fila ao vivo mudar debaixo do usuário
enquanto ele a edita. O Wave tem `FROZEN_HORIZON_COUNT = 2`, que é a mesma família de solução. Não
verifiquei se a abordagem deles é melhor.

### 3.7 O resto

- **vivi-music** (4.495★): estrutura do InnerTune sem desvio. `HistorySource.kt`,
  `SimilarRecommendation.kt`, `LocalAlbumRadio.kt`, `YouTubeAlbumRadio.kt` — os mesmos cinco arquivos,
  os mesmos nomes.
- **AuraMusic** (149★): InnerTune + uma camada de TV (`TvRecommendationHelper`, `TvRecommendationWorker`)
  que o Wave não tem e não precisa ter agora.
- **Barr-Music** (22★): fork do BitChord com o package original intacto. Descartar.
- **RiMusic**: arquivado. Descartar.
- **Harmony Music** (`anandnet`): Flutter, push em 2025-12-08, um ano parado, 3.084★. **Não
  verificado em código** — a API do GitHub atingiu o limite de requisições não autenticadas. O stack
  é incompatível com o Wave de qualquer forma, e a inatividade reduz o valor de qualquer achado.

Nenhum dos projetos vivos da família InnerTune tem: identidade de gravação, cooldown de artista,
decaimento temporal, memória de recomendação por estação (exceto Metrolist), exclusão explícita
(exceto Echo) ou filtro de variantes de baixo valor. **O Wave combinado tem quatro desses seis**, e é
por isso que a conclusão deste benchmark é "copiar mecanismos pontuais", não "reescrever o motor".

---

## 4. A regra jurídica correta para GPL-3.0-or-later

O Wave é GPL-3.0-or-later. Praticamente todo concorrente relevante é GPL-3.0 (verificado na coluna
de licença da matriz). Isso cria uma situação que é frequentemente mal explicada, então vale ser
preciso — inclusive contra os dois mitos mais comuns:

- **Mito 1: "não posso copiar nada de um projeto GPL, é viral."** Falso. Viralidade é uma obrigação
  sobre a *distribuição do resultado*, não uma proibição de reutilização. Entre dois projetos GPLv3 a
  reutilização é o caso trivial.
- **Mito 2: "se está no GitHub, posso usar."** Falso na direção oposta: repositório público sem
  arquivo de licença não concede direito algum de reutilização.

### 4.1 O que é permitido (mais do que o senso comum sugere)

**Copiar código GPL-3.0 para dentro do Wave é legalmente permitido**, porque o Wave também é
GPL-3.0-or-later. É o caso mais simples da GPL: mesma licença, obrigações idênticas, nenhum conflito.
A obrigação que sobra é a de sempre: manter o aviso de copyright e a licença, e disponibilizar o
código-fonte de quem recebe o binário. O Wave já publica num repositório público.

Isso vale também para projetos `GPL-3.0` (só) importados para um projeto `GPL-3.0-or-later`, porque
"or-later" é um superset que inclui a v3. A direção inversa — código `GPL-3.0-or-later` num projeto
travado em `GPL-3.0` — também funciona, porque você escolhe a v3 como a versão aplicada. A
incompatibilidade existiria com **GPL-2.0-only**, que não está no elenco.

### 4.2 O que não é permitido, e por que a pergunta é a errada

Não é permitido copiar de projeto com licença **incompatível com a GPLv3**. A lista é curta e o
senso comum erra nela:

- **Apache-2.0 é compatível com GPLv3** (não era com GPLv2 — a confusão vem daí). Um arquivo
  Apache-2.0 pode entrar num projeto GPLv3 mantendo o aviso e as obrigações de patente do Apache.
- **MIT, BSD, ISC** são compatíveis: permissivas são absorvíveis pela GPLv3.
- **Incompatíveis**: GPL-2.0-only (sem cláusula "or-later"), EPL, CDDL, e qualquer licença com
  restrição adicional que a GPLv3 não permita (cláusulas anti-Tivoização, limites de uso comercial).
- **Código sem licença explícita não entra de jeito nenhum**, mesmo num repositório público:
  "está no GitHub" não é licença, e sem licença o padrão é "todos os direitos reservados".

Nenhum projeto do elenco está em categoria incompatível — todos são GPL-3.0 —, então esta seção é
informativa, não um bloqueio.

Mas o ponto que importa para este documento é outro: **a pergunta "posso copiar?" é a pergunta
errada aqui.** Para recomendação, copiar código de concorrente compra quase nada. O valor está na
ideia — memória de 500 ids por estação, exclusão explícita, bônus somáveis, fonte plugável — e ideia
não é protegida por copyright. Reimplementar com o vocabulário do Wave (`DiversityEngine`,
`UserTasteProfile`, `RadioGenerator`) produz código que o Wave consegue manter, testar e evoluir; um
trecho colado de um app multiplataforma com Koin, Room e `SongItem` de outro pacote produz dívida.

A regra prática que este documento adota: **descrever a ideia, nunca transcrever o código.** Isso é
mais restritivo do que a licença exige, e é de propósito — o Wave precisa continuar sendo legível
como um projeto próprio.

### 4.3 Armadilhas jurídicas reais

1. **Dados não são código.** Grafos de relacionados, listas de "faixas similares" e catálogos
   derivados do YTM/Spotify não são cobertos pela licença do app. A GPL do InnerTune não dá direito
   algum sobre dados do YouTube Music.
2. **`GPL-3.0` no campo SPDX é o que o GitHub detectou na raiz, não o que vale arquivo a arquivo.**
   Projetos com módulos multiplataforma (`shared/`, `desktopApp/`, `tv/`) frequentemente misturam
   trechos de origem diversa, e um fork pode herdar arquivos de terceiros que o SPDX da raiz não
   reflete. **Não verifiquei arquivo por arquivo em nenhum projeto desta lista** — se algum dia for
   copiar, essa verificação é obrigatória e o `LICENSE`/cabeçalho do diretório vale mais que o SPDX.
3. **Trabalho derivado é mais amplo que cópia literal.** Traduzir Kotlin para Kotlin com nomes
   diferentes, mantendo a estrutura, ainda é obra derivada. Copiar a *arquitetura* não é. É outra
   razão para a regra da seção 4.2.
4. **Sinais de terceiros têm contrato, não licença.** Chamar a API do Last.fm a partir de um cliente
   GPL é possível, mas os termos do Last.fm impõem condições próprias (atribuição, chave de API,
   limites de uso) que a GPL não resolve. O mesmo vale para a Web API do Spotify. A licença do
   código-fonte do concorrente não é indício de que o serviço por trás dele permita o uso.

---

## 5. O que o Wave já faz melhor

Comparando com o estado verificado no briefing (não com estimativa):

| Capacidade | Wave | Melhor concorrente | Veredito |
|---|---|---|---|
| Modelo de evento de escuta | `PlayEventRow`, 11 colunas, `completionRatio`, `skippedEarly`, `repeated`, `hourBucket`, `sourceType` | Echo: `SongPlayStatsEntity` agregado por `trackKey`, janela de 30 d | **Wave ganha** — evento cru contra agregado |
| Skip como sinal | `skippedEarly` −0,45, com granularidade de 1 s–30 s e fração < 50% | Echo: `skipCount × 3,0` subtraído, e `applyCandidateFilter` elimina com 2 skips | **Wave ganha** em nuance; **Echo ganha** por remover, não só punir |
| Decaimento temporal | duplo, meia-vida 7 d e 180 d (`UserTasteProfile.compute`) | nenhum concorrente tem decaimento | **Wave ganha** por ampla margem |
| Compressão de magnitude | decaimento exponencial por evento | Echo: `ln(1 + minutos)` | **empate** — soluções diferentes para o mesmo problema |
| Diversidade | `DiversityEngine`: identidade de gravação, cooldown de artista 4, filtro de variantes de baixo valor | Metrolist: `varyRadioRecommendations` (embaralhamento) | **Wave ganha** — é o único com `canonicalTrackKey` |
| Fan-out de seeds | `RadioGenerator`: até 5 seeds × `recommendations(id)`, timeout 6,5 s, interleave | Echo: 5 seeds × (`next` **+** `related`) + Last.fm em paralelo | **Echo ganha** em amplitude do pool; Wave ganha em orquestração |
| Semente como injeção de gosto | `RadioGenerator` escolhe seeds internamente | SimpMusic: escuta local alimenta a grade do `RadioBuilder` do YTM (`RDATv`) | **SimpMusic ganha** — ponta mais barata para personalizar |
| Rádio sem bloquear o play | requisito explícito do briefing | Echo: `runCatching(...).getOrNull()` em tudo, falha vira lista vazia | **empate** — ambos tratam |
| Memória de rádio por estação | ausente | Metrolist: 500 ids + guarda de `continuation` | **Metrolist ganha** |
| Exclusão explícita pelo usuário | ausente | Echo: `RecommendationExclusionDao` | **Echo ganha** |
| Materialização da mix | não (gerada a cada play) | Echo: playlist `local_taste_daily_mix` regerada em transação | **Echo ganha** — mix estável e navegável |
| Sinal externo de similaridade | Last.fm/ListenBrainz/MusicBrainz integrados (briefing §11), mas fora do caminho de recomendação | Echo: Last.fm dentro do `RecommendationEngine` | **Echo ganha** no uso; Wave ganha no potencial |
| Recomendação na TV | ausente | AuraMusic: `TvRecommendationHelper` + worker | **AuraMusic ganha** (fora de escopo do Wave hoje) |
| Home personalizada | `RemoteHomeFeed` (feed do servidor) + mixes locais simples | idem em todos — todos mostram o feed do YTM | **empate**, e todos têm o mesmo furo: a Home não usa gosto local |

Uma nota que não é elogio: **o Wave também não usa o próprio perfil na Home** e `Autoplay` não usa
`UserTasteProfile` (briefing §4 e §5). Ou seja, o Wave tem o melhor modelo de gosto do ecossistema e
o conecta em menos lugares que o Echo, que tem um modelo pior mas o usa em todo lugar. Essa é a
lacuna mais barata de fechar e não depende de nenhum concorrente.

---

## 6. Ideias que valem, e as que não valem

### Vale copiar (como ideia)

Ordenadas por retorno sobre esforço, do melhor para o pior:

1. **Memória de recomendação por estação, com guarda de `continuation`** (Metrolist). Barato de
   implementar, ataca diretamente o problema de rádio longa ficar repetitiva, e o `DiversityEngine`
   atual não cobre — ele deduplica dentro do lote, não ao longo do tempo. O guarda de token também
   substitui parcialmente o timeout de 6,5 s como mecanismo de segurança de paginação. Custo
   estimado: uma tabela de ids por sessão de rádio, TTL, e um filtro em `DiversityEngine`.
2. **Exclusão explícita de faixa/artista na recomendação** (Echo, `RecommendationExclusionDao`).
   Um botão "não me recomende mais isso" persistido, respeitado em `rankCandidates` e em `Autoplay`.
   Barato, e resolve o caso em que o modelo de gosto está simplesmente errado sobre um item
   específico — nenhum ajuste de peso conserta isso, porque não é uma questão de peso.
3. **Exclusão automática por comportamento** (Echo, `applyCandidateFilter`). Uma faixa com N skips
   seguidos sai do pool de sementes por um período, sem intervenção do usuário. É diferente da
   penalidade: o Wave subtrai 0,45 e a faixa pode continuar aparecendo se tiver afinidade alta por
   outros motivos. Pré-filtro e peso são mecanismos complementares, não alternativos.
4. **Pool duplo de expansão: `next` + `related` por seed** (Echo). Um request extra por seed compra
   uma distribuição de candidatos visivelmente diferente (rádio contínua vs. aba de relacionados),
   sem precisar de `discoveryRatio` computado para obter variedade. O Wave já tem fan-out de 5 seeds;
   acrescentar a segunda chamada é mudança local em `RadioGenerator`.
5. **Mix materializada como playlist regerada** (Echo, `local_taste_daily_mix`). Gerar uma vez e
   persistir dá ao usuário algo estável para reabrir e pré-baixar — coisa que uma mix computada a
   cada play nunca dá. Encaixa com o trabalho de downloads offline do Wave. Custo: decidir a
   política de invalidação, que o Echo resolve de forma crua (regera a playlist inteira).
6. **Degradação explícita com contagem de páginas repetidas** (Metrolist, `repeatedPages == 3`).
   O Wave hoje para por timeout; parar por "não há nada novo" é semântica melhor e não custa bateria.
7. **Fonte de sinal plugável com o YTM como resolvedor final** (LastWave). A arquitetura, não o
   Spotify. Encaixa com o Last.fm/ListenBrainz que o Wave já tem integrado e permite desligar o
   sinal externo sem quebrar a rádio. Mais caro que os anteriores; só vale depois de 1–6.

### Não vale copiar

1. **`wAEB` e o rádio de álbum local do InnerTune.** É um truque de endpoint, resolvedor de um
   problema que o Wave não tem (ele já tem `RadioGenerator`).
2. **Depender da Web API do Spotify como fonte de recomendação.** Exige conta e credenciais, viola
   "funciona sem login", e o LastWave já demonstra o custo de manutenção: `stationsAccount`,
   `stations.clear()`, TTL, semáforo de concorrência, casamento de faixa com duração esperada — mais
   código para gerenciar a fragilidade do que para recomendar. Para um app cuja restrição declarada é
   privacidade por padrão, é a direção oposta.
3. **Play count puro como sinal de afinidade.** Nenhum projeto vivo da lista faz isso — o Echo, que
   é o mais simples, já pune skip. Mas `songPlayStatsDao.mostPlayedSince(...)` como *critério de
   seleção* (sem o `scoreStats`) é o atalho tentador, e é regressão em relação ao Wave.
4. **"Ranking local" baseado em embaralhamento** (Metrolist `varyRadioRecommendations`, e não
   encontrei nada melhor em nenhum outro). Aleatoriedade não é diversidade; confunde o usuário sem
   melhorar o acerto.
5. **O `RadioBuilder` do SimpMusic como recurso principal.** Construir filtros de rádio manualmente é
   trabalho que o usuário não pediu. O que vale é o mecanismo por trás (semente local → token de
   rádio), não a tela.
6. **`trackKey` (título + artista) como chave de agregado.** É o que o Echo faz, e é frágil: duas
   gravações diferentes com o mesmo título e artista colapsam, e uma "sped up" soma na original. O
   Wave já resolveu isso com `RecordingIdentitySet`/`canonicalTrackKey` — não regredir.

### Armadilhas de pesquisa

- **O ecossistema parece maior do que é.** Quatro projetos da lista são forks literais da árvore do
  InnerTune, e outros dois são o mesmo projeto entre si. Uma busca por "YouTube Music client
  recomendação" devolve o mesmo código várias vezes, e a concordância entre eles não é evidência de
  que a abordagem é boa — é evidência de ascendência comum.
- **Estrelas não medem sofisticação de recomendação.** Metrolist (16.765★) é menos sofisticado em
  gosto que Echo-Music (3.472★). BitChord (9.299★) não tem ranking nenhum. O ranking de estrelas
  mede polimento de UI e distribuição.
- **RiMusic é uma referência morta** com 3.887★ e arquivamento em 2025-07-30. Qualquer documento que
  ainda o cite como estado da arte está desatualizado.
- **Autorrelato de README é inútil aqui.** Nenhum README da lista descreve mal o que o app faz, mas
  vários descrevem como "recomendação inteligente" o que é uma chamada a `next`.

---

## 7. Plataformas proprietárias: o que é público

Só o que está documentado oficialmente, sem especulação sobre pesos internos.

- **YouTube Music** não publica documentação do algoritmo de rádio/`next`. O que se sabe com
  segurança é o que o código dos clientes revela: `next` aceita `videoId`/`playlistId` +
  `params` + `continuation`, e `params = "wAEB"` transforma um álbum em rádio (ver §3.1). Qualquer
  afirmação sobre *como* o servidor ranqueia com esses parâmetros não tem fonte pública. Os tokens de
  semente do radio builder (`RDATv`, `RDATG…E`) usados por SimpMusic são engenharia reversa da
  comunidade, **não contrato** — o comentário que os documenta descreve o comportamento observado do
  app iOS, não uma API publicada.
- **Spotify** publica a Web API (`developer.spotify.com/documentation/web-api`), com o endpoint de
  recomendações historicamente em evolução e já depreciado em versões anteriores; o LastWave usa um
  caminho próprio (`SpotifyRecommendationApi`) que não verifiquei contra a documentação atual. Não
  afirmo disponibilidade nem termos atuais sem verificar no portal do Spotify na data de uso.
- **Last.fm** publica a API (`last.fm/api`), com `track.getSimilar` e `artist.getSimilar`, que é o
  que o Echo consome. A API é pública e gratuita mediante chave. Regras de uso e limites: consultar
  os termos na data da implementação — o briefing alerta, com razão, que essas regras mudaram nos
  últimos anos.
- **ListenBrainz** é open source e com API pública sem chave obrigatória para leitura; o Wave já tem
  integração. Não verifiquei os limites atuais.

O ponto que fecha a seção: **a única superfície de recomendação proprietária que realmente importa
para o Wave é o `next` do YTM**, e ela é opaca por construção. Isso reforça que o diferencial tem de
estar no que o Wave faz *com* a saída do `next` — ranquear, diversificar, lembrar — e não em
descobrir o segredo do servidor.

---

## 8. Resumo executivo

1. **Um concorrente tem motor próprio: Echo-Music.** E é melhor do que a fama dele sugere — punição
   de skip com pré-filtro, compressão logarítmica, exclusão explícita, Last.fm no caminho, pool duplo
   `next`+`related`, mix materializada em playlist. O Wave ganha em modelagem de evento (evento cru
   contra agregado), decaimento temporal, diversidade (identidade de gravação, cooldown) e
   orquestração de fan-out.
2. **Fora o Echo, o ecossistema é o InnerTune repassando `next`.** OuterTune, Metrolist, vivi-music e
   AuraMusic são forks literais da árvore do app; BitChord e Barr-Music são o mesmo projeto; RiMusic
   está arquivado; LastWave tem estrutura própria mas o motor é o mesmo `next` com um sinal de terceiro
   por cima.
3. **A ideia mais copiável, por retorno sobre esforço, é a memória de recomendação por estação**
   (Metrolist: 500 ids + guarda de `continuation`). Depois vêm as duas exclusões do Echo — explícita
   e automática — que juntas resolvem o caso em que o modelo está errado sobre um item específico.
4. **A ideia mais barata de personalização que nenhum concorrente monetiza** é a do SimpMusic:
   escolher a semente com escuta local e deixar o ranqueamento para o servidor (`RDATv`). Vale medir.
5. **Licença não é o obstáculo**: GPL-3.0 → GPL-3.0-or-later é permitido, e os cinco projetos da
   família são GPL-3.0. O obstáculo é de manutenção, e por isso este documento descreve ideias em vez
   de transcrever código.
6. **A lacuna mais barata do Wave não está em nenhum concorrente**: ele tem o melhor perfil de gosto
   do ecossistema e não o usa na Home nem no `Autoplay`, enquanto o Echo usa um perfil pior em todo
   lugar. Copiar concorrente não resolve isso.
