# 08 — O que o YouTube Music já entrega ao Wave

Levantamento **de código** (leitura de `InnerTube.kt`, `YouTubeMusic.kt`, `Catalog.kt`,
`YouTubeMusicSession.kt` e dos consumidores em `ui/browse/`), no checkout ativo em
`feat/curtidas-offline`, commit `7aa5657`. Nenhuma chamada de rede foi feita por este
documento: tudo abaixo é o que o parser atual **lê** e o que ele **descarta** de respostas
que o Wave já requisita hoje.

Convenção de evidência: o que aparece com `arquivo:linha` foi lido no código. Onde a
afirmação depende do formato do JSON do InnerTube e não de uma linha do Wave, está marcado
como **inferido do formato** e vai para a lista de capturas a confirmar (§8). Nada aqui foi
medido em aparelho.

---

## 1. O caminho do JSON até `Track`

```
POST music.youtube.com/youtubei/v1/{browse|next|search}
  → InnerTubeClient.postOnce            (InnerTube.kt:867)   corpo WEB_REMIX, hl/gl, visitorData
  → InnerTubeParser.parse*              (InnerTube.kt:162..801)
  → YtmSong                             (YouTubeMusic.kt:25)
  → YouTubeMusicProvider.toTrack        (YouTubeMusic.kt:748)
  → Track                              (Catalog.kt:22)
```

`Track` tem **7 campos**: `id`, `title`, `record`, `seconds`, `artists`, `artwork`,
`available`, `isPodcast` (`Catalog.kt:22-32`). `Record` tem 6: `id`, `name`, `artist`,
`genre`, `art`, `artworkUrl` (`Catalog.kt:21`). `YtmSong` tem 8 (`YouTubeMusic.kt:25-30`).
Ou seja: a superfície de dados por faixa é `videoId + título + nomes de artista + álbum +
duração + thumb`. **Tudo o mais que a resposta traz é descartado nesse ponto** — não é um
descarte de ranking, é um descarte de *representação*. A §3 lista o que morre.

Os campos "extras" que sobrevivem estão em estruturas laterais, não em `Track`:

| dado extra vivo | onde fica | quem usa |
|---|---|---|
| id do 1º artista | `songArtistIds` (mapa 512 entradas, `YouTubeMusic.kt:145,750-753`) | `artistIdFor` → `artistPage` |
| id do álbum | `songAlbumIds` (`YouTubeMusic.kt:146,753`) | `albumIdFor` |
| play count por faixa | `RemoteArtistPage.trackPlayCounts` (`InnerTube.kt:45`) | só `ui/browse/TrackDetails.kt:363` |
| strapline da prateleira | `RemoteHomeShelf.strapline` (`InnerTube.kt:60`) | só rótulo em maiúsculas, `HomeScreen.kt:382-384` |
| `browseId` "ver mais" da prateleira | `RemoteHomeShelf.browseId` (`InnerTube.kt:64`) | só `findHomeShelf` com 3 ids conhecidos (`InnerTube.kt:68-79`) |
| `params` dos chips | `RemoteHomeChip.params` (`InnerTube.kt:56`) | `MainActivity.kt:988-990` para trocar de feed |
| ids de artista relacionados | `RemoteArtistPage.relatedArtists` (`InnerTube.kt:42`) | `curatedRecommendations` (`YouTubeMusic.kt:651`) |

---

## 2. Que dados de recomendação o Wave já recebe

Todos os métodos abaixo existem em `YouTubeMusicBackend` (`YouTubeMusic.kt:46-88`) e têm
implementação real em `NativeInnerTubeBackend` (`YouTubeMusic.kt:777+`). "Autenticado" quer
dizer que o cookie de sessão é anexado; sem cookie a mesma chamada sai anônima.

