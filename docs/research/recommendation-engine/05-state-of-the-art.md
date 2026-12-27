# 05 — Estado da arte em recomendação musical, e o que sobrevive com N = 1

Investigação de 2026-12-27. Todas as URLs abaixo foram abertas nesta sessão; onde a fonte era um
PDF sem camada de texto extraível no ambiente (sem `pdftotext`/`poppler`), isso está dito e a
afirmação correspondente não é feita. Toda marcação de força da evidência usa três rótulos:

- **[primária]** — paper, documentação oficial ou página institucional do próprio autor/empresa.
- **[preprint]** — arXiv/texto sem venue revisado confirmado na fonte.
- **[imprensa]** — veículo secundário; serve para dizer "a empresa afirma", não para sustentar número.

Regra de leitura: número sem rótulo de força e sem URL aberta nesta sessão não aparece neste
documento.

## 0. Veredicto em uma tabela

| decisão | técnica | por quê |
|---|---|---|
| **levar a sério** | kNN de sessão (sknn / v-sknn / s-sknn) | melhor acurácia documentada em 4 datasets de música; custo desprezível |
| **levar a sério** | coocorrência item-item sobre sessões | é o mesmo sinal, materializado como tabela; serve a rádio e autoplay |
| **levar a sério** | bandit contextual sobre **estratégias** (LinUCB híbrido ou Thompson Beta-Bernoulli) | única técnica que melhora com o tempo sem outro usuário; resolve "qual estratégia agora" |
| **levar a sério** | MMR + calibração de distribuição de conteúdo (Steck) | diversidade como restrição de composição; é o que o Spotify opera |
| **levar a sério** | decaimento temporal + regras sequenciais podadas | já existe no Wave; validado na literatura de sessão |
| **descartar** | ALS / BPR / two-tower / SVD++ | parâmetros indexados por usuário; com N=1 não há função objetivo |
| **descartar** | SASRec / GRU4Rec / BERT4Rec / FPMC / Fossil | perdem de kNN mesmo com milhões de sessões; aqui nem têm o que treinar |
| **descartar** | LLM-as-ranker no caminho quente | ordem é o ponto fraco do LLM, rádio é tarefa de ordem; latência, bateria e privacidade proíbem |
| **descartar** | grafo aprendido (LightGCN e afins) | CF por grafo com um usuário; caro e sem sinal |
| **descartar** | modelo acústico grande on-device | ordens de grandeza de custo para um ganho que exploração barata cobre |

---

## 1. O que a indústria realmente usa

### 1.1 Spotify

A evidência primária mais concreta que existe hoje sobre o *miolo* de produção do Spotify não é
sobre qual modelo ranqueia, é sobre **como a decisão é tomada sob incerteza**: bandit contextual.

- **Feijer, Abdollahpouri, Gupta, Clare, Wasson, Nazari, Kretschman, Lalmas (Spotify), Wen (NYU),
  Dimakopoulou (Uber) — "Calibrated Recommendations with Contextual Bandits?", arXiv:2509.05460,
  set/2025** — [preprint] https://arxiv.org/html/2509.05460v1
  O problema: a Home mistura música, podcast e audiolivro, os dados registrados são dominados por
  música, e a preferência por tipo de conteúdo *flutua com hora do dia, dia da semana e aparelho*.
  A solução: tratar a escolha da mistura como bandit com feedback apenas da política servida,
  epsilon-greedy a **1,5%**, exploração amostrada de uma gaussiana truncada em torno da distribuição
  alvo de Steck (uniforme "se afastava demais do gosto"). Recompensa **binária**: 1 se o usuário
  ouviu qualquer prateleira do slate servido na sessão. Avaliação offline por IPW com corte de
  razão de propensão. Resultado online contra o controle de calibração Steck de 90 dias: **+36,6%
  de impressão→stream em podcast, +3,93% de i2s geral, +1,28% de consumo, +1,54% de atividade**;
  música neutra. Entrou em produção em **março de 2025** (afirmação dos autores).
  Duas lições transferíveis para o Wave: (a) o que muda o jogo não é o ranker, é **que distribuição
  de conteúdo servir**, e isso é exatamente o `discoveryRatioFor` do Wave; (b) a exploração
  explícita de 1,5% foi necessária porque a política anterior enviesava o log.

- **McInerney et al., "Explore, Exploit, and Explain: Personalizing Explainable Recommendations with
  Bandits", RecSys 2018** — [primária, resumo institucional]
  https://research.atspotify.com/publications/explore-exploit-explain-personalizing-explainable-recommendations-with-bandits
  A página só traz o resumo: bandit escolhe **conteúdo e explicação juntos**, aprende qual
  "recsplanation" cada usuário responde, e reporta "significant improvement in user engagement" em
  tráfego de produção. Sem métrica, sem baseline, sem número na página — não cito magnitude.

