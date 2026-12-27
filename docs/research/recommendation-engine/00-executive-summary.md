# Parecer executivo

## O que foi feito

Auditoria do código de personalização no commit `7aa5657` (branch `feat/curtidas-offline`),
verificação das 15 hipóteses levantadas, pesquisa externa de estado da arte, de concorrentes, de
APIs e de modelos acústicos, e **um experimento executado**: porte fiel do ranqueador para Python,
comparado com variantes num ouvinte sintético — 39 execuções, 13 configurações × 3 sementes, com
ablação de cada componente.

O parecer passou por **revisão crítica de outro provedor** antes da entrega. Vinte apontamentos; os
que sobreviveram à conferência no código mudaram cinco pontos do plano — inclusive a conclusão
central desta investigação, que estava errada.

Nada foi implementado. Nenhum arquivo de produção, gradle, release ou CI foi tocado.

---

## O nível atual, em uma tabela

| o que está acima da média do ecossistema | o que está abaixo |
|---|---|
| modelagem do evento (tempo monotônico tocando, robusto a seek) | quatro ranqueadores concorrentes |
| decaimento duplo de 7 e 180 dias | perfil que pode chegar vazio na chamada que mais precisa dele |
| identidade de gravação com tratamento de versões | nenhuma memória de sessão |
| cooldown de artista, filtro de variante ruim | evento que não distingue falha de rede de rejeição |
| sessão privada conservadora e correta | chave de artista que não casa consigo mesma |

Dos clientes open source do ecossistema, só o Echo-Music tem motor próprio, e o Wave tem melhor
modelagem de evento e melhor diversidade que ele — mas o Echo aplica o perfil que tem em toda
parte, e o Wave não ([06](06-competitor-benchmark.md)).

## Os cinco maiores problemas