| superfície | endpoint | método | auth | comentário |
|---|---|---|---|---|
| Home feed | `browse FEmusic_home` (+`params` do chip) | `homeFeed` (`YT:233`) | cookie quando há sessão, com **fallback anônimo** se a resposta vier sem prateleira (`YT:850-853`) | é a fonte de recomendação mais rica que o Wave já toca |
| Home continuação | `browse` continuation | `homeContinuation` (`YT:221`) | idem | o app pré-busca **2 páginas** (`MainActivity.kt:926-937`, `HomeContinuation.kt:21`) |
| Watch next / Up Next | `next(videoId)` | `relatedTracks` (`YT:1186`) | cookie opcional | lê `playlistPanelVideoRenderer` (`InnerTube.kt:720`) |
| Related tab (similares) | `browse MPTRt…` | `fetchRelatedTab` (`YT:1170`) | cookie opcional | cache LRU 32 por videoId, timeout 4 s (`YT:1164-1184`) |
| Artistas relacionados | mesmo browse `MPTRt…` | `relatedArtists` (`YT:1212`) | idem | reaproveita o cache acima |
| Página de artista | `browse MPLA…` | `artistPage` (`YT:151`) | anônimo por padrão | cache `ConcurrentHashMap` sem TTL (`YT:144`) — só limpo em `clearCache` (`YT:209`) |
| Álbum / playlist de terceiro | `browse MPREb_…` / `VL…` | `playlist` (`YT:1243`) | cookie opcional | separa membros de "sugestões" (`InnerTube.kt:490-565`) |
| Mix / rádio dinâmica (`RD*`) | `next(playlistId)` | `playlist` com `startsWith("RD")` (`YT:1251`) | cookie opcional | |
| Humor e gênero | `browse FEmusic_moods_and_genres` | `moodsAndGenres` (`YT:363`) | anônimo | cacheado por escopo em memória (`YT:360-374`) |
| Faixas de um humor/gênero | `browse FEmusic_moods_and_genres_category` com `params` | `genreTracks` (`YT:1014`) | anônimo | lê o feed e, se vier magro, abre a primeira playlist (`YT:1025-1031`) |
| Histórico da conta | `browse FEmusic_history` paginado | `accountHistory` (`YT:1066`) | **exige** cookie | pagina até o fim, teto de 50 páginas (`AccountPages.kt:18`) |
| Curtidas | `browse FEmusic_liked_videos` | `accountLikedSongs(Page)` (`YT:1103,1110`) | exige cookie | a versão `Page` devolve `CatalogCursor` |
| Biblioteca: playlists / álbuns / artistas | `FEmusic_liked_playlists`, `FEmusic_liked_albums`, `FEmusic_library_corpus_artists` | `YT:1073,1082,1091` | exige cookie | |
| Podcasts (biblioteca, busca, feed) | `FEmusic_library_podcasts`, `search FILTER_PODCASTS`, `browse FEmusic_podcasts` | `YT:1034,882,855` | misto | |
| Sugestões de busca (inclui histórico de busca) | `music/get_search_suggestions` | `YT:1133` | idem | `parseSearchSuggestions` lê `searchSuggestionRenderer` **e** `historySuggestionRenderer` (`InnerTube.kt:788-801`) |
| "Curadoria" combinada | 3 seeds + artista relacionado | `curatedRecommendations` (`YT:631`) | cookie opcional | chamada pela Home (`MainActivity.kt:965`) |

**Não existe** no código: recomendações por humor do usuário, "station" persistente do YTM,
nem leitura do `FEmusic_library_*` de "álbuns salvos do artista". Também não há uso do
endpoint de feedback (`feedbackEndpoint`) em nenhum lugar — confirmado por busca textual no
pacote `com.wave.music`.

---

## 3. O que o parser descarta

Cada linha: o campo, o valor que ele teria, e o que o Wave faz com ele. O critério de
"descarte" é: o dado chega na resposta que o Wave já pede e não sobrevive a `Track`/`Record`
nem a nenhuma estrutura lateral.

### 3.1 Posição do item na prateleira (rank)

- **Onde morre**: `InnerTubeParser.parseHomeFeed` monta a prateleira com
  `contents.mapNotNull(::parseHomeItem).distinctBy(RemoteHomeItem::id)` (`InnerTube.kt:674`).
  A ordem do array é preservada na `List`, mas nada é anexado ao item.
- **Valor que teria**: a posição absoluta dentro da prateleira — hoje implícita no índice da
  lista, e **destruída** logo depois no rádio (`RadioGenerator.kt:46-56` intercala por índice
  entre até 5 seeds) e no dedupe (`YT:610`).
- **Custo**: hoje, para saber "esta faixa é a 3ª de 'Mix para você'", é preciso reparsear.

### 3.2 Contagem de views / reproduções

