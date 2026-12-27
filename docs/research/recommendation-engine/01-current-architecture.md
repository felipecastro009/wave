# Arquitetura atual do motor de recomendação do Wave

Estado auditado: branch `feat/curtidas-offline`, commit `7aa5657fd2ddfd59d32698730069c576749f43d8`,
árvore limpa. `versionName` `1.0.0-beta.17`, `versionCode` 34, `minSdk` 26, `targetSdk` 36.

Este documento descreve **o que existe**, não o que deveria existir. Cada afirmação tem
`arquivo:linha`. As consequências estão em [03-bugs-and-limitations.md](03-bugs-and-limitations.md);
o desenho proposto, em [14-proposed-architecture.md](14-proposed-architecture.md).

## 1. O pipeline real, ponta a ponta

```
Media3/ExoPlayer  ──►  Playback (StateFlow)
   WavePlaybackRuntime.kt        Playback.kt
        │
        ▼
ListeningSessionTracker  (tempo monotônico tocando, skip, repetição, sessão privada)
   ListeningSessionTracker.kt:88-145
        │  flushActiveSession()
        ▼
MusicModel: para cada destino elegível
   MusicModel.kt:1632-1679
        ├─ LibraryHistory  → tabela listening_history      (histórico visível)
        ├─ MonthlyPlayStats→ SharedPreferences plays_AAAA-MM (contador do mês)
        ├─ PlayEventRow    → tabela play_events            (único sinal usado pelo motor)
        ├─ LastFmScrobbler (se configurado)
        └─ SyncController  (empurra histórico para o YTM, se autenticado)
        │
        ▼
UserTasteProfile.compute(play_events)  → ListeningInsightsSnapshot
   UserTasteProfile.kt:99-215
        │  exposto como MusicModel.listeningInsights
        │  MusicModel.kt:1925-1935
        ▼
Superfícies de recomendação  — cada uma com sua própria lógica  (seção 3)
        │
        ▼
DiversityEngine.selectBatch  → fila  → Playback
   DiversityEngine.kt:61-127
```

O sinal que alimenta o motor é **um só**: `play_events`. Tudo o mais — favoritos,
playlists, downloads, buscas, aberturas de artista — existe no app, mas não entra no perfil.

## 2. O que é gravado por reprodução

`PlayEventRow` (`LocalLibrary.kt:52-64`) tem 11 colunas:

| coluna | origem | observação |
|---|---|---|
| `trackId` | `Track.id` | prefixo `ytm:`; pode haver mais de um id para a mesma gravação |
| `artistKey` | primeiro artista, `.trim().lowercase()` (`MusicModel.kt:1652-1653`) | não passa pela normalização de `DiversityEngine` |
| `startedAtMs` | início da entrada | relógio de parede |
| `playedMs` | tempo monotônico tocando (`ListeningSessionTracker.kt:88-101`) | seek não infla |
| `durationMs` | `Track.seconds * 1000` | |
| `completionRatio` | `playedMs / durationMs`, limitado a 1 (`:122`) | |
| `skippedEarly` | `playedMs ∈ [1 s, 30 s) && fração < 0,50` (`:123`) | |
| `repeated` | a faixa anterior era a mesma (`:141`) | só olha uma faixa atrás |
| `hourBucket` | bucket de 3 h (`MusicModel.kt:1664`) | legado de 6 h nunca é usado na leitura |
| `sourceType` | derivado da rota de `PlayingFrom` (`MusicModel.kt:1605-1614`) | `RADIO`, `SEARCH`, `LIBRARY`, `AUTOPLAY`, `HOME`, `local_audio` |

O que **não** existe na linha: conta (`accountScope`), id de sessão, posição na fila, se a
faixa foi escolhida por você ou pelo motor, qual estratégia a indicou, e a posição original
da recomendação na lista da fonte.

Retenção: `prunePlayEvents(maxRows = 10_000)` a cada 25 eventos (`LocalLibrary.kt:179`,
`MusicModel.kt:1670-1673`). Leitura: `observePlayEvents(10_000)`.

## 3. Cinco implementações de "recomendação", quatro cérebros diferentes

| superfície | entrada de candidatos | perfil de gosto | diversificação | âncora de seed |
|---|---|---|---|---|
| **Home** | feed remoto do YTM (`homeFeed`) | nenhum | nenhuma (só reordena prateleiras por palavra-chave) | — |
| **Smart Radio** | até 5 seeds × `recommendations(id)`, interleave | `UserTasteProfile.rankCandidates` | `DiversityEngine.selectBatch` (cooldown 4) | suas seeds |
| **Autoplay** | `recommendations(faixaAtual)` | **nenhum** | `DiversityEngine.selectBatch` | a última faixa tocada |
| **Tocar similar** (fila) | `recommendations(faixaAtual)` | **nenhum** | `uniqueSuggestions`: dedupe de gravação, corta indisponível, podcast e variante ruim | a faixa atual |
| **Estação** (`station/…`) | `recommendations(seed)` | **nenhum** | só `uniqueSuggestions` | a seed da estação |

### 3.1 Home