- **Índice de publicações do Spotify Research** — [primária] https://research.atspotify.com/publications/
  Dois sinais de direção, ao nível de título (não de resultado): há uma linha forte de recomendação
  generativa/LLM em produção ("From Habits to Discovery: Deploying LLMs for Personalized Generative
  Recommendations at Spotify") e — o item mais interessante — um paper chamado **"Do Sequential
  Recommendation Benchmarks Really Require Higher-Order Sequence Modelling?"**. Ou seja: mesmo uma
  empresa que publica SASRec-like em escala está questionando se o ganho de modelar sequência de
  ordem alta é real. Isso pesa contra copiar arquiteturas sequenciais no Wave.

O que **não** consegui confirmar em fonte primária nesta sessão, e por isso não afirmo: a mecânica
exata de item-to-item por coocorrência de playlist, o uso de embeddings de áudio no pipeline atual,
e o funcionamento interno do BaRT. A imprensa repete essas três coisas há anos; o paper que
originalmente descreve BaRT não apareceu em busca por arXiv (é publicação de conferência) e eu não
abri o PDF. Trato como **não verificado**.

### 1.2 YouTube / Google

- **Covington, Adams, Sargin, "Deep Neural Networks for YouTube Recommendations", RecSys 2016** —
  [primária, resumo institucional] https://research.google/pubs/deep-neural-networks-for-youtube-recommendations/
  Arquitetura de **dois estágios**: geração de candidatos por rede profunda + ranking por outra rede
  separada. A página do Google Research confirma a estrutura; não confirma números (o PDF não tinha
  texto extraível aqui).

O ponto que importa para o Wave não é a rede, é o **formato**: recuperação barata e massiva,
seguida de ranking caro sobre poucas centenas. O Wave já tem essa forma (`recommendations(id)` +
`DiversityEngine.selectBatch`). O que o YouTube tem e o Wave nunca terá é o sinal de treino: bilhões
de sessões de outros usuários.

### 1.3 Apple, Deezer, Pandora

Não abri nenhuma fonte primária destas três nesta sessão que descrevesse o motor de recomendação.
O que existe publicamente é material de marketing ("curadoria humana", "Music Genome Project",
"Flow") e imprensa. **Não uso essas três como base de decisão.** Só registro a distinção honesta:
Apple e Pandora vendem explicitamente a curadoria humana como diferencial — o que é, ele próprio,
um argumento de que o problema não é só algorítmico.

### 1.4 O que a indústria realmente compartilha

Um survey revisado de 55 artigos — Schedl e coautores, *Content-driven Music Recommendation: Evolution,
State of the Art, and Challenges*, arXiv:2107.11803 — [preprint] https://ar5iv.labs.arxiv.org/html/2107.11803
— registra a divisão: a maioria dos recomendadores **comerciais** de música ainda trabalha a partir
do comportamento de escuta por filtragem colaborativa, ao mesmo tempo que "recomendadores musicais
tradicionalmente abraçaram abordagens baseadas em conteúdo". Crítica que o survey faz ao CF e que
vale para o Wave: "o perfil do usuário é independente dos atributos descritivos dos itens de que ele
gostou no passado". E uma ressalva que corta o entusiasmo com áudio: "modelos CBF têm desempenho
inferior aos modelos CF", especialmente quando o conteúdo é a camada de áudio cru.

Extraindo só o que tem fonte acima:

| empresa | o que está confirmado | o que é boato |
|---|---|---|
| Spotify | bandit contextual para composição/calibração de slate, com exploração explícita; tendência a LLM generativo | "tudo é coocorrência de playlist"; "usa CNN de áudio" |
| YouTube | dois estágios: recuperação + ranking | magnitude do ganho |
| Apple/Deezer/Pandora | nada verificado | "algoritmo secreto" |

Conclusão da seção: **as três coisas que a indústria comprovadamente usa e que o Wave pode
imitar são dois estágios, exploração explícita e controle da distribuição de conteúdo** — não a
família de modelo.

---

## 2. A verdade desconfortável sobre collaborative filtering com N = 1

### 2.1 O critério que corta a lista inteira

Não é "CF não funciona com poucos dados". É mais simples e mais duro: **todo modelo cujos
parâmetros são indexados por identidade de usuário é estruturalmente inaplicável ao Wave.** Com um
usuário só, a matriz usuário-item tem exatamente uma linha. Não há o que estimar *entre* linhas,
que é de onde vem 100% do sinal de um sistema colaborativo. O modelo não fica ruim: fica
**sem função objetivo**, porque o único gradiente disponível é o do próprio usuário — e isso é
exatamente o que um modelo de item ou de sessão já faz melhor e mais barato.

Não tive acesso, nesta sessão, à lista rotulada A–AR do prompt original do coordenador. Em vez de
adivinhar a quebra exata, aplico o critério acima a **todas as famílias** que essa lista
necessariamente contém, e a tabela serve de crivo: qualquer item futuramente apontado por letra cai
na linha correspondente.

Corte, portanto, por **família de parâmetro**, não por nome de paper:

| família | o que é aprendido | por que morre com N = 1 |
|---|---|---|
| Fatores latentes por usuário — **ALS/WMF, BPR-MF, SVD++** | vetor `p_u` por usuário | um único `p_u`; o sistema vira regressão de um usuário sobre itens |
| **Two-tower / redes de recuperação** (o de Covington, DSSM, YouTube) | torre de usuário + torre de item | a torre de usuário é treinada por batches de usuários distintos; sem isso ela é só uma projeção do histórico local |
| **Sequenciais neurais — GRU4Rec, SASRec, BERT4Rec** | parâmetros compartilhados, mas treinados em milhões de sequências de muitos usuários | generalizam entre usuários; com um só, o "treino" é fittar o passado de uma pessoa (overfit garantido) |
| **Fatoração de Markov — FPMC, Fossil, FISM** | tensor (usuário, item, próximo item) fatorado junto com usuário-item | ver 2.2: a própria definição do método depende de emprestar transições de outros usuários |
| **Autoencoders / VAE colaborativos, NCF, LightGCN, difusão** | idem, por usuário ou por grafo | mesma morte; LightGCN piora porque o grafo é usuário-item por construção |
| **LLM-as-ranker com histórico do usuário** | nenhum parâmetro local, mas prompt | tecnicamente roda com N = 1 — é o único que sobrevive ao corte. A questão passa a ser custo/latência/qualidade (§5.1) |

### 2.2 A evidência de que o problema é o usuário, não o dado

Quadrana, Cremonesi, Jannach, *Sequence-Aware Recommender Systems* (arXiv:1802.08452, 2018) —
[preprint] https://ar5iv.labs.arxiv.org/html/1802.08452 — é explícito sobre FPMC: o modelo guarda
transições de primeira ordem num tensor (usuário, item atual, próximo item) e fatora em par, e a
razão declarada é que, como a fatoração é **compartilhada**, torna-se possível "inferir as transições
não observadas na cadeia de Markov a partir dos pares de transição de *outros usuários*". O mesmo
survey diz que FPMC "é limitado nesse aspecto, já que depende da fatoração da matriz usuário-item",
enquanto o Fossil consegue atender usuário novo. Tire os outros usuários e o mecanismo inteiro
desaparece: não é uma degradação suave, é a remoção do termo que fazia o modelo funcionar.

O mesmo survey dá a segunda pá de cal: cadeias de Markov "não podem ser aplicadas ingenuamente,
porque a esparsidade dos dados rapidamente leva a estimativas ruins das matrizes de transição".
Com N = 1, *toda* a esparsidade é a sua.

### 2.3 A evidência de que modelos pesados perdem mesmo COM muitos dados

Ludewig & Jannach, *Evaluation of Session-based Recommendation Algorithms* (arXiv:1803.09587v2) —
[preprint] https://ar5iv.labs.arxiv.org/html/1803.09587 — é o paper mais útil de todos para o Wave,
porque mede a hierarquia em **10 datasets, incluindo quatro de música** (8TRACKS 1,5M ações / 132K
sessões / 376K itens; 30MUSIC 639K / 37K / 210K; AOTM 307K / 22K / 91K; NOWPLAYING 271K / 27K /
75K). Resultado central:

- Os modelos fatorados — **FISM, FPMC, Fossil, BPR-MF** — são "quase consistentemente" os **piores**
  em acurácia, apesar de terem a maior cobertura.
- A família **kNN de sessão** (sknn, v-sknn, s-sknn) vence MRR ou HR@20 em quase todos os datasets
  fora o RSC15: `s-sknn` em TMALL/RETAILR, `ar` (association rules) ou `sr` (sequential rules) em
  ZALANDO e 30MUSIC, `s-knn` em NOWPLAYING/8TRACKS/AOTM/CLEF.
- GRU4Rec ganha com folga **só no RSC15**, "onde ele foi projetado para brilhar", e "em outros
  datasets sua acurácia é frequentemente significativamente menor que a dos melhores métodos".
- A conclusão dos autores: os métodos simples "frequentemente performam igualmente bem ou
  significativamente melhor" que as abordagens profundas.

Isso é o argumento decisivo: **a família de modelo que o Wave deveria copiar já perde para kNN
quando há milhões de sessões de milhares de usuários.** Com um usuário, a comparação nem existe.
Qualquer proposta de trazer FPMC/SASRec/GRU4Rec para dentro do Wave não é "ambiciosa" — é escolher
o perdedor documentado de um benchmark público com 1000× mais dados do que o Wave terá.

### 2.4 O que sobra do CF

Sobra uma coisa, e ela é valiosa: **a similaridade item-item**. Não como "CF" no sentido de
aprender de outros usuários, mas como a constatação de que coocorrência é um estimador barato e
razoável de "essas duas músicas pertencem ao mesmo contexto". O Wave já tem um substituto externo
para isso — `recommendations(trackId)` do catálogo do YouTube Music — e um interno fraco
(`MonthlyPlayStats`, `buildListenAgain`). O trabalho real não é aprender similaridade: é
**reordenar, filtrar e compor**.

---

## 3. O que funciona com N = 1

Critério de inclusão: precisa (a) produzir recomendação útil a partir de um histórico de um único
usuário, (b) caber em Kotlin/SQLite num celular intermediário com minSdk 26, (c) não bloquear o
início da reprodução.

### 3.1 kNN de sessão (SKNN) — a melhor relação acurácia/custo do levantamento

Como funciona: a "sessão atual" é uma sequência de itens; cada sessão histórica é um vetor binário
sobre o vocabulário de itens; a similaridade é cosseno (ou dot product com peso de recência) entre
a sessão atual e todas as históricas; os itens das sessões vizinhas, ponderados pela similaridade,
formam o escore. Três variantes medidas: **v-sknn** (peso de recência — decaimento exponencial por
distância dentro da sessão), **s-sknn** (peso por posição, com boost nos últimos itens), **sf-sknn**
(filtro: só candidatos que já seguiram o último item em alguma sessão).

- Dado necessário: sessões delimitadas. **O Wave não tem id de sessão** — `PlayEventRow` tem 11
  colunas e nenhuma delas agrupa eventos (fato 6 do briefing). O protocolo do paper resolve
  exatamente isso: "sessões foram derivadas de inatividade de 30 minutos onde não havia ids de
  sessão". **É uma mudança de schema pequena e de altíssimo retorno**: uma coluna `sessionId`
  derivada, ou uma janela de 30 min calculada na leitura, transforma o histórico atual em insumo
  de SKNN.
- Eventos mínimos: o menor dataset de música do paper tem 22K sessões — mas o método não precisa de
  22K para *funcionar*, precisa para *ser medido*. **Suposição explícita**: a 40 plays/dia e sessões
  de ~10 faixas, um mês dá ~120 sessões. É pouco para vizinhança confiável; dois a três meses
  (~300-400 sessões) começa a haver vizinhos com sobreposição. A conta é aritmética; os 40/dia são
  chute, não medição.
- Custo: O(S · L) por consulta, S = sessões históricas, L = tamanho médio. Com 400 sessões e listas
  esparsas, é trabalho de microssegundos em Kotlin. Pode ser mantido como índice invertido
  item→sessões.
- Nuance importante: sob o protocolo de precision/recall, que credita qualquer item posterior da
  sessão e não só o clique imediatamente seguinte, o paper declara que "o melhor desempenho é
  alcançado pelos métodos baseados em vizinhança". Rádio não prevê o próximo clique — prevê o que
  toca nos próximos 20 minutos. Esse é o regime em que kNN ganha por mais margem.
- Veredicto: **adotar**. É o método com melhor evidência pública, menor custo e menor requisito de
  dados da lista inteira.

### 3.2 Item-to-item por coocorrência de sessão

Como funciona: para cada par de itens que aparecem na mesma sessão, acumular um peso (1, ou
1/distância). Normalizar por popularidade do item (cosseno) para não favorecer hits. Recomendar os
vizinhos do último item / dos últimos k itens.
Já é, na prática, `sf-sknn` e `iknn` do paper acima — os dois que apareceram no topo em vários
datasets. Custo: atualização incremental O(L²) por sessão, L pequeno; consulta O(1) por item.
Viabilidade em Android: trivial, uma tabela `item_pair(a, b, weight)`.
Veredicto: **adotar como camada de similaridade local**, complementando `recommendations(id)`.

### 3.3 Regras sequenciais e cadeia de Markov de primeira ordem

`sr` (sequential rules) foi o melhor MRR em ZALANDO (0,3038) e em 30MUSIC (0,2377 — dataset de
música), e `ar` (association rules) o melhor em 8TRACKS. Markov de primeira ordem é o caso
degenerado de `sr`. Limitação documentada no survey de Quadrana: esparsidade arruína as matrizes de
transição — com N = 1, só as transições vividas existem.
Veredicto: **adotar com poda agressiva** (só transições com suporte ≥ 2), não como modelo geral.

### 3.4 Decaimento temporal

O Wave já faz duplo decaimento exponencial (meia-vida 7 d e 180 d, `UserTasteProfile.compute`,
fato 2 do briefing). O paper de Ludewig & Jannach valida a ideia no nível de sessão: as variantes
com peso de recência (`v-sknn`) estão consistentemente entre as melhores. Não há nada a inventar
aqui; o problema do Wave não é o decaimento, é que o perfil chega **vazio** ao rádio a frio (fato 1
do briefing), o que é bug de composição, não de modelagem.

### 3.5 Bandits contextuais sobre *estratégias* (não sobre itens)

Esta é a técnica mais subestimada do levantamento e a que melhor se encaixa no Wave.

Como funciona: os braços não são músicas (seriam milhares, e cada braço teria 1 observação por
semana). Os braços são **políticas**: `discoveryRatio` 0,20 / 0,45 / 0,55 / 0,85, ou "rádio de
artista", "rádio multi-seed", "listen again", "autoplay", "shuffle da biblioteca". O contexto é o
que o Wave já registra ou pode registrar de graça: `hourBucket`, `sourceType`, dia da semana, tipo
de conexão, se está carregando, fone vs. alto-falante. A recompensa é o que o
`ListeningSessionTracker` já calcula: `completionRatio`, `skippedEarly`, `repeated`.

Duas evidências fortes de que isso funciona com pouquíssimo dado:

- **Li, Chu, Langford, Schapire, "A Contextual-Bandit Approach to Personalized News Article
  Recommendation", arXiv:1003.0146** — [preprint] https://ar5iv.labs.arxiv.org/html/1003.0146 —
  o **LinUCB híbrido** divide o modelo em coeficientes por braço + coeficientes compartilhados
  `zᵀβ*`, e é exatamente isso que permite transferência: "informação de CTR de um artigo ser
  'transferida' para outros". No experimento do Yahoo! Front Page, com 1% dos dados o LinUCB
  híbrido já batia o ε-greedy em ~20%. Esse é o modo de operação do Wave: **a transferência vem do
  lado do item e do contexto, nunca do lado do usuário.**
- O paper do Spotify de 2025 (§1.1) faz a mesma coisa um nível acima: aprende a distribuição de
  tipos de conteúdo com recompensa binária, exploração de 1,5% e avaliação por IPW.

Custo no Wave: uma matriz `A_a` de d×d por braço com d = número de features de contexto (~8-12), e
inversão de matriz pequena. Com 6 braços e d = 10, são 6 inversões 10×10 por atualização — ordens de
magnitude abaixo do que o ExoPlayer gasta decodificando um frame. Uma implementação Beta-Bernoulli
de Thompson sampling (contadores por braço × bucket de contexto) é ainda mais barata e mais fácil de
auditar: duas colunas `alpha`, `beta` por célula.
Veredicto: **adotar**. É a única técnica da lista que **melhora com o tempo** sem precisar de
nenhum outro usuário, e é a que resolve o problema real do Wave (não "qual música", e sim "qual
estratégia agora").

### 3.6 MMR e calibração — diversidade como restrição, não como objetivo

- **MMR** (maximal marginal relevance) aparece em uso de produção no paper do Spotify de 2025, que
  ranqueia o slate maximizando relevância **menos** um termo de divergência KL entre a distribuição
  alvo de conteúdo e a distribuição realizada. Isto é a formulação mais limpa do que o
  `DiversityEngine` do Wave tenta fazer com cooldown de artista e `FROZEN_HORIZON_COUNT = 2`:
  diversidade é uma **restrição de composição do lote**, aplicada sobre um score já calculado.
- **Calibração** (Steck): a distribuição alvo pode vir da janela de consumo recente (7 ou 90 dias).
  O próprio paper do Spotify aponta a fraqueza: assume preferência estática e perde a flutuação
  por contexto — e é justamente por isso que eles trocaram por um bandit. Para o Wave, a versão
  estática é o ponto de partida correto; a versão contextual é o passo seguinte.
- **DPP** (determinantal point process) entrega subconjuntos diversos de forma elegante, mas resolve
  um problema que MMR já resolve com 20 linhas de Kotlin, ao custo de uma decomposição de matriz por
  lote. **Descartar** para o Wave por custo/benefício, não por mérito.

Veredicto: MMR + calibração **adotar**; DPP **descartar**.

### 3.7 Embeddings de áudio locais

Fica fora do escopo deste documento (ver os arquivos de áudio/podcast do diretório). Registro apenas
o corte econômico: qualquer modelo acústico que precise inferir na hora da recomendação compete com
o orçamento de bateria de um aparelho intermediário, e a recomendação **não pode bloquear o início
da reprodução** (restrição do briefing). Se houver uso, tem que ser pré-computado em background e
cacheado — nunca em linha.

### 3.8 A diferença que quase todo paper de recsys ignora: música se repete

Mansoury et al. (arXiv:2007.13019) apontam, na seção de trabalhos futuros, que a simulação deles
proíbe recomendar item já consumido — e que em música isso é irreal, porque "é muito comum um
usuário ouvir a mesma música repetidamente". Praticamente todo benchmark de recsys (MovieLens,
Amazon, RSC15) avalia "acertar um item novo". O Wave não deve otimizar isso. O alvo correto é uma
**distribuição** de repetição vs. novidade por contexto — que é exatamente o que `discoveryRatio`
controla e o que um bandit por contexto consegue calibrar com dados de um usuário. Isso também
explica por que `repeated` é uma coluna útil em `PlayEventRow`: ela é a recompensa, não o ruído.

---

## 4. Evidência científica, por abordagem recomendada

| # | técnica | evidência | força | o que exatamente ela sustenta |
|---|---|---|---|---|
| 1 | session-kNN (sknn/v-sknn/s-sknn) | Ludewig & Jannach, arXiv:1803.09587 | [preprint] | vence MRR/HR@20 em 4 datasets de música e em quase todos os 10; bate métodos fatorados "quase consistentemente" |
| 2 | regras sequenciais / Markov-1 | mesmo paper (tabela MRR: `sr` melhor em ZALANDO 0,3038 e 30MUSIC 0,2377) | [preprint] | cadeias curtas são competitivas em música |
| 3 | bandit contextual | Li et al., arXiv:1003.0146 | [preprint] | LinUCB híbrido: transferência via features compartilhadas; ~20% sobre ε-greedy com 1% dos dados |
| 4 | bandit para composição/calibração | Feijer et al., arXiv:2509.05460 (Spotify) | [preprint], com resultado de produção declarado pelos autores | +36,6% i2s em podcast, +3,93% geral; exploração de 1,5%; avaliação por IPW |
| 5 | explicação como braço do bandit | McInerney et al., RecSys 2018 | [primária, abstrato] | existe e foi para produção; sem número público na página |
| 6 | viés de confundimento algorítmico | Chaney, Stewart, Engelhardt, arXiv:1710.11214 | [preprint] | retreinar sobre o próprio log homogeneíza o consumo **sem** ganho de utilidade |
| 7 | amplificação de viés por feedback loop | Mansoury et al., arXiv:2007.13019 | [preprint] | o loop amplia popularidade; efeito pior no grupo minoritário; BPR tem inclinação mais íngreme |
| 8 | LLM zero-shot como ranker | Hou et al., arXiv:2305.08845 (ECIR 2024) | [preprint aceito em venue] | LLM não percebe bem a ordem do histórico e é enviesado por popularidade/posição do prompt |
| 9 | conteúdo + colaborativo | survey em arXiv:2107.11803 | [preprint] | música historicamente privilegia conteúdo; cold start é onde conteúdo importa |
| 10 | FPMC precisa de outros usuários | Quadrana et al., arXiv:1802.08452 | [preprint] | a fatoração conjunta existe para inferir transições de outros usuários |

Nota sobre [preprint]: dos dez, nenhum tem, nas páginas que abri, confirmação de venue revisado
além do Hou et al. (ECIR 2024, declarado nos comentários do arXiv). Isso não os enfraquece para
decisão de engenharia — três são benchmarks públicos reproduzíveis — mas é a classificação honesta.

---

## 5. O que é moda

### 5.1 LLM-as-ranker

**O que se afirma**: que um LLM, lendo o histórico, ranqueia melhor que um modelo treinado.

**O que a evidência mostra**: Hou et al. (ECIR 2024) testaram exatamente isso como tarefa de
ranqueamento condicional e encontraram duas falhas concretas — o LLM "luta para perceber a ordem
das interações históricas" e o ranking é "enviesado por popularidade ou pelas posições dos itens nos
prompts". Com prompt melhorado e bootstrapping, os autores dizem que LLM zero-shot "pode até
desafiar modelos convencionais" — **mas apenas no cenário em que os candidatos vêm de vários
geradores de candidatos**. Ou seja: o LLM entra como re-ranker de um pool que outra coisa produziu,
e o ganho depende de já existir um bom pool.

Para o Wave isso significa três coisas duras:
1. O LLM não substitui o gerador de candidatos. O Wave ainda precisa de `recommendations(id)` ou de
   coocorrência local.
2. O ponto fraco é **ordem** — e rádio é, por definição, uma tarefa sensível a ordem.
3. Roda local? Um LLM em aparelho intermediário Android 8 para cada troca de faixa não é viável em
   latência nem em bateria, e a restrição de não bloquear a reprodução o proíbe em linha. Via API
   remota, colide com "sem servidor obrigatório" e com privacidade por padrão (o histórico sairia
   do aparelho).

O que sobra de defensável: o `AiDiscovery.kt` atual — LLM para **consultas de descoberta
explícitas e ocasionais**, iniciadas pelo usuário, não no caminho quente. Isso já é o desenho
correto. **Não promover LLM a ranker.**

### 5.2 "Grafo musical" como fim

Grafo item-item ou usuário-item com embeddings (LightGCN e família) é moda em dois sentidos. O
primeiro é técnico: é CF por grafo, e o grafo do Wave tem um usuário — a propagação de mensagens
não tem por onde propagar do lado do usuário. O segundo é de engenharia: construir e manter um grafo
de artistas/gêneros/co-ocorrências custa caro em memória e em atualização, e o que ele entrega no
fim — "itens próximos" — é o que uma tabela de pares já entrega.

Onde grafo tem valor real: **metadados de catálogo** (artista → álbum → faixa, gênero, ano, país) e
**MusicBrainz** para identidade canônica de gravação. Isso o Wave já tem e é pré-computável. A
diferença é que isso é um *índice*, não um modelo. **Descartar grafo aprendido; manter índice.**

### 5.3 Modelo acústico grande no celular

O melhor argumento a favor, e ele é bom: o survey de conteúdo (arXiv:2107.11803) observa que a
análise automática de áudio "não sofre de cold start de forma alguma" — 68,3% dos artigos que ele
revisa usam a camada de áudio. Para um usuário novo, que é o pior caso do Wave, isso é real.

O contra-argumento é de ordem de grandeza, e faço a conta explicitamente como **estimativa**: um
extrator tipo CNN sobre mel-espectrograma processa, por segundo de áudio, algo entre algumas dezenas
e algumas centenas de milhões de operações de multiplicação-acumulação, dependendo do modelo. Uma
faixa de 4 minutos tem 240 s. Fazer isso para toda faixa nova de uma biblioteca de milhares, num
aparelho intermediário, é trabalho de horas de CPU e bateria — aceitável **só** em background com
carregador, nunca no caminho da recomendação. E o mesmo survey fecha a porta do outro lado: modelos
baseados em conteúdo "têm desempenho inferior aos modelos CF", sobretudo quando o conteúdo é o áudio
cru. Ou seja, o modelo acústico resolve um caso que o Wave resolve com exploração barata (§3.5) e
entrega menos acurácia que coocorrência quando há histórico.

**Descartar como núcleo; admitir apenas como preenchimento de cold start, offline e opcional.**

### 5.4 A moda que virou fato e ninguém percebeu

O Spotify **fechou o acesso a `Audio Features` e `Audio Analysis` para novas aplicações** a partir
de 27/11/2024 — [primária] https://developer.spotify.com/blog/2024-11-27-changes-to-the-web-api.
Isso importa para o Wave de dois modos: (a) qualquer plano que dependesse desses campos como fonte
de "energia/dança/valência" está morto para apps novos; (b) é o padrão histórico da categoria —
Last.fm, AcousticBrainz e Deezer já mudaram ou encerraram regras. **Nenhuma arquitetura do Wave pode
ter uma API de terceiro como dependência obrigatória**, e isso vale para o próprio
`recommendations(id)` do YouTube Music.

---

## 6. Avaliação offline de políticas adaptativas

### 6.1 Por que é enviesada — e a evidência é forte

- **Confundimento algorítmico** (Chaney et al., arXiv:1710.11214): o modelo é treinado sobre dados
  gerados por recomendações anteriores, então o sinal mistura preferência real com a influência do
  próprio algoritmo. Na simulação (100 usuários, 1000 intervalos, 20 dimensões, utilidade em
  `f(n) = n^-0,8` por posição), "o confundimento algorítmico amplifica a homogeneização do
  comportamento do usuário sem ganhos correspondentes de utilidade", e todos os sistemas não
  aleatórios homogeneizaram mais que um recomendador oráculo. Pior para o nosso caso: o paper
  avisa que avaliar em dados retidos confundidos **enviesa os resultados na direção de sistemas
  parecidos com o algoritmo que gerou o log**.
- **Amplificação de viés por feedback loop** (Mansoury et al., arXiv:2007.13019): com UserKNN, BPR
  e MostPopular no MovieLens 1M, 20 iterações de retreino — a popularidade se amplifica e o efeito
  é mais forte nos usuários minoritários.
- **A única avaliação offline honesta exige aleatorização registrada.** O avaliador de política do
  paper do LinUCB (Algoritmo 3) mantém apenas os eventos em que a política avaliada concorda com a
  escolha uniformemente aleatória usada no log — e por isso precisa de ~K·T eventos. O paper do
  Spotify faz o equivalente com IPW e corte de razão de propensão.

### 6.2 O que o Wave pode honestamente medir hoje

`PlayEventRow` (fato 6 do briefing) não registra: id de sessão, posição na fila, se a seleção foi
manual ou automática, nem **qual estratégia gerou a recomendação**. Sem isso:

- **Não é mensurável**: "a estratégia X é melhor que Y". Não há contrafactual nem propensão.
  Qualquer número que saia de um replay offline do histórico será o eco da política que já estava
  rodando — exatamente o viés que Chaney descreve.
- **É mensurável, e vale a pena**: métricas descritivas de resultado por evento já registrado —
  distribuição de `completionRatio` por `sourceType` e `hourBucket`, taxa de `skippedEarly`,
  taxa de `repeated`, diversidade do lote (artistas distintos / faixas), tempo até o primeiro skip.
  São **diagnósticos**, não avaliação de política. Servem para detectar regressão e para alimentar
  o bandit, não para declarar qual estratégia é melhor.

O caminho honesto, em ordem de custo:

1. **Adicionar três colunas** a `PlayEventRow`: `sessionId` (derivado por inatividade de 30 min),
   `policyId` (qual estratégia/braço gerou a faixa) e `autoSelected` (booleano). Isso é pré-requisito
   de tudo o mais nesta seção, e é barato.
2. **Aleatorizar de propósito**: o bandit já explora (§3.5). A exploração não é só aprendizado, é o
   que gera dado não enviesado para avaliar depois. Exploração de 1-2% é o que o Spotify usa
   (§1.1) — e é o que torna a avaliação futura possível.
3. **Avaliar por interleaving** dentro do próprio app: para o mesmo contexto, servir A e B em dias
   alternados e comparar `completionRatio` agregado. Com um usuário, isso não dá significância
   estatística em uma semana; dá em meses. Dizer isso em voz alta é mais útil que inventar um
   p-valor.
4. **Nunca** reportar ganho de "recomendação melhor" a partir de replay de log. Reportar no máximo
   "mudou a distribuição de X", com a natureza descritiva explícita.

O que é honestamente conclusivo com um usuário: **muito pouco, e devagar**. A consequência de
projeto não é desistir de medir — é preferir mecanismos que não precisem de avaliação estatística
para não fazerem mal: diversidade por restrição (MMR), exploração limitada (epsilon pequeno),
decaimento temporal (já existe) e nunca otimizar cegamente sobre o próprio log.

---

## 7. Síntese para o Wave

O que a literatura sustenta, em uma frase por item:

1. **A família de modelo certa é a mais barata.** kNN de sessão e regras sequenciais vencem em
   MRR ou HR@20 na maioria de 10 benchmarks, quatro deles de música, enquanto FISM/FPMC/Fossil/
   BPR-MF são quase sempre os piores — e esses benchmarks têm 1000× mais dados do que o Wave terá.
   Escolher SASRec/GRU4Rec/FPMC no Wave é escolher o perdedor documentado.
2. **O gargalo não é o modelo, é o dado que falta.** Sem `sessionId`, `policyId` e `autoSelected`, o
   Wave não consegue nem rodar SKNN corretamente nem avaliar qualquer política. Três colunas valem
   mais que qualquer arquitetura.
3. **O lugar onde há ganho real com N = 1 é a decisão sob incerteza, não a previsão de gosto.**
   Bandit contextual sobre estratégias, com contexto que o app já tem (`hourBucket`, `sourceType`,
   conectividade) e recompensa que ele já calcula (`completionRatio`, `skippedEarly`), é a única
   técnica do levantamento que melhora sozinha com o tempo e não precisa de outro usuário.
4. **Diversidade deve ser restrição de composição, não objetivo do ranker.** MMR + calibração de
   distribuição, aplicados depois do score. É o que o Spotify faz em produção.
5. **LLM, grafo aprendido e modelo acústico grande não são o caminho.** Os três ou violam restrição
   do briefing (privacidade, bateria, latência) ou perdem para alternativas mais simples na
   evidência pública. O LLM fica onde já está: descoberta explícita, iniciada pelo usuário.
6. **Medir honestamente é possível, mas em escala de meses e apenas descritivamente** até que haja
   aleatorização registrada. Prometer mais que isso é vender fumaça.

Coerência com o que já existe no Wave (fatos do briefing): a arquitetura atual — dois estágios com
`recommendations(id)` na recuperação e `DiversityEngine` no ranking, com `UserTasteProfile` de
decaimento duplo — **já é a forma certa**. O que falta é (a) o perfil chegar preenchido ao rádio a
frio, (b) `Autoplay` usar o perfil, (c) sessões, (d) identificação de política, (e) exploração
deliberada. Nenhum desses cinco itens é "trocar o modelo".

---

## 8. O que esta investigação não conseguiu verificar

Lista explícita, para que ninguém use este documento como se fosse mais forte do que é.

| alegação comum | estado | motivo |
|---|---|---|
| Como o Spotify faz item-to-item e o que o BaRT faz por dentro | **não verificado** | a descrição pública é imprensa e repetição; o paper de conferência não apareceu em busca por arXiv e não foi aberto aqui |
| Embeddings de áudio no pipeline atual do Spotify | **não verificado** | o índice de publicações do Spotify Research não descreve arquitetura de produção |
| Apple Music, Deezer Flow e Music Genome Project por dentro | **não verificado** | não há documentação técnica oficial; só marketing e imprensa |
| Linden, Smith, York (Amazon, 2003) — detalhes do algoritmo item-to-item | **não verificado** | PDF sem camada de texto extraível neste ambiente (sem `poppler`); não cito detalhes |
| Números do paper do YouTube (Covington et al.) | **não verificado** | idem; a página do Google Research confirma só a arquitetura de dois estágios |
| MMR de Carbonell & Goldstein (1998) e calibração de Steck na fonte original | **não verificado na fonte** | citados aqui através do uso que o paper do Spotify (arXiv:2509.05460) faz deles, e assim está dito no texto |
| Status atual de Last.fm, ListenBrainz, Deezer API, AcousticBrainz | **não verificado** | a tentativa de abrir a página de API do Last.fm nesta sessão voltou HTTP 402; o serviço de fetch foi bloqueado antes da página. Não afirmo estado |
| DPP / inferência gulosa | **não verificado** | descartado por custo/benefício; a decisão não depende de detalhe técnico |

Duas afirmações que **são** de fonte primária e sustentam decisão: o corte de `Audio Features` e
`Audio Analysis` no Spotify Web API em 27/11/2024 (§5.4, URL oficial aberta) e a existência do
bandit contextual de calibração em produção no Spotify desde março de 2025 (§1.1, arXiv aberto).

