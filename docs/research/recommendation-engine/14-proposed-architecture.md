# Arquitetura proposta

## A decisão em uma frase

**Um motor local, cinco políticas finas por superfície, nenhum servidor.** O Wave não tem
problema de escala; tem problema de arquitetura — quatro ranqueadores onde deveria haver um, e
um perfil que pode chegar vazio.

## 1. Princípio

O erro da hipótese arquitetural do prompt original — `RecommendationEngine` com dezesseis
subcomponentes — é tratar como sistema o que é uma função. Com um usuário, um catálogo acessado
por rede e nenhum treinamento offline, o motor inteiro cabe em três responsabilidades:

1. **Medir** o que aconteceu (evento confiável, com motivo de encerramento e origem).
2. **Pontuar** candidatos (uma função de escore, com pesos por superfície).
3. **Selecionar** respeitando restrições (identidade, cooldown, horizonte congelado).

Candidate generation, fusion, explanation, evaluator e cache são consequências, não componentes
com vida própria. Abstração só onde há uma segunda implementação real.

## 2. Diagrama

```mermaid
flowchart TD
  subgraph Sinal
    P[Playback] --> T[ListeningSessionTracker<br/>+ endReason + origin + sessionId]
    T --> E[(play_events)]
    E --> P2[ProfileStore<br/>incremental, versão]
  end

  subgraph Motor
    P2 --> S[Scorer<br/>features locais]
    S --> R[Selector<br/>identidade + cooldown + horizonte]
    R --> Q[QueuePlanner]
  end

  subgraph Candidatos
    Y[YTM related<br/>com rank preservado] --> C
    H[Histórico próprio<br/>coocorrência] --> C
    F[Favoritos / esquecidos / novidades] --> C
    C[CandidateSet]
  end

  C --> S
  Q --> Fila[Playback.queue]
  Fila --> P

  POL[SurfacePolicy<br/>radio · autoplay · similar · home · estação] -.pesos e mistura.-> S
  POL -.limites.-> R
```

## 3. As três peças

### 3.1 Perfil: incremental, com versão

O que existe hoje recalcula tudo a cada emissão (`MusicModel.kt:1926-1934`). Proposta mínima:

```kotlin
internal data class TasteProfile(
    val version: Long,
    val artistes: Map<String, ArtistAffinity>,   // chave canônica normalizada
    val tracks: Map<String, TrackAffinity>,      // chave de gravação canônica
    val hours: IntArray,                         // 8 buckets
    val computedAtMs: Long
)

internal interface ProfileStore {
    /** Atualiza só com o evento novo; nunca varre a tabela inteira. */
    suspend fun apply(event: PlayEventRow): TasteProfile
    /** Reconstrução completa, usada em migração e em "limpar perfil". */
    suspend fun rebuild(): TasteProfile
    val profile: StateFlow<TasteProfile>
}
```

Duas exigências que resolvem A1 e A5 sem inventar nada:

- **`StateFlow` sem `WhileSubscribed`**, ou com valor inicial hidratado do banco. O perfil não
  pode depender de uma tela estar aberta.
- **Sem corte em 25.** O perfil guarda todos os artistas; o que precisa de limite é a lista
  exibida na tela de estatísticas, não a usada no escore.

Mantenha a chave de decaimento duplo: ela está certa. O que muda é a chave (gravação canônica,
não `trackId`) e o peso (ver 3.3).

### 3.2 Escore: features explícitas, não fórmula única

```kotlin
internal data class Candidate(
    val track: Track,
    val recordingKey: String,
    val source: CandidateSource,
    val sourceRank: Int?,          // posição original na fonte; hoje é descartada (H12)
    val artistKey: String
)

internal interface Feature {
    val id: String
    /** -1..1, já normalizado. */
    fun value(c: Candidate, ctx: RankingContext): Float
}

internal data class RankingContext(
    val profile: TasteProfile,
    val session: SessionState,
    val nowMs: Long,
    val hourBucket: Int,
    val disliked: Set<String>,
    val blockedArtists: Set<String>,
    val recentPlays: List<String>
)
```

Features que valem existir — nenhuma a mais:

| feature | fonte | por que |
|---|---|---|
| `affinityLong` | perfil (180 d) | identidade musical durável |
| `affinityShort` | perfil (7 d) | fase atual |
| `sessionAffinity` | últimos N eventos | desenho razoável, **ganho não demonstrado** (16 §E3) |
| `saturation` | contagem em janela curta | separa "gostei" de "ouvi demais" (E3) |
| `novelty` | nunca ouvi (tabela, não top-40) | exploração informada |
| `recency` | dias desde a última vez | evita reexposição imediata |
| `sourceRank` | rank do YTM | sinal de graça, hoje jogado fora |
| `cooccurrence` | histórico próprio | item-to-item sem base de usuários |
| `explicit` | favorito, download, playlist | rótulo forte |

