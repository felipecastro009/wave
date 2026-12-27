# 13 — Identidade musical: o que é "a mesma faixa" para um player de YouTube Music

Análise do problema de identidade de gravação no Wave, do que o código atual faz, de onde ele erra
(com `arquivo:linha`) e de qual é a identidade canônica mínima que resolve os quatro requisitos:
compartilhar aprendizado entre uploads da mesma gravação, não recomendar outro upload de uma faixa
rejeitada, não fundir versões artisticamente diferentes e não criar falso positivo.

Fontes de código lidas nesta sessão: `TrackMatchingEngine.kt` (181 linhas), `RecordingVersion.kt`
(264 linhas), `DiversityEngine.kt` (130 linhas), `Catalog.kt`, `MusicModel.kt`,
`UserTasteProfile.kt`, `LocalLibrary.kt`, `LocalAudioIndex.kt`, `MusicBrainz.kt`.

## Veredito antecipado

O problema é real e vale resolver. **Mas a resposta não é um dado novo — é corrigir a chave que já
existe.** O erro mais grave do código atual não está na lógica de versões, que é boa; está numa
assimetria de normalização que faz o modelo de gosto **ignorar silenciosamente todo artista com
acento**. Num app brasileiro, isso é a maior parte do catálogo.

Segundo erro, também grave: o `descurtir` é gravado por `videoId`, então rejeitar uma faixa não
suprime nenhum dos outros uploads dela. É exatamente o requisito que o briefing pede e o código
falha.

## 1. O problema, concretamente

A mesma gravação existe, no YouTube Music, como pelo menos:

| Forma | Exemplo de título | É a mesma gravação? |
|---|---|---|
| Official Audio | `Song` | sim |
| Official Music Video | `Song (Official Video)` | sim |
| Lyric video | `Song (Lyric Video)` | sim |
| Upload de fã / tópico automático | `Song` em canal "Artista - Topic" | sim |
| Remaster | `Song (Remastered 2011)` | **sim** — mesmo registro, outra masterização |
| Deluxe / reedição | `Song (Deluxe Edition)` | **sim** |
| Ao vivo | `Song (Ao Vivo)` | **não** |
| Acústico | `Song (Acústico)` | **não** |
| Remix | `Song (Remix)` / `Song (DJ X Remix)` | **não** |
| Cover | `Song - Cover by Y` | **não** |
| Sped up / slowed / nightcore | `Song (Sped Up)` | **não** (e é lixo, não música) |

A distinção que importa: **remaster e deluxe são a mesma gravação; ao vivo, acústico e remix não
são.** O `parseTitle` atual acerta os dois lados das pontas (junção de editorial, separação de
ao vivo) e erra o meio (remaster e deluxe ficam de fora da fusão).

## 2. O que o código atual faz

A cadeia é: `Track` (só metadados de texto) → `recordingKeys` → `DiversityEngine.canonicalTrackKey`
→ `RecordingIdentitySet` / `sameRecording` → `DiversityEngine.selectBatch`.

- `Catalog.kt:22-27` — `Track(id, title, record, seconds, artists, artwork, available, isPodcast)`.
  **Não existe campo de ISRC, MBID, ano, faixa ou número de catálogo.** Toda identidade é textual.
- `RecordingVersion.kt:7-31` — o vocabulário de marcadores: separadores de bracket e travessão,
  `markerRegex` com ao vivo/acústico/instrumental/playback/remaster/remix, `editorialPhrases`
  (`official audio`, `official music video`, `clipe oficial`…), `stopWords`, `edgeConnectors`.
- `RecordingVersion.kt:51-62` — `recordingKeys` devolve `(title, artist, version)`; `artist` é
  `credits.sorted().joinToString("+")` (linha 59).
- `RecordingVersion.kt:70-75` — `sameRecording` compara `canonicalTrackKey` e, se as duas durações
  forem conhecidas, exige `|Δ| ≤ 3 s` (`RECORDING_DURATION_TOLERANCE_SECONDS`, linha 37).
- `RecordingVersion.kt:82-90` — `RecordingIdentitySet` guarda ids e chaves; **ignora duração**.
- `DiversityEngine.kt:43-47` — `canonicalTrackKey = "title|artist|version"`, com fallback para
  `track.id` quando título ou artista estão em branco.
- `DiversityEngine.kt:61-127` — `selectBatch`: cooldown de artista (`DEFAULT_ARTIST_COOLDOWN = 4`),
  filtro de variante de baixo valor, e `identity.add(track)` para deduplicar.

## 3. O que o código acerta

Vale registrar, porque a tentação é reescrever o que já está bom.