- **Onde morre**: `artistRefs` **encontra** o segmento e o joga fora explicitamente —
  filtra `!seg.contains("views")`, `"plays"`, `"visualiza"`, `"reprodu"`
  (`InnerTube.kt:191-194`). Ou seja: o número está na string e é reconhecido como número.
- **Segunda morte**: `parseArtistPage` é o único lugar que extrai o play count, com regex
  dedicada (`InnerTube.kt:381-392`), e o guarda em `trackPlayCounts` — usado apenas para
  exibir em `TrackDetails.kt:363`. Fora da página de artista (Home, playlist, busca), o
  mesmo texto é lido e descartado.
- **Valor que teria**: popularidade por faixa — sinal de desempate barato e estável, e
  reconciliação entre gravações da mesma música.

### 3.3 Data de upload / ano do lançamento

- **Onde morre**: só `parseCollectionPage` procura ano, e só para álbum, com regex
  `[12][0-9]{3}` sobre o subtítulo (`InnerTube.kt:510-511`). Em `parseTwoRow`, o subtítulo
  inteiro ("2024 • 12 músicas") cai em `Record.genre` ou `Record.artist`
  (`InnerTube.kt:312-339`) — texto, não campo.
- **Valor que teria**: recência como sinal (o decaimento de `UserTasteProfile` só olha o
  passado do usuário, nunca a idade do lançamento) e desempate entre versões.

### 3.4 Créditos completos de artista

- **Onde morre**: `parseSong` extrai **todos** os nomes em `artists` (`InnerTube.kt:214`),
  mas guarda o `browseId` de **um só** (`artists.firstNotNullOfOrNull { it.second }`,
  `InnerTube.kt:231`) em `YtmSong.artistId`, e `toTrack` grava esse único id em
  `songArtistIds` (`YT:752`).
- **Valor que teria**: o mapa `artista → faixa` para participações. `sanity`: a Home não
  consegue responder "quais faixas deste artista feat. X eu ouvi".
- **Atenção**: `DiversityEngine.primaryArtistKey` corta os créditos no primeiro separador
  (`DiversityEngine.kt:35-39`), então o cooldown de artista já opera sobre crédito
  truncado. O nome completo sobrevive em `Track.artists`, o id não.

### 3.5 Strapline / subtítulo da prateleira

- **Onde morre (parcialmente)**: `parseHomeFeed` **lê** (`InnerTube.kt:671`) e a UI usa só
  como rótulo em caixa alta quando não há título traduzido (`HomeScreen.kt:382-384`). Não
  entra em nenhum score. Na prateleira `musicShelfRenderer` o parser passa `strapline = null`
  fixo (`InnerTube.kt:684`), descartando o que ali existir.
- **Valor que teria**: é onde o YouTube Music frequentemente escreve o motivo editorial
  ("Feito para você", "Com base no que você ouviu"). Ver §8: o mapeamento exato
  prateleira→motivo precisa de captura.

### 3.6 Motivo por faixa ("Porque você ouviu X")

- **Onde morre**: `parseRelatedTab` reduz o subtítulo da linha a uma lista de artistas por
  split em `•`, `·`, `,`, `&` e corta em 3 (`InnerTube.kt:766-770`). Qualquer frase de
  motivo nesse subtítulo vira "nome de artista" espúrio ou é engolida. `parseSong` prefere
  `artistRefs`, e quando não há link de artista cai no mesmo split por ` • `
  (`InnerTube.kt:186-196`), sem guardar os outros segmentos.
- **Valor que teria**: um "porquê" por faixa — hoje o Wave não tem nenhum, e é exatamente o
  que o briefing chama de "motivo da recomendação".
- **Inferido do formato**: no YTM o motivo aparece também em `musicCarouselShelfBasicHeaderRenderer`
  e em prateleiras com título "Porque você ouviu…". Tratar como hipótese até a captura.

### 3.7 ISRC

- **Onde morre**: não morre — nunca é lido. Busca textual por `isrc` no pacote
  `com.wave.music` retorna apenas `AudioSourceArchitecture.kt:47`, `LocalAudioIndex.kt:38`,
  `AddonContracts.kt:51` (capacidade de addon), `MusicBrainz.kt:104` (inc permitido na API
  pública) e `QobuzAddonSource`/`NativeAudioSources` (`supportsIsrc = false`). Nenhum é
  InnerTube.