Nove features. `contextBoost` de 1,20 e `eventWeight` fixo saem da fórmula e viram peso
ajustável — mas **constantes nesta fase**, sem aprendizado online. O experimento não sustenta
mais que isso.

### 3.3 Seleção: o que já funciona, com o horizonte que foi prometido

`DiversityEngine.selectBatch` está correto e deve ser mantido como está: identidade de
gravação, cooldown, variantes de baixo valor, fallback de artista. Duas adições:

1. **~~horizonte congelado~~ implementado de verdade.** `frozenHorizonTailStart` existe e não é
   chamado. Ligar significa: quando uma rejeição chega, só é permitido reescrever a fila a
   partir de `currentIndex + 1 + 2`. As duas próximas faixas nunca mudam — o que o comentário
   do código já promete e o comportamento não cumpre.
2. **Ações de rejeição com escopo limitado.** Rejeitar uma faixa remove os candidatos *daquele
   artista* da parte reescrevível, não o artista inteiro: saturação momentânea não é banimento.

## 4. Políticas por superfície (em vez de quatro ranqueadores)

```kotlin
internal data class SurfacePolicy(
    val id: String,
    val discovery: ClosedFloatingPointRange<Float>,  // faixa permitida de novidade
    val sessionWeight: Float,                        // 0 = ignora sessão
    val sourceMix: Map<CandidateSource, Float>,
    val maxArtistShare: Float,                       // por 20 faixas
    val writesQueue: Boolean                         // Home não escreve fila
)

internal val Policies = listOf(
    // Os quatro modos do Smart Radio existentes, preservados como estão hoje:
    SurfacePolicy("radio.favorites", 0.20f..0.20f, 0.25f, mixOf(YTM to .9f, HISTORY to .1f), 0.25f, true),
    SurfacePolicy("radio.track_seed",0.45f..0.45f, 0.30f, mixOf(YTM to .9f, HISTORY to .1f), 0.25f, true),
    SurfacePolicy("radio.multi_seed",0.55f..0.55f, 0.30f, mixOf(YTM to .8f, HISTORY to .2f), 0.25f, true),
    SurfacePolicy("radio.discovery", 0.85f..0.85f, 0.15f, mixOf(YTM to 1f),                  0.20f, true),
    SurfacePolicy("autoplay",        0.15f..0.45f, 0.35f, mixOf(YTM to .7f, HISTORY to .3f), 0.25f, true),
    SurfacePolicy("play_similar",    0.10f..0.30f, 0.20f, mixOf(YTM to 1f),                  0.40f, true),
    SurfacePolicy("station",         0.30f..0.70f, 0.25f, mixOf(YTM to .9f, HISTORY to .1f), 0.25f, true),
    SurfacePolicy("home",            0.25f..0.55f, 0.00f, mixOf(YTM to .5f, HISTORY to .5f), 0.20f, false)
)
```

Isso resolve H1, H2 e a divergência entre superfícies com **um** ranqueador e uma linha de
configuração por modo. Duas correções em relação à primeira versão desta tabela: os quatro modos
do Smart Radio entram como políticas explícitas com o valor que já usam hoje (0,20 e 0,85
inclusive), porque uma faixa única de rádio os quebraria; e a faixa `min..max` só tem efeito nos
modos adaptativos, onde o valor é escolhido em tempo de execução. Note o que a tabela faz: o autoplay passa a olhar o gosto, o "tocar similar"
passa a ter cooldown, e a Home passa a ter uma política declarada em vez de palavras-chave.

### Sobre a Home

A Home hoje escolhe prateleiras por correspondência de texto no título
(`HomeScreen.kt:923-969`). Isso não é personalização; é tradução. Proposta: manter o feed
remoto como fonte de *conteúdo* e aplicar a política `home` apenas para **ordenar dentro das
prateleiras** e para **escolher quais prateleiras vêm primeiro**, com o mesmo escore. Custo
baixo, efeito visível, e sem inventar seções que o catálogo não sustenta.

## 5. Sessão

```kotlin
internal data class SessionState(
    val id: String,
    val startedAtMs: Long,
    val recent: List<PlayEventRow>,      // últimos 20
    val anchors: List<String>,           // sementes explícitas da sessão
    val artistMix: Map<String, Float>,   // não usar gênero: o `related` não devolve gênero por faixa
    val driftDetected: Boolean
)
```

- `recent` alimenta `sessionAffinity`.
- `anchors` é a âncora que o autoplay não tem (H13): a recarga continua preferindo candidatos
  coerentes com a **semente da sessão**, não só com a última faixa. Sem isso, cada recarga é um
  passo de um passeio aleatório.
- `driftDetected` quando a distribuição dos últimos 5 eventos diverge da dos 20 anteriores. Não
  muda o perfil longo (uma sessão atípica não pode contaminar meses), mas muda o peso relativo
  de `sessionAffinity` e `affinityLong`.