| # | problema | evidência | custo |
|---|---|---|---|
| 1 | **Afinidade de artista com acento é descartada**: gravada como `trim().lowercase()`, consultada sem diacrítico | `MusicModel.kt:1652` vs `UserTasteProfile.kt:252` | num app brasileiro, a maior parte do gosto fora do modelo |
| 2 | **O perfil chega vazio ao rádio** quando a tela de estatísticas não está aberta | `MusicModel.kt:1925-1935` | skip 23,3 % vs 7,6 % (medido) |
| 3 | **Quatro ranqueadores**: rádio com perfil, autoplay sem, "tocar similar" sem cooldown, Home por palavra-chave | [01 §3](01-current-architecture.md#3-cinco-implementações-de-recomendação-quatro-cérebros-diferentes) | quatro opiniões sobre o seu gosto |
| 4 | **Nenhuma memória de sessão** | `UserTasteProfile.kt:80-97` | skip ~56 % quando o gosto muda no meio da sessão |
| 5 | **Falha confundida com rejeição**: falha de fonte entre 1 s e 30 s vira skip com peso −0,45 | `ListeningSessionTracker.kt:123` | o motor aprende errado |

## O que a evidência sustenta — e o que ela recusou

Medido no experimento, com ablação de um componente por vez
([16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado)):

| variação | skip com gosto estável | skip depois de o gosto mudar |
|---|---|---|
| ranqueador atual | 7,6 % | 55,6 % |
| **perfil vazio** (o defeito #2) | **23,3 %** | 43,1 % |
| + perfil de sessão, isolado | 6,3 % | **58,3 %** |
| novidade contra todo o histórico | 29,5 % | **37,5 %** |
| pacote (sessão + novidade + bloqueio) | 45,1 % | 21,5 % |

Três leituras, e a segunda é desconfortável:

1. **O ganho inequívoco é o perfil vazio**: 3× mais skip. É o único número que não depende de
   modelagem discutível.
2. **A hipótese central desta investigação estava errada.** Eu afirmei que memória de sessão era a
   melhoria mais valiosa. Isolada, ela melhora 1,3 pp no gosto estável e **piora** 2,7 pp na
   deriva: no instante da virada, os últimos 20 eventos ainda são do gosto antigo — a sessão chega
   atrasada. Quem move a deriva é a definição de novidade.
3. **E mesmo a novidade não é de graça**: o pacote que eu propus é pior que o ranqueador atual no
   agregado (29,9 % contra 27,8 % de skip). Cada componente entra atrás de flag e só fica se
   melhorar na medição.

---

## As 20 perguntas

### 1. Qual é o nível atual do motor?

**Médio.** Peças melhores que a média do ecossistema, montagem pior que a soma delas. O motor sabe
ouvir; não sabe conversar consigo mesmo.

### 2. Os cinco maiores problemas?

A tabela acima. Dois deles são críticos e nenhum precisa de desenho novo — são correções.

### 3. Os cinco maiores ganhos rápidos?

| # | ganho | esforço |
|---|---|---|
| 1 | normalizar a chave de artista (e o legado na leitura) | horas |
| 2 | hidratar o perfil em vez de publicar vazio | horas |
| 3 | tirar o período de estatísticas do fluxo do motor | horas |
| 4 | `flowOn(Default)` no cálculo do perfil | uma linha |
| 5 | rank da fonte preservado como feature | ~1 dia |

### 4. Existe bug crítico?

**Sim, dois.** A normalização de acento e o perfil vazio (ou congelado — ver adiante). Ambos
confirmados por análise estática com linha, e o segundo quantificado em experimento.

### 5. Quanto conseguimos evoluir sem servidor?

**Praticamente todo o ganho disponível.** Nenhuma das doze iniciativas do topo da matriz precisa de
servidor ([19](19-feasibility-matrix.md)). Nada do que o experimento mediu deixa de existir por não
haver servidor.

### 6. Quanto conseguimos evoluir sem APIs pagas?

**Tudo o que importa.** As APIs que agregariam (Spotify, Apple Music, Deezer) proíbem cache e uso
como base própria; as vivas e abertas (MusicBrainz, ListenBrainz) servem para identidade e
importação opcional. O motor não depende de nenhuma.

### 7. Qual é a melhor arquitetura?

**Um motor local, políticas finas por superfície** ([14](14-proposed-architecture.md)): perfil em
camadas (curto, longo, saturação, sessão), escore com nove features explícitas, seletor com
identidade de gravação e cooldown, e uma `SurfacePolicy` por superfície — com os quatro modos do
Smart Radio preservados como estão hoje.

O perfil incremental fica para depois: primeiro reconstrução completa fora da thread principal.
Manter dois caminhos de cálculo é caro e divergente, e a medição em Python (15,7 ms para 10 mil
eventos) sugere que a otimização não é necessária.

### 8. Qual é o melhor algoritmo para começar?

**Nenhum algoritmo novo: corrigir o perfil vazio e a chave de artista.** Depois, a ordem que a
evidência sustenta é novidade antes de sessão — e as duas medidas, não presumidas.

### 9. Vale a pena usar Contextual Bandits?

**Não agora, por razão técnica**: bandit precisa observar braços não escolhidos, e o Wave não
registra impressão. Sem isso converge para a primeira estratégia que funcionou. Depois de
instrumentar, só sobre **estratégias** (5 braços), nunca sobre faixas
([11](11-adaptive-learning.md)).

### 10. Vale a pena construir um grafo musical?

**Não como grafo. Sim como duas tabelas.** Coocorrência de um usuário cabe em `track_pair` e
`artist_pair` (~2–5 MB no histórico máximo). PageRank sobre grafo ralo de um usuário é dominado
pelo prior e não tem ganho demonstrado ([10](10-music-graph.md)).

### 11. Vale a pena usar embeddings acústicos?

**Não**, por três bloqueios independentes: o áudio do YouTube Music não pode ser analisado pelos
termos do serviço; MERT e MuQ são CC BY-NC, incompatíveis com app GPL público; e o modelo legal
mais barato custa dezenas de segundos de CPU por faixa ([12](12-audio-embeddings.md)).

### 12. É possível executar esses modelos no Android?

Tecnicamente sim (LiteRT, ONNX Runtime Mobile, minSdk 26). Economicamente não: o problema não é o
hardware, é licença e custo de inferência. Um modelo que roda é diferente de um modelo que se pode
distribuir.

### 13. Last.fm e ListenBrainz bastam para enriquecer a descoberta?

**Não.** O Last.fm passou a exigir assinatura Pro para novas chaves desde 2026-12-01, e o Wave não
embarca chave — cada usuário depende da própria conta. ListenBrainz é bom como importação opt-in,
mas de nicho ([07](07-data-sources-and-apis.md)).

### 14. Quais soluções dependem de uma grande base de usuários?

Collaborative filtering em qualquer forma (ALS, BPR, two-tower, SASRec), aprendizado federado,
bandits com significância estatística e o grafo global. Todas inviáveis nas condições atuais.

### 15. O que devemos abandonar?

CF e modelos neurais de sequência; grafo dedicado; embeddings acústicos; LLM como ranqueador;
back-end próprio. Quatro por evidência, um por estrutura de custo e privacidade.

### 16. O que deve permanecer experimental?

Importação de histórico do ListenBrainz; descoberta por IA (já existe pela metade, atrás de flag);
bandit sobre estratégias depois da instrumentação; `confirmedRecordingNovelty`, que hoje só roda em
build privada.

### 17. Qual seria o custo mensal?

| cenário | 100 usuários | 100 mil usuários |
|---|---|---|
| local (recomendado) | €0 | €0 |
| híbrido (serviço opcional) | €5,49 | ~€300 (extrapolação) |
| avançado (infra própria) | ~€60 | milhares |

Preços verificados em 2026-12-27 ([18](18-infrastructure-and-costs.md)). O dinheiro não é o
obstáculo de nenhum cenário; no avançado, os obstáculos são dado pessoal, licença e operação.

### 18. Como medir se o algoritmo melhorou?

Cinco métricas (skip cedo, conclusão, repetição de artista, novidade aceita, latência), com
contrato explícito do que é gerado, exibido, iniciado, concluído e rejeitado; holdout temporal 70/30
para detectar regressão; shadow mode só para propriedades da lista
([17](17-evaluation-metrics.md)). Com um usuário, A/B tem poder estatístico baixo — e isso precisa
ser dito, não escondido.

### 19. Quais diferenciais tornariam o Wave superior?

1. **Privacidade real**: o motor de gosto não sai do aparelho.
2. **Um motor coerente**: Home, rádio e autoplay concordando — ninguém no ecossistema tem isso.
3. **Identidade de gravação**: não recomendar o mesmo som em outro upload.
4. **Explicação**: "porque você ouviu X" calculado localmente.
5. **Offline com inteligência**: rádio sem rede a partir do histórico local.

### 20. O que eu implementaria no seu lugar?

**Fase 0** (dois dias, sem tocar no banco), depois **Fase 1** (evento confiável), depois **Fase 2**
(baseline). Só então mexer no ranqueamento. A Fase 1 é a que decide se o resto vale algo, e é a que
todo mundo adia porque parece burocracia ([20](20-implementation-roadmap.md)).

---

## App ou back-end

**No app. Tudo.** Argumento completo em
[14 §9](14-proposed-architecture.md#9-app-ou-back-end--a-decisão):

1. Não existe servidor hoje — "back-end" significa construir e operar o que não existe.
2. O que só um servidor faz é coocorrência entre pessoas, que exige histórico individual fora do
   aparelho — o oposto da promessa do app.
3. Com base pequena, CF é ruído; com base grande, o projeto passa a ter passivo de dados pessoais.
   Não há tamanho em que valha.
4. Todo ganho medido acontece no aparelho, sobre os eventos daquele aparelho.
5. O custo é baixo — e é por isso que a decisão não se sustenta em custo: ela se sustenta em
   privacidade, licença e obrigação operacional.

**Exceção plausível**: CDN de arquivos estáticos (metadados ou embeddings pré-calculados), sem nada
de usuário. Só quando existir modelo legalmente distribuível e evidência de que o metadado local não
basta. Nenhuma das duas condições existe hoje.

---

## Roadmap em cinco fases

| fase | o que entrega | custo | rollback |
|---|---|---|---|
| **0** — Estancar | perfil hidratado, período desacoplado, chave de artista normalizada | ~2 dias | revert, sem tocar no banco |
| **1** — Evento confiável | `endReason`, `playOrigin`, `surface`, `recordingKey`, impressão; ciclo de vida do evento corrigido | ~6 dias | flag; colunas ficam |
| **2** — Baseline | avaliação temporal 70/30 e M1..M5 por superfície | ~3 dias | nenhum risco |
| **3** — Motor único | `SurfacePolicy`, autoplay com perfil, similar com cooldown | ~5 dias | flag por superfície |
| **4** — Novidade e sessão | features separadas, cada uma medida com flag própria | ~4 dias | flag por feature |

**~20 pessoa-dias** nas fases comprometidas. Bandit, coocorrência e adaptação de peso ficam fora do
compromisso, com porteira medida.

**Contrato de migração**: reverter o APK depois de migrar o banco **não é seguro** — o Room está na
versão 5, sem fallback destrutivo, e o app deixaria de abrir. O rollback é por comportamento
(flag), nunca por binário. Migração aditiva e testada no upgrade a partir de um banco da versão
anterior.

## As três arquiteturas

- **Mínima viável**: Fases 0 e 1 — dois bugs corrigidos e evento confiável. Nada muda na
  experiência além de ficar menos errado.
- **Recomendada**: Fases 0 a 4, ~20 dias.
- **Longo prazo**: a mesma coisa mais adaptação de um parâmetro e explicação por recomendação.
  Servidor em nenhuma hipótese.

## Principais riscos

| risco | mitigação |
|---|---|
| reescrever tudo e perder o que funciona | [02 §3](02-code-audit.md#3-o-que-está-bem-feito-e-não-deve-ser-refeito) lista o que **não** refazer |
| reverter o app e ele não abrir | rollback por flag; migração aditiva testada no upgrade |
| fila adaptativa irritar | adiada até existir proveniência por entrada; até lá, só extensão no fim |
| achar que simulação é prova | [16](16-experiments-and-benchmarks.md) declara o que o experimento não prova |
| perseguir técnica por moda | matriz com 32 iniciativas, evidência e confiança ([19](19-feasibility-matrix.md)) |

## Hipóteses refutadas ou reformuladas

- **H10 refutada na parte de sessão privada**: o tratamento é correto e conservador. Mantida a
  parte de troca de conta (sem `accountScope`).
- **H3 confirmada no mecanismo, reformulada na consequência**: novidade e saturação são sinais
  diferentes tratados como um só; ampliar a janela isoladamente piora o gosto estável.
- **H12 reformulada**: a ordem do YTM não é descartada — sobrevive como desempate e, na prática,
  ordena tudo o que é novo. O Wave tem ordenação herdada, não ranking.
- **H8 e H14 parcialmente**: falha vira rejeição só entre 1 s e 30 s e apenas se a entrada for
  fechada nessa janela; o laço de feedback existe e é assimétrico, mas é mediado por audição real.
- **A hipótese central desta investigação foi refutada por ela mesma**: memória de sessão não é a
  melhoria mais valiosa ([16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado)).

## Revisão independente

Revisão por outro provedor (Codex/GPT-6.3 Astra, esforço médio), 20 apontamentos, dos quais cinco
mudaram o plano:

| apontamento | verificação | o que mudou |
|---|---|---|
| o ganho de sessão vinha de um pacote confundido | confirmado por ablação própria | sessão rebaixada; [16](16-experiments-and-benchmarks.md) reescrito |
| `WhileSubscribed` **preserva** o último valor | confirmado na semântica do `stateIn` | H5: o defeito pós-estatísticas é perfil **congelado**, não vazio |
| a Fase 0 prometia chave de gravação sem ter onde gravá-la | `PlayEventRow` não tem título | migrou para a Fase 1 |
| reverter binário depois da migração é inviável | Room v5, sem fallback | rollback por flag |
| as políticas excluíam os modos atuais (0,20 e 0,85) | confirmado | uma política por modo |

Também corrigidos: pseudocódigo SQL que recontava pares, gênero como eixo de sessão (o `related`
não fornece), exclusão de dados derivados, contrato de métricas e o ciclo de vida do evento.

## O que ainda não se sabe

Dezesseis questões em [21](21-open-questions.md), com protocolo de fechamento. As que importam:
se o defeito do perfil acontece no uso real (Q1), se a memória de sessão ajuda ou atrapalha (Q1.1),
quanto do skip é falha técnica (Q2), e — a única que bloqueia código — se o histórico é do aparelho
ou da conta (Q5).

## Recomendação final

O Wave não precisa de um motor novo. Precisa **terminar** o motor que tem: consertar duas chaves que
não casam, publicar o perfil que ele já calcula, e fazer as cinco superfícies usarem a mesma cabeça.

A tentação — e o que o prompt original quase pede — é construir uma catedral: grafo, embeddings,
bandits, servidor. A investigação recusa essa catedral com números: o que traz ganho está a dois
dias de distância; o que está a seis meses tem três dos quatro bloqueios fora da alçada do código.

**Comece pela Fase 0.** Dois dias, reversível, e ataca o defeito que mais custa hoje: um app que
ouve um catálogo brasileiro e desconhece todo artista com acento.