- **O que isso impede**: casar a faixa do YTM com MusicBrainz/ListenBrainz por identificador
  canônico. Hoje o casamento é por título normalizado + artista + duração
  (`Catalog.kt:287-300`, `matchingRecording`), que é frágil em versões.
- **Realidade**: respostas `browse`/`next` do YTM, pelo formato público do InnerTube, não
  carregam ISRC. Marcar como **inferido do formato**; o caminho real de ISRC no projeto é o
  arquivo local (`LocalAudioIndex.kt:38`) e o MusicBrainz.

### 3.8 `browseId` / `params` de quase tudo

- **Onde morre**: `parseHomeFeed` guarda `browseId` da prateleira (`InnerTube.kt:675-677,
  682-684`) mas só 3 ids são reconhecidos (`HomeShelfIds`, `InnerTube.kt:68-71`). O `params`
  de um `musicTwoRowItemRenderer` (necessário para abrir "mais" de um humor, por exemplo)
  nunca é lido: `parseTwoRow` só lê `browseId` (`InnerTube.kt:306`). `parseCollectionRow`
  também ignora `params` (`InnerTube.kt:287-301`).
- **Valor que teria**: navegação e paginação de prateleiras sem refazer `browse` pelo título.
- **Exceção**: `parseMoodsAndGenres` **guarda** o `params` do botão (`InnerTube.kt:485`) e
  `genreTracks` o usa (`YT:1016`). Esse é o único fluxo em que `params` sobrevive.

### 3.9 Tracking e telemetria

- **Onde morre**: `clickTrackingParams`, `loggingContext`, `feedbackEndpoint`,
  `playlistSetVideoId`, `customIndexColumn`, `musicItemThumbnailOverlayRenderer` (badge de
  duração/posição) — busca textual no pacote não encontra nenhum desses nomes. Todos chegam
  e são ignorados.
- **Isto é bom e deve continuar**: não há rastreador no app. A única escrita para o YouTube é
  `registerPlayback` (`InnerTube.kt:991`), chamada exclusivamente de `SyncRemote.kt:167`, no
  dreno de sincronização com sessão ativa — não no caminho de recomendação.

### 3.10 Duração ausente em faixa de prateleira de dois andares

- **Onde morre**: `parseHomeItem` cria `Track(..., seconds = 0, ...)` para
  `musicTwoRowItemRenderer` com `watchEndpoint` (`InnerTube.kt:623`). O item tem thumb e
  título, mas não duração.
- **Consequência medida no código**: `matchingRecording` exige `seconds > 0` (`Catalog.kt:288`)
  e `UserTasteProfile.observedRecordingDurations` idem (`UserTasteProfile.kt:281-283`). Toda
  faixa vinda desse shape é **invisível para a identidade de gravação**, e
  `DiversityEngine.canonicalTrackKey` cai no fallback `track.id`
  (`DiversityEngine.kt:43-47`). Ou seja: a mesma música em dois uploads passa como duas.

### 3.11 Prateleiras com título repetido somem inteiras

- `parseHomeFeed` faz `shelves.distinctBy(RemoteHomeShelf::title)` (`InnerTube.kt:688`) e
  `mergeWith` idem (`InnerTube.kt:92`). Duas prateleiras homônimas (acontece em Home
  autenticada com "Ouça novamente" e "Mixes") → a segunda é **descartada com todo o
  conteúdo**, não mesclada.

---

## 4. Autenticado × anônimo × sessão privada × sem histórico

### 4.1 Pelo código

- **Escopo de cache** = `"${cacheScope do cookie}|${market}|${locale}"`, com `"anonymous"` no
  lugar do cookie quando não há sessão (`WavePlaybackResolver.kt:87-88`). Todo cache
  (`cachedHomeFeeds`, `cachedOtherFeeds`, `cachedMoodsAndGenres`, `artistPageCache`) é
  indexado por esse escopo, e `clearCache()` zera tudo (`YT:209-219`).
- **Cookie** só é anexado se passar em `hasYtmSession` (`InnerTube.kt:877`); em `postOnce` ele
  vem de `session()?.takeIf(::hasYtmSession)`.
- **Fallback para anônimo** existe em três níveis: por chamada em `search`/`searchSuggestions`
  (`InnerTube.kt:965-973, 978-987`), e no backend da Home
  (`YouTubeMusic.kt:850-853`: se a Home autenticada não trouxe prateleira, refaz **anônima**).