O perfil de longo prazo só recebe eventos de sessões que não foram marcadas como atípicas
*e* que passaram do mínimo de eventos. Uma sessão gospel de três faixas no meio de um mês de
rock não deve mexer na meia-vida de 180 dias.

## 6. Identidade

Duas chaves, com papéis distintos e sem ambiguidade:

- `recordingKey` — `título normalizado | artista normalizado | versão`, já implementada em
  `DiversityEngine.canonicalTrackKey`. Usada para **aprender** e **deduplicar**.
- `trackId` — usada para **reproduzir**.

Hoje o perfil usa `trackId` (H11): a mesma gravação em dois uploads divide a afinidade e passa
duas vezes pela checagem de novidade. Trocar a chave do perfil é uma mudança de poucas linhas
com efeito amplo.

`TrackMatchingEngine` continua com o papel dele — casar referência externa com gravação do YTM —
e não deve ser reaproveitado como identidade de histórico: são problemas diferentes.

## 7. O que sai

Remover é tão importante quanto adicionar:

| item | destino |
|---|---|
| `frozenHorizonTailStart` como código morto | ligar ou apagar — recomendo ligar |
| `hourBucket` gravado e recalculado | apagar a coluna na próxima migração |
| `MonthlyPlayStats` em SharedPreferences | substituir por consulta a `play_events` |
| `_insightPeriod` acoplado ao perfil do motor | desacoplar (H6) |
| `confirmedRecordingNovelty` só em build privado | decidir: entra ou morre |
| `AiDiscovery` como caminho de descoberta | manter experimental, atrás de flag |

## 8. O que **não** entra nesta arquitetura, e por quê

- **Collaborative filtering, ALS, BPR, two-tower, SASRec**: exigem matriz usuário-item. Com um
  usuário não existe matriz. Ver [05](05-state-of-the-art.md).
- **Grafo dedicado (Neo4j e afins)**: coocorrência de um usuário cabe em duas tabelas SQL. Ver
  [10](10-music-graph.md).
- **Bandit sobre faixas individuais**: sem impressão registrada (L1), o braço nunca é observado
  quando não escolhido. Ver [11](11-adaptive-learning.md).
- **Embeddings acústicos no aparelho**: licença e custo. Ver [12](12-audio-embeddings.md).
- **LLM como ranqueador**: latência, custo, não determinismo e ausência de evidência
  comparativa. Pode continuar como ferramenta de *descoberta* textual, que é o que `AiDiscovery`
  já faz.

## 9. App ou back-end? — a decisão

**No app.** Não é preferência ideológica; é o que os números e as restrições dizem.

### Por que não back-end

1. **Não existe servidor hoje.** `SyncRemote` fala com o InnerTube do YouTube Music
   (`SyncRemote.kt`), não com infraestrutura própria. "Back-end" aqui significa construir e
   operar algo que ainda não existe.
2. **O que só um back-end faz é justamente o que não serve.** O ganho exclusivo de servidor é
   coocorrência entre pessoas. Com uma base de usuários pequena, CF é ruído; com uma base
   grande, exige coletar histórico individual — o oposto da promessa do app.
3. **Custo por usuário sem receita.** O projeto é gratuito e GPLv3. Qualquer servidor é custo
   recorrente pago por uma pessoa, com obrigação de disponibilidade.
4. **O experimento não apoia a ideia de que escala ajudaria.** Tudo o que ele mede de ganho
   acontece no aparelho, sobre os eventos daquele aparelho. A atribuição inicial à memória de
   sessão foi refutada pela ablação ([16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado)),
   e o ponto sobre servidor não depende dela: nenhuma das iniciativas locais da matriz precisa de
   servidor, com ou sem sessão.
5. **Privacidade é diferencial de produto.** Um app que declara "sem rastreador" e manda
   histórico para um servidor perde a única vantagem que os clientes alternativos ainda têm
   sobre os grandes.

### Onde um serviço opcional ainda faria sentido

Um único caso, e não agora: **cache de metadados/embeddings pré-calculados do catálogo**, sem
nada de usuário. Seria um CDN de arquivos estáticos, não um back-end de recomendação. Só se
justifica quando existir (a) um modelo de embedding legalmente distribuível, (b) evidência de
que o metadado local não basta e (c) alguém disposto a pagar a hospedagem. Nenhuma das três
condições existe hoje.

### Condições que mudariam a decisão

Registro-as para que a decisão não vire dogma:

- o app passar a ter dezenas de milhares de usuários **e** esses usuários optarem explicitamente
  por compartilhar sinais agregados e anônimos;
- aparecer uma fonte de dados pública que exija servidor para ser consumida com latência
  aceitável;
- o custo de análise no aparelho se provar proibitivo em aparelhos de entrada, com medição.

Enquanto nenhuma for verdadeira, servidor é custo sem retorno.