A Home não ranqueia nada. Ela consome `RemoteHomeFeed` (`YouTubeMusic.kt:850`) e monta a
página escolhendo prateleiras **por correspondência de palavra no título**, em seis idiomas
(`HomeScreen.kt:923-969`): "lançamento/release", "vídeo/clipe", "descoberta/para você",
"comunidade", e as três primeiras prateleiras do feed como preenchimento. A seção "para você"
até mistura mixes do YTM com a prateleira de descoberta (`HomeScreen.kt:947-959`), mas a
decisão é textual, não comportamental.

Mixes locais existem e são simples:
`MonthlyPlayStats` conta reproduções por mês em SharedPreferences (`HomePersonalization.kt:199-256`);
`rewindMix` pega o histórico antigo (`:251-256`); `buildListenAgain` mescla histórico local com
o histórico da conta, deduplicando por identidade de gravação (`ListenAgain.kt:11-29`).

Cache: `HomeFeedDiskCache` grava o feed em `cacheDir` por escopo de conta
(`HomePersonalization.kt:292-384`) para a abertura fria renderizar na hora.

### 3.2 Smart Radio

`RadioGenerator.generate` (`RadioGenerator.kt:21-72`):

1. filtra seeds válidas (`ytm:`, disponível, não-podcast), no máximo 5;
2. fan-out em paralelo de `youtube.recommendations(seedId)` com timeout de 6,5 s por seed;
3. interleave por posição entre as listas, para nenhuma seed dominar;
4. `UserTasteProfile.rankCandidates(...)` com `discoveryRatio` fixo por modo
   (`:74-79`): Favorites 0,20 · TrackSeed 0,45 · MultiSeed 0,55 · Discovery 0,85;
5. `DiversityEngine.selectBatch` filtra duplicata de gravação, artista bloqueado, variante
   de baixo valor e aplica cooldown de artista.

O ponto crítico está em `MusicModel.startSmartRadio` (`MusicModel.kt:2003-2035`): no caminho
normal o perfil vem de `listeningInsights.value`, que é um `StateFlow` com
`SharingStarted.WhileSubscribed(5_000)` e valor inicial `compute(emptyList())`
(`MusicModel.kt:1925-1935`). O único coletor desse fluxo em todo o app é a tela de
estatísticas (`ListeningInsightsScreen.kt:58`). Sem ela aberta, o valor é o perfil vazio.

### 3.3 Autoplay

`keepAutoplayFilled` (`Autoplay.kt:23-58`) observa `(playback, offlineOnly)` e só age quando:
já começou, está tocando, `repeat == Off` e a faixa atual é a última da fila (`:16-20`).
Aí busca `recommendations(faixaAtual)` com timeout de 8 s, tenta duas vezes com 1,5 s de
intervalo, e passa direto para `DiversityEngine.selectBatch` com
`recentHistory = history.asReversed()` e `limit = SIMILAR_BATCH = 8`.

Não há `UserTasteProfile` aqui. A única memória entre recargas é o histórico da fila, usado
para cooldown de artista e para não repetir faixa. Cada recarga é semeada pela **última**
faixa tocada — uma cadeia de Markov de primeira ordem.

### 3.4 Tocar similar e estações

`NowPlaying.kt:1870-1878`: `recommendations(faixaAtual)` + `uniqueSuggestions(...)` com
`limit = 8`. Sem perfil, sem cooldown de artista, sem filtro de variante.

`HomePersonalization.kt:575-585` (estação): `recommendations(seedTrack.id)` +
`uniqueSuggestions(limit = 19)`. A seed manual sempre sobrevive aos filtros; as sugestões
automáticas respeitam `disliked + earlySkipped`.

## 4. O perfil de gosto

`UserTasteProfile.compute` (`UserTasteProfile.kt:99-215`):

- **Decaimento exponencial duplo**, meia-vida de 7 dias (curto) e 180 dias (longo)
  (`:80-88`); `combined = curto × 0,55 + longo × 0,45` (`:173`, `:187`).
- **Peso por evento** fixo (`:91-97`): skip cedo −0,45; conclusão ≥ 0,80 com repetição 1,45;
  conclusão ≥ 0,80 1,05; ≥ 0,50 0,65; resto 0,25.
- **Boost de contexto** de 1,20 quando o bucket de 3 h da reprodução coincide com o bucket
  atual (`:148`) — aplicado só ao termo curto.
- Saída: `topArtists` (25), `topTracks` (40), `forgottenTrackIds` (15), contagem por bucket
  horário, streak e artistas descobertos (`:202-214`).

`rankCandidates` (`:221-265`) reduz tudo a dois sinais:

```
familiaridade = afinidade_do_artista / maior_afinidade      (0..1, 25 artistas no máximo)
novidade      = 0,15 se a faixa está no top-40, senão 1,0
score         = familiaridade × (1 − discoveryRatio) + novidade × discoveryRatio
```

Depois ordena e entrega a `DiversityEngine.selectBatch`. Como `sortedByDescending` é estável,
a ordem original do YTM só sobrevive como desempate entre escores idênticos.

## 5. Diversidade e identidade de gravação

`DiversityEngine` (`DiversityEngine.kt`):