- **Mutações exigem sessão**: `registerPlayback`, `rateSong`, `setSubscription`,
  `createRemotePlaylist` lançam `SyncExpired` sem sessão (`InnerTube.kt:992`, `YT:1154-1162`).
- **Endpoints de conta devolvem vazio sem cookie**: `accountHistory`, `accountPlaylists`,
  `accountAlbums`, `accountArtists`, `accountLikedSongs` todos começam com
  `if (cookie == null || !hasYtmSession(cookie)) return emptyList()` (`YT:1067,1074,1083,1092,1104`).
- **`responseContext.visitorData`** é aprendido na primeira resposta e reaproveitado
  (`InnerTube.kt:922`). O bootstrap por HTML é preguiçoso, só após HTTP 400
  (`InnerTube.kt:935-957`). Não há `poToken` no caminho de catálogo: `WavePoToken*` serve ao
  streaming, não ao browse.

### 4.2 O que "anônimo" muda na prática

| | anônimo | autenticado |
|---|---|---|
| Home | prateleiras genéricas + editoriais; chips existem | prateleiras personalizadas ("Ouça novamente", mixes por artista ouvido) |
| Histórico | **vazio** (`YT:1067`) | lista completa paginada |
| Curtidas | **vazias** | lista + continuação |
| Biblioteca | **vazia** | playlists/álbuns/artistas |
| Related/Up Next | funciona | funciona, e tende a refletir o que a conta consome |
| Escopo de cache | `anonymous|…` | `<cacheScope>|…` |

Consequência direta para o motor: **a única fonte de sinal individual vinda do YouTube só
existe com sessão**. Sem login, o Wave recebe popularidade/editorial, não "você".

### 4.3 Sessão privada

Pelo código, `setPrivateSession` (`MusicModel.kt:1547-1550`) só afeta
`listeningSession.begin(... _privateSession.value)` (`MusicModel.kt:1692`) e o runtime de
playback (`MusicModel.kt:1942`). **Nenhuma leitura de catálogo muda**: `homeFeed`,
`recommendations`, `accountHistory` continuam saindo iguais sob sessão privada, e o
`cacheScope` não muda.

Isso é uma decisão de privacidade correta (a sessão privada protege o histórico *local*),
mas tem uma consequência de produto que precisa ser dita: **em sessão privada o Wave continua
entregando a Home personalizada do YTM na tela**. Se a sessão privada promete "nada desta
sessão influencia recomendações", essa promessa hoje vale para o perfil local e não para o
que é exibido.

### 4.4 Sem histórico (conta nova, ou anônimo)

Todo ponto de entrada devolve lista vazia, não erro: `accountHistory` → `emptyList`,
`accountLikedSongs` → `emptyList`, `homeFeed` ainda funciona. O perfil
`UserTasteProfile.compute(emptyList())` é o do briefing, e a Home cai na composição local
(`MonthlyPlayStats`, `buildListenAgain`, `rewindMix` — `MainActivity.kt:895-908`).

---

## 5. Home fria: quantas requisições

Estimativa **por leitura de código**, somando as chamadas dos três `LaunchedEffect` que a
Home dispara (`MainActivity.kt:872-1002`). Não medido; `QaAudit.logical("home_feed")`
(`YT:265`) e `QaAudit.httpStarted` (`QaAudit.kt:61`) são os contadores existentes para
fechar essa conta em emulador.

| passo | requisições | evidência |
|---|---|---|
| leitura do cache de disco | 0 | `MainActivity.kt:874-880`, `HomePersonalization.kt:331` |
| `homeFeed()` | 1 (+1 se autenticada e vazia) | `YT:233-284`, `YT:850-853` |
| continuações da Home (máx. 2) | 0–2 | `MainActivity.kt:928`, `HomeContinuation.kt:21` |
| `accountHistory()` | 0 (anônimo) ou **1..50** | `YT:1066`, `AccountPages.kt:18` |
| `curatedRecommendations(≤3 seeds)` | 3–6 (cada seed = 1 `next` + eventual `MPTRt`) | `YT:640-663`, `YT:1186-1205` |
| página do artista do seed | 1–2 (`artistPage` ou `search`+`browse`) | `YT:647`, `MainActivity.kt:974-977` |
| 2 artistas relacionados × página | 2–4 | `YT:651-662` |
| **total fria** | **≈ 8 (anônimo) a ≈ 65 (autenticado com histórico longo)** | soma acima |