1. **`editorialPhrases` (`RecordingVersion.kt:19-22`)** resolve o caso mais comum e mais valioso:
   Official Audio ≠ Official Video ≠ Lyric Video ≠ Clipe Oficial, todos colapsam no mesmo título base.
   É o que faz "Official Audio" e "Official Video" serem a mesma faixa. A maioria dos players não faz
   isso.
2. **Marcadores só em contexto (`RecordingVersion.kt:5-6, 97-106`)** — `Live` só conta como versão
   se vier entre parênteses/colchetes, depois de travessão, ou como sufixo claro. "Live and Let Die"
   não vira ao vivo. Essa é a decisão de projeto mais importante do arquivo e está certa.
3. **Discriminação ao vivo vs acústico vs remix vs instrumental (`RecordingVersion.kt:179-187`)** —
   quatro classes separadas. Fundir ao vivo com estúdio seria o erro oposto.
4. **Créditos brasileiros (`RecordingVersion.kt:9-12, 259-263`)** — `part.`, `participação`, `&`,
   `feat.`, `ft.`, e ainda `e`/`and`/`y` como separador. Cobre o caso `Part.` do sertanejo, que é
   exatamente onde matchers genéricos quebram.
5. **Verificação secundária de duração em `sameRecording` (`RecordingVersion.kt:70-75`)** — duração
   desconhecida nunca bloqueia o match; conhecida, precisa concordar em ±3 s. Conservador no lugar
   certo.
6. **Escape hatch de variante (`DiversityEngine.kt:73, 93`)** — se a semente já é sped up/nightcore,
   as variantes de baixo valor não são filtradas. Quem está ouvindo o meme continua ouvindo o meme.
7. **`isLowValueVariant` (`DiversityEngine.kt:21-24`)** cobre karaoke, slowed, sped up, 8d, reverb,
   nightcore, chipmunk, backing track.
8. **O caminho `confirmedRecordingNovelty` (`UserTasteProfile.kt:236-249`)** usa `RecordingKeys` como
   chave de mapa e aplica a tolerância de duração. Quando ligado, essa parte está correta.

## 4. Onde o código erra

### 4.1 O erro mais grave — `artistKey` sem dobra de acento zera a familiaridade

`MusicModel.kt:1652-1654` grava o evento de escuta com:

```kotlin
val artistKey = (outcome.track.artists.firstOrNull()?.ifBlank { outcome.track.artistLabel }
    ?: outcome.track.artistLabel).trim().lowercase()
```

`String.lowercase()` e mais nada. Sem NFD, sem remoção de diacríticos, sem normalização de
pontuação.

`UserTasteProfile.kt:252-253` consulta o perfil com uma chave **diferente**:

```kotlin
val key = DiversityEngine.primaryArtistKey(track)
val familiarity = ((artistScore[key] ?: 0f) / maxArtist).coerceIn(0f, 1f)
```

E `DiversityEngine.primaryArtistKey` (`DiversityEngine.kt:35-39`) passa por `foldAscii`
(NFD + remoção de `\p{InCombiningDiacriticalMarks}`) e `normalizeText`.

Resultado: `"Marília Mendonça"` é **gravada** como `marília mendonça` e **lida** como
`marilia mendonca`. As duas strings nunca casam. `artistScore[key]` devolve `null`, `familiarity`
vira `0f`, e o termo de familiaridade de `rankCandidates` é zero para **todo artista com acento**.

Não é um caso de borda. "Legião Urbana", "Marília Mendonça", "Henrique & Juliano" (o `&` também
diverge), "Djavan" (esse passa), "Cássia Eller", "Emicida" (passa), "Nação Zumbi", "Coração
Selvagem". Em música brasileira, o acento é a regra, não a exceção.

O mesmo padrão aparece em `MusicModel.kt:1590`, na gravação do `descurtir`:

```kotlin
val artistKey = (track.artists.firstOrNull()?.ifBlank { track.artistLabel } ?: track.artistLabel).trim().lowercase()
```

Duas expressões equivalentes, copiadas em dois lugares, ambas divergentes da função que faz a
leitura. **A correção é uma linha em dois lugares: usar `DiversityEngine.primaryArtistKey(track)`.**

### 4.2 `descurtir` é gravado por `videoId`, então não generaliza

`MusicModel.kt:1589-1596`:

```kotlin
val currentlyDisliked = track.id in dislikedTrackIds.value
...
library.upsertFeedback(TrackFeedbackRow(track.id, artistKey, "DISLIKED", System.currentTimeMillis()))
```