- `normalizeText` / `foldAscii`: NFD, remove diacrítico, minúsculas, troca pontuação por espaço
  (`:26-33`);
- `primaryArtistKey`: primeiro artista antes de `feat./ft./part./e/and/y` (`:35-39`);
- `canonicalTrackKey` = `título|artista|versão` (`:43-47`), com `RecordingVersion` extraindo
  qualificadores de versão (ao vivo, acústico, remix, sped up…);
- `RecordingIdentitySet` deduplica por essa chave, não por `trackId`;
- cooldown de artista `DEFAULT_ARTIST_COOLDOWN = 4` (`:12`);
- `lowValueVariant`: karaokê, slowed, sped up, 8d, reverb, nightcore, playback (`:21-24`);
- `frozenHorizonTailStart` e `FROZEN_HORIZON_COUNT = 2` (`:13`, `:55-59`).

O `frozenHorizonTailStart` **não é chamado em nenhum lugar do app**. O horizonte congelado
existe como função e como comentário, não como comportamento: não há reescrita adaptativa da
fila futura. A única alteração de fila automática é o append no fim, em `Autoplay.kt`.

`TrackMatchingEngine` (`TrackMatchingEngine.kt`) é um resolvedor separado, usado para casar
referências externas (importação de Spotify, descoberta por IA, Last.fm, ListenBrainz) com a
gravação do YTM: título 0,60 + artista 0,30, bônus/penalidade por duração, penalidade de 0,45
para derivados indesejados, quatro faixas de confiança (`:78-137`). Não participa da
identidade usada no histórico.

## 6. Fontes de candidatos que já existem no cliente

`CatalogRepository` / `YouTubeMusic` expõem:

| método | origem | usado por |
|---|---|---|
| `recommendations(trackId)` | `related` do watch do InnerTube (`YouTubeMusic.kt:604-617`) | rádio, autoplay, similar, estação |
| `curatedRecommendations(seeds, …)` | 3 seeds + página de artista relacionado, com fan-out (`:631-680`) | descoberta |
| `relatedArtistsForTrack(trackId)` | artistas relacionados (`:619-629`) | páginas de artista |
| `homeFeed(params, cookie)` | home autenticada/anônima (`:233`, `:850`) | Home |
| `moodsAndGenres` / `genreTracks` | moods e gêneros (`:363`, `:380`) | grades de gênero |
| `searchTracks` | busca (`:121`) | busca e casamento |

`recommendations()` descarta a posição de cada item: devolve `List<Track>` já filtrada e
deduplicada por `videoId` (`YouTubeMusic.kt:608-611`). A informação de rank da fonte não
chega ao ranqueador.

## 7. Integrações externas presentes

- **Last.fm**: scrobbling (`LastFmScrobbler.kt`), só saída.
- **ListenBrainz**: cliente existe (`ListenBrainzClient.kt`); verificar escopo real de uso em
  [07-data-sources-and-apis.md](07-data-sources-and-apis.md).
- **MusicBrainz**: metadados (`MusicBrainz.kt`).
- **Gemini**: consultas de descoberta textual (`AiDiscovery.kt`), resolvidas por busca no YTM
  com `TrackMatchingEngine`.
- **SyncController/SyncRemote**: espelha playlists e histórico para o YouTube Music, quando
  você está autenticado. Não é infraestrutura própria.

## 8. Onde o motor encosta na reprodução

O motor **nunca** bloqueia o play. `startSmartRadio` gera a fila antes de chamar `playFrom`;
se a geração falhar, `onComplete(0)` e a reprodução atual continua. O autoplay só age quando
a fila termina e ainda tem a faixa atual tocando. `WavePlaybackRuntime.kt:381-393` liga e
desliga o job conforme o modo offline.

## 9. Diagrama de dependências

```mermaid
flowchart TD
  EV[(play_events)] --> UTP[UserTasteProfile.compute]
  EV --> INS[ListeningInsightsScreen]
  UTP -->|WhileSubscribed 5s, valor inicial VAZIO| MEM[MusicModel.listeningInsights]
  MEM -->|.value no caminho normal| SR[startSmartRadio]
  SR --> RG[RadioGenerator.generate]
  RG -->|recommendations x N seeds| YTM[(InnerTube related)]
  RG --> UTP2[rankCandidates]
  UTP2 --> DE[DiversityEngine.selectBatch]
  DE --> Q[Playback.queue]
  Q --> AP[keepAutoplayFilled]
  AP -->|recommendations 1 seed| YTM
  AP --> DE
  Q --> NP[NowPlaying: tocar similar]
  NP -->|recommendations| YTM
  NP --> US[uniqueSuggestions]
  US --> Q
  HF[(homeFeed)] --> HOME[Home: prateleiras por palavra-chave]
  HOME --> Q
```

O desenho tem três consequências estruturais que o resto da investigação assume como ponto
de partida:

1. **uma fonte de sinal** (`play_events`) para cinco superfícies com objetivos diferentes;
2. **quatro ranqueadores** onde deveria haver um, e só um deles olha para o gosto;
3. **um perfil que pode estar vazio** justamente na chamada que mais precisa dele.