O item mais caro é `accountHistory`: `accountPages` pagina **até o fim** com teto de 50
páginas (`AccountPages.kt:18-30`), sem cache em memória e sem TTL, e é chamado em **todo**
retorno a `RESUMED` (`MainActivity.kt:914`). O cache só evita a tela vazia; não evita a
requisição. Isso é o oposto do que o motor precisa: para ranquear, `UserTasteProfile` quer o
histórico *agregado*, que não muda a cada resume.

### 5.1 Onde há cache e o que dá para reaproveitar

| cache | chave | validade | arquivo |
|---|---|---|---|
| `cachedHomeFeeds` (memória) | escopo + `params` | **5 min** (`HOME_CACHE_TTL_MS`) e no máximo 16 entradas | `YT:196-203, 236-248` |
| `inFlightHomeFeeds` (dedupe) | escopo + `params` | duração da requisição | `YT:204, 244-263` |
| `HomeFeedDiskCache` | arquivo por escopo | sem TTL; reescrito a cada refresh | `HomePersonalization.kt:292-384` |
| `cachedOtherFeeds` | `podcasts:`/`theme:` + escopo | sem TTL | `YT:198, 289, 567` |
| `cachedMoodsAndGenres` | escopo | sem TTL | `YT:360-374` |
| `artistPageCache` | browseId | **sem TTL** | `YT:144` |
| `relatedTabCache` | videoId | LRU 32 | `YT:1164-1168` |
| `songArtistIds` / `songAlbumIds` | trackId | 512, limpo inteiro ao encher | `YT:145-146, 750-753` |

O `HomeFeedDiskCache` **guarda menos do que recebeu**: `shelves.take(6)`
(`HomePersonalization.kt:372`) e `s.items.take(12)` (`:377`). Uma Home com 12 prateleiras
de 20 itens volta do disco com 6×12 — o excedente é perdido a cada cold start, e é
exatamente o excedente que um motor de recomendação gostaria de reordenar. O que é gravado e
o que se perde, conferido na leitura (`:330-348`):

- `strapline` — gravado (`:375`) e lido (`:336`). Preservado.
- `isSongRows` — gravado (`:376`) e lido (`:339`, `el.str("r") == "1"`). Preservado; não há bug.
- **`browseId` da prateleira** — nunca gravado. É o que diz que a prateleira é
  "Quick picks"/"Radar de novidades" e não uma prateleira qualquer. Perdido.
- **`RemoteHomeChip.params`** — gravado (`:368`), então o chip sobrevive.
- **ordem global das prateleiras** — sobrevive só até a sexta.
- **`seconds`, `year`, `albumId`** por item sobrevivem se `encodeItem` os grava; o que não
  sobrevive em nenhum caso é o *rank* dentro da prateleira, que já não existia no `Track`.

Não há cache de `accountHistory` além dos últimos 30 títulos via
`saveTracks(..., "account_history", ...)` (`MainActivity.kt:944`) — ou seja, o histórico
inteiro é rebaixado a 30 títulos no disco.

O que existe e **não** é usado para recomendação:
`curatedRecommendations` é chamado pela Home (`MainActivity.kt:965`) e o resultado vai para
`basedOnTracks`, exibido como "Com base em…". Não alimenta `UserTasteProfile`, não passa por
`DiversityEngine`, e não é reaproveitado como pool para o rádio.

---

## 6. Onde a ordem original do YTM se perde

Cinco pontos, em ordem de execução:

1. **Fusão watch-next + related tab.** `relatedTracks` intercala as duas listas por índice e
   deduplica (`YouTubeMusic.kt:1197-1204`). Depois disso, não existe mais "posição no Up Next"
   nem "posição no Related" — só uma lista achatada. A origem de cada item também se perde.
2. **Fan-out por seed.** `RadioGenerator.generate` pede `recommendations(id)` para até 5 seeds
   em paralelo e intercala por índice (`RadioGenerator.kt:31-37, 46-56`). O rank de cada seed
   vira "distância do topo da própria lista", sem escala comum entre seeds.