`LocalLibrary.kt:67-72` — `TrackFeedbackRow` tem `@PrimaryKey val trackId: String`, e o
`trackId` é o `videoId` do YouTube (`Track.id`). `LocalLibrary.kt:199-200` devolve só `trackId`.

`DiversityEngine.kt:90` filtra com `if (track.id in dislikedIds || track.id in earlySkippedIds)`.

Consequência direta: o usuário descurte `Song (Official Video)`; a próxima rádio traz
`Song (Official Audio)` — outro `videoId`, mesma gravação — e ela toca normalmente. **O código tem
toda a maquinaria de identidade de gravação e não a usa no ponto onde ela mais importa.**

O mesmo vale para `sessionEarlySkippedIds` (`MusicModel.kt:1637-1639`), que também guarda
`outcome.track.id`. Pular cedo uma faixa não impede que o outro upload dela volte na mesma sessão.

### 4.3 `TrackFeedbackRow.artistKey` é escrita e nunca lida

`LocalLibrary.kt:67-72` tem a coluna `artistKey`, preenchida em `MusicModel.kt:1591`, e nenhuma
consulta a consome — `dislikedTrackIds()` (`LocalLibrary.kt:199-200`) projeta apenas `trackId`. A
coluna é dado morto. Ou passa a alimentar a propagação para o artista, ou sai do schema.

### 4.4 `credits.sorted()` funde demais o artista da identidade

`RecordingVersion.kt:59` — `artist = credits.sorted().joinToString("+")`.

Dois uploads da mesma gravação, um deles creditando o feat. no título e o outro não, produzem
`anitta` vs `anitta+mc+kevin` — chaves canônicas diferentes — e deixam de ser reconhecidos como a
mesma gravação. Como `parseTitle` já remove `feat.`/`part.` do título, a assimetria sobra toda no
artista.

Isto é um falso negativo (deixa de fundir), que é o erro seguro. Mas é falso negativo gratuito: o
`primaryArtistKey` (`DiversityEngine.kt:35-39`) já faz a coisa certa pegando só o primeiro crédito.

### 4.5 Remaster e deluxe não fundem — e deveriam

`RecordingVersion.kt:179-187` mapeia `remaster`, `remastered`, `remasterizado` para o tipo
`"remaster"`, e `RecordingVersion.kt:189-199` guarda o qualificador junto:

- `Song (Remastered 2011)` → versão `"remaster:2011"`
- `Song (Remastered)` → versão `"remaster"` (qualificador vazio)
- `Song` → versão `""`

Três chaves canônicas distintas para **uma** gravação. Segundo a semântica que o próprio briefing
adota, remaster é outra *release* do mesmo *recording* — a interpretação é a mesma. O mesmo acontece
com `Deluxe`, que nem entra em `markerRegex` (`RecordingVersion.kt:13-16`) e portanto fica no título:
`Song (Deluxe)` ≠ `Song`.

O efeito prático não é enorme (perde-se aprendizado entre uploads), mas é perda pura, sem
contrapartida de segurança.

### 4.6 `RecordingIdentitySet` ignora duração; `sameRecording` não

`RecordingVersion.kt:82-90`: `add` só consulta `ids` e `keys`. `sameRecording`
(`RecordingVersion.kt:70-75`) exige `|Δ| ≤ 3 s` quando as duas durações são conhecidas.

Duas funções que dizem responder à mesma pergunta ("é a mesma gravação?") com critérios diferentes.
`selectBatch` usa a frouxa. Duas faixas distintas com o mesmo título do mesmo artista — `Interlúdio`,
`Intro`, `Abertura`, nomes genéricos de álbum conceitual — são tratadas como uma só e a segunda é
descartada da rádio. É falso positivo de dedupe, e não há teste que o pegue porque é silencioso.

A correção não é simplesmente adicionar duração a `RecordingIdentitySet`; é decidir uma regra e usá-la
nos dois lugares. Ver §6.

### 4.7 Custo por chamada

`recordingKeys(track)` roda `parseTitle` com pelo menos seis varreduras de regex sobre o título e
mais `parseVersionSegment` sobre o nome do álbum (`RecordingVersion.kt:51-62`). `selectBatch` chama
`canonicalTrackKey` para **cada candidato** (`DiversityEngine.kt:94` → `43-47`), sem cache por
`track.id`. `UserTasteProfile.rankCandidates` faz o mesmo em `knownAlternates`
(`UserTasteProfile.kt:244-249`). Com 5 sementes × `recommendations()` e ~200 candidatos, são
centenas de reparse por atualização de rádio.

Não é o problema número um, mas é gratuito de resolver: um `LruCache<String, RecordingKeys>` de 4.096
entradas por `track.id`. `Track` é imutável e o `id` é estável, então a chave é segura.

## 5. Que dado de identidade existe de verdade

### ISRC do YouTube Music — **não** existe no caminho do app

Verificado por varredura: `/isrc/i` em `app/src/main/java/` só encontra

- `AudioSourceArchitecture.kt:47` — `val supportsIsrc: Boolean = false`
- `NativeAudioSources.kt:58, 121, 207` e `QobuzAddonSource.kt:301` — todas `supportsIsrc = false`
- `LocalAudioIndex.kt:38` — `val isrc: String? = null`, vindo do scanner local
- `MusicBrainz.kt:104` — `isrcs` está na allowlist de `inc=`
- `AddonContracts.kt:51` — `"isrc"` como nome de capacidade permitida

`Track` (`Catalog.kt:22-27`) não tem campo de ISRC, e nenhum parser do YTM o produz. Ou seja:
**no fluxo do YouTube Music, o Wave está em zero identificadores.** O ISRC só aparece em arquivos
locais, e mesmo assim de forma não confiável — `docs/PROJECT.md:857` já registra que "o MediaStore
não expõe ISRC/album artist de forma pública confiável".

### MusicBrainz Recording ID / Work ID — disponível, mas com cobertura não medida

`MusicBrainz.kt` já implementa o cliente completo com `inc=isrcs`, gate de 1 req/s e `User-Agent`
obrigatório. Um MBID de *Recording* resolveria título/artista, que é justamente onde a chave textual
falha (grafias diferentes, traduções, `feat.` inconsistente).

Dois cuidados:

- **`Work` não serve.** Work é a composição; Recording é a execução. Usar Work fundiria estúdio e ao
  vivo — exatamente o que o briefing proíbe. Use Recording.
- **Cobertura não verificada.** Não medi quantos dos uploads brasileiros que o Wave toca existem no
  MusicBrainz. Sem essa medição, MBID é enriquecimento opcional, não fundação.

### AcoustID / Chromaprint — só para arquivos locais, e com um problema de chave

`https://acoustid.org/webservice` (consultado nesta sessão): "This service is provided for free for
non-commercial use only", limite de "3 requests per second per user", chave de API obrigatória. O
Wave é gratuito e sem receita — se encaixa hoje, mas deixa de se encaixar no dia em que houver
qualquer monetização.

`acoustid/chromaprint` é LGPL-2.1+ (o `LICENSE` do GitHub vem como `NOASSERTION`, mas o README
avisa que a build com FFTW torna o binário GPL — use KissFFT, que é permissivo). Não há build
Android oficial; exige porte NDK.

E o problema prático que ninguém menciona: **a chave de API teria que viajar no cliente**, num
repositório público, por ser GPL. Isso é aceito na prática por clientes FOSS do AcoustID, mas
significa que todos os installs compartilham a mesma cota de 3 req/s. É uma decisão de produto, não
técnica. Além disso, fingerprint só funciona sobre arquivo que você tem — volta para o mesmo
subconjunto pequeno do documento 12.

## 6. A identidade canônica mínima

Proposta em três níveis, com uma regra assimétrica: **sinais positivos fundem no nível estrito,
sinais negativos fundem no nível frouxo.** Um falso positivo no nível frouxo custa uma faixa
suprimida; um falso positivo no nível estrito recomendaria a coisa errada. A assimetria enviesa o
sistema para o lado seguro.

### L1 — `RecordingKey` (estrito; estatística e novidade)

```
primaryArtistKey | titleKey | versionClass
```

- **`primaryArtistKey`** — `DiversityEngine.primaryArtistKey` como já existe: primeiro crédito, dobra
  de acento, pontuação fora. **Não** use `credits.sorted()`. Corrige §4.4.
- **`titleKey`** — `recordingKeys(track).title` como já existe: editorial, feat. e parênteses não
  versionais removidos. Está bom.
- **`versionClass`** — enum fechado, **sem qualificador**:
  `STUDIO | LIVE | ACOUSTIC | INSTRUMENTAL | REMIX | OTHER`.
  - `STUDIO` é o padrão, incluindo **remaster e deluxe**. Um remaster é a mesma interpretação; a
    masterização é atributo da release, não da gravação. Corrige §4.5.
  - `REMIX` mantém o produtor como atributo separado, nunca na chave.
  - Qualquer coisa que não se encaixe cai em `OTHER`, que nunca funde com `STUDIO`.