3. **Ranking escalar.** `UserTasteProfile.rankCandidates` ordena por
   `familiaridade*(1-d) + novidade*d` (`UserTasteProfile.kt:251-256`). Duas propriedades
   importam aqui: `novidade` é **binária** (0,15 ou 1,0 — linha 254) e `familiaridade` é a
   afinidade do artista normalizada pelo máximo (linha 253). Como `sortedByDescending` é
   **estável** em Kotlin, a ordem do YTM sobrevive apenas como **desempate** — e sobrevive
   muito, porque para um artista que o usuário nunca ouviu `familiaridade = 0`, então todo
   candidato novo empata em `d` e a ordem do YTM decide. Isto é o oposto do que o nome
   "ranking" sugere: na prática o Wave usa o rank do YTM como ordem, modulado por um único
   binário de novidade.
4. **Seleção gulosa.** `DiversityEngine.selectBatch` percorre a lista já ordenada e escolhe o
   primeiro cuja chave de artista não esteja na janela recente, com fallback pelo artista
   "mais antigo" (`DiversityEngine.kt:101-125`). Um cooldown de 4 (`:12`) é suficiente para
   mover itens do topo para o fim. Depois disto a posição do YTM não descreve mais nada.
5. **Autoplay ignora tudo.** `keepAutoplayFilled` vai de `recommendations(seedId)` direto para
   `selectBatch`, sem `UserTasteProfile` (fato 4 do briefing; `Autoplay.kt`). Ali a ordem final
   é puramente a do `relatedTracks` filtrada por cooldown.

Síntese honesta: **o Wave tem uma ordenação herdada, não um ranking.** O único sinal de
preferência aplicado é um binário "já ouvi / não ouvi" ponderado por um `discoverY` fixo por
modo (`RadioGenerator.kt:76-81`). Toda a informação posicional do YTM — que é o resultado de
um modelo substancialmente melhor do que qualquer coisa que o Wave possa treinar no aparelho —
é usada como desempate.

---

## 7. Consequências para o desenho do motor

O que este levantamento autoriza afirmar:

1. **A melhor fonte de ranking já está no aparelho e é de graça.** A posição e a composição
   das prateleiras da Home e do Related são um sinal treinado no servidor. Preservá-las
   (um `rank` explícito por item, com `source` da prateleira) custa uma coluna em `Track` ou um
   mapa lateral, e dá mais do que qualquer heurística local.
2. **O que falta não é API nova, é retenção.** `Track` descarta rank, motivo, popularidade e
   data — os quatro sinais que o YTM manda. Nenhuma fonte externa da §B entrega isso para
   música brasileira com a cobertura do próprio YTM.
3. **`seconds = 0` na prateleira de dois andares é um bug de identidade de gravação**, não uma
   limitação. Ele desliga `RecordingIdentitySet` e o dedupe de variantes para parte do pool.
4. **`accountHistory` paginado a cada resume é desperdício puro** e é o maior custo de rede da
   Home autenticada. Um agregado incremental (o `UserTasteProfile` já é incremental) resolve
   sem perder sinal.
5. **Sessão privada não é honrada no que a tela mostra.** Ou o app deixa explícito que a Home
   remota continua personalizada, ou usa um escopo anônimo para a Home em sessão privada. Hoje
   o código faz a primeira coisa sem dizer.

---

## 8. O que precisa de captura para confirmar

Marcado como **inferido do formato** e não verificável só pelo código. Cada item é uma
captura de resposta para um diretório privado, fora do Git:

1. Nome exato do campo de rank em `musicResponsiveListItemRenderer` e em
   `musicTwoRowItemRenderer` (o Wave não lê nenhum `index`).
2. Onde o YTM escreve o motivo editorial: `musicCarouselShelfBasicHeaderRenderer.strapline`,
   título da prateleira, ou `musicDescriptionShelfRenderer`.
3. Se respostas `browse`/`next` trazem ISRC em algum renderer (o parser nunca procurou).
4. Se `musicShelfRenderer` traz strapline e `browseId` no mesmo lugar que a carrossel
   (o parser assume `null`/`bottomEndpoint`, `InnerTube.kt:682-684`).
5. Se a Home autenticada devolve prateleiras homônimas (para quantificar a perda do §3.11).
6. Contagem real de requisições de uma Home fria — fechar a tabela do §5 com
   `QaAudit` em emulador, não com estimativa.