- **Duração não entra na chave.** Entra como *guarda*: se as duas durações são conhecidas e
  `|Δ| > 3 s` **e** as duas são `STUDIO`, então não são a mesma gravação — são edições diferentes
  (radio edit vs álbum). Isso unifica §4.6: a mesma regra vale em `sameRecording` e em
  `RecordingIdentitySet`, e a duração vira desempate, não parte da chave.
- **Guarda de vacuidade:** se `titleKey` ou `primaryArtistKey` vierem vazios, ou o título não tiver
  nenhum token com mais de um caractere, a identidade é `track.id`. Nada funde. É o comportamento que
  `canonicalTrackKey` já tem (`DiversityEngine.kt:45`) e deve ser mantido.

### L2 — `WorkKey` (frouxo; só supressão)

```
primaryArtistKey | titleKey
```

Sem `versionClass`. Usado **exclusivamente** para propagar `DISLIKED` e `skippedEarly` para os
outros uploads e as outras versões da mesma faixa. Nunca para preferência positiva, nunca para
novidade, nunca para deduplicar a fila.

Isto resolve o requisito "não recomendar outro upload de uma faixa rejeitada" sem violar "não fundir
versões artisticamente diferentes": rejeitar `Song (Ao Vivo)` suprime `Song` no rádio, mas não faz
`Song (Ao Vivo)` contar como conhecida para fins de novidade nem apaga o aprendizado positivo.

### L3 — `ArtistKey`

Já existe (`DiversityEngine.primaryArtistKey`), já é usado no cooldown de 4 (`DiversityEngine.kt:12,
79-92`) e em `excludedArtistKeys` (`DiversityEngine.kt:92`). Não mudar. Só passar a ser a **única**
função de normalização de artista no código — hoje há três implementações, duas erradas (§4.1).

### Quando houver identificador externo

`L1` deixa de ser texto puro e passa a ser `isrc` ou `mbid` **quando existir**, com o texto como
chave de resolução e reconciliação. Não mude nada hoje para isso; só não vede o caminho. O lugar
natural é um `val identity: String` em `Track` preenchido na origem, ou um `Map<String, String>` de
`track.id → L1` na biblioteca local.

## 7. O que fazer, em ordem de retorno por linha

1. **`MusicModel.kt:1590` e `MusicModel.kt:1652-1654`: trocar `.trim().lowercase()` por
   `DiversityEngine.primaryArtistKey(track)`.** Uma função, dois sítios. Conserta a familiaridade de
   todo artista acentuado. É a maior correção do motor por menor custo, e ela não tem nada de
   exótico — é a mesma normalização que o resto do app já usa.
2. **Trocar `dislikedIds`/`earlySkippedIds` de `videoId` para `L2 WorkKey`** em `LocalLibrary.kt`
   (coluna nova, migração) e em `DiversityEngine.kt:90`. Resolve o requisito que hoje falha.
3. **Colapsar remaster/deluxe em `STUDIO`** em `RecordingVersion.kt:179-187, 189-199`, e remover
   `version` do qualificador. Ganho de fusão sem risco.
4. **Trocar `credits.sorted()` por `primaryArtistKey`** em `RecordingVersion.kt:59`. Corrige §4.4.
5. **Unificar a regra de duração** entre `sameRecording` e `RecordingIdentitySet`
   (`RecordingVersion.kt:70-75, 82-90`).
6. **Cache de `RecordingKeys` por `track.id`.**
7. Depois de 1–6 estabilizados: medir cobertura do MusicBrainz sobre 200 faixas reais do histórico do
   Felipe e só então decidir se vale a consulta. Sem essa medição, não implemente.

Nenhum desses itens precisa de modelo, de download, de NDK ou de rede. Os cinco primeiros são
edições de poucas linhas em três arquivos que já existem e já têm teste (`AddonContractsTest`,
testes de versão de `LocalAudioMatcher` citados em `docs/PROJECT.md:927`).

## 8. O que NÃO fazer

- **Não adicione AcoustID.** O custo (porte NDK do Chromaprint, chave de API pública, cota
  compartilhada, só arquivos locais) é maior que o benefício, e o problema de acento se resolve com
  uma chamada de função.
- **Não use `Work` do MusicBrainz como identidade de recomendação.** Funde ao vivo com estúdio.
- **Não faça do título normalizado a única identidade.** Já é a única hoje por falta de opção; o
  remendo certo é a assimetria L1/L2, não mais heurística de string.
- **Não adote o `confirmedRecordingNovelty` como padrão** antes de corrigir 1–5. Ele depende de
  `RecordingKeys` concordar consigo mesmo em dois caminhos, e hoje ela não concorda (§4.6).
