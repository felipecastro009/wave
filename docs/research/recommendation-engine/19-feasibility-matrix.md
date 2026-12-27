# Matriz de viabilidade

Classificação: **IA** implementar agora · **IAC** implementar após correções · **PoC** validar
com prova de conceito · **IF** implementar futuramente · **OPC** manter como opcional ·
**NR** não recomendado · **INV** inviável nas condições atuais · **INC** inconclusivo.

Confiança: **A** alta · **M** média · **B** baixa.

## Núcleo — corrigir e unificar

| # | tecnologia | problema | viab. | impacto | compl. | dados | servidor | custo | Android | licença | privac. | evidência | risco | decisão | conf. |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | perfil sempre populado (A1) | rádio a frio erra 3× | total | **alto** (E1) | baixa | nenhum novo | não | 0 | ok | ok | melhora | medida | baixo | **IA** | A |
| 2 | um ranqueador, políticas por superfície | 4 políticas conflitantes | total | alto | média | nenhum | não | 0 | ok | ok | neutro | estática | médio | **IAC** | A |
| 3 | `endReason` + `playOrigin` + `surface` | falha vira rejeição; manual = automático | total | **alto** | média | +3 colunas | não | 0 | ok | ok | +campo | estática | migração | **IA** | A |
| 4 | chave de gravação no perfil | aprendizado dividido entre uploads | total | médio | baixa | nenhum | não | 0 | ok | ok | neutro | estática (H11) | baixo | **IA** | A |
| 5 | desacoplar período de estatísticas do motor | H6: filtro de tela muda recomendação | total | médio | baixa | nenhum | não | 0 | ok | ok | melhora | estática | baixo | **IA** | A |
| 6 | normalização única de artista | cooldown não casa | total | médio | baixa | nenhum | não | 0 | ok | ok | neutro | estática (A10) | baixo | **IA** | A |
| 7 | separar novidade de saturação | novidade medida errado; E3 mostra que ampliar piora | total | **alto** | média | janela de saturação | não | 0 | ok | ok | neutro | medida (E3) | médio | **IAC** | A |
| 8 | perfil de sessão + âncora | deriva do gosto | total | **não demonstrado** (isolado piora a deriva) | média | `sessionId` | não | 0 | ok | ok | neutro | ablação (E3), refuta | médio | **IF** com medição | A |
| 9 | horizonte congelado + fila adaptativa | rejeição não altera nada | total | alto | média | nenhum (código morto) | não | 0 | ok | ok | neutro | estática | médio | **IAC** | A |
| 10 | preservar rank da fonte | sinal gratuito descartado | total | médio | baixa | +1 campo | não | 0 | ok | ok | neutro | estática (H12) | baixo | **IAC** | A |
| 11 | perfil incremental | O(n) na thread principal | total | médio | média | nenhum | não | 0 | ok | ok | neutro | medida (15,7 ms) | médio | **IF** | A |
| 12 | Home com política própria | Home não personaliza | alta | médio | média | nenhum | não | 0 | ok | ok | neutro | estática | médio | **IAC** | M |

## Estrutura de dados e exploração

| # | tecnologia | problema | viab. | impacto | compl. | dados | servidor | custo | Android | licença | privac. | evidência | risco | decisão | conf. |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 13 | coocorrência em SQL (2 tabelas) | "toca junto" sem base de usuários | alta | médio | baixa | histórico | não | 0 | ok | ok | local | teoria + conta de espaço | baixo | **IAC** | M |
| 14 | PPMI + top-K vizinhos | popularidade distorce | alta | baixo | baixa | ≥2 000 eventos | não | 0 | ok | ok | local | literatura | baixo | **IF** | M |
| 15 | grafo dedicado + PageRank personalizado | caminhos longos | baixa | baixo | alta | histórico | não | 0 | peso de dep. | ok | local | não demonstrado | alto | **NR** | M |
| 16 | bandit sobre estratégias | escolher fonte/estratégia | média | médio | média | **impressão** (não existe) | não | 0 | ok | ok | local | teoria | convergência prematura | **PoC** | M |
| 17 | bandit sobre faixas | escolher item | baixa | baixo | alta | impressão | não | 0 | ok | ok | local | não | altíssimo | **INV** | A |
| 18 | adaptar só o peso de sessão | 1 parâmetro | alta | médio | baixa | ~8 semanas | não | 0 | ok | ok | local | derivável de E4 | baixo | **IF** | M |
| 19 | registro de impressão | sem isso não há métrica de aceitação | alta | **alto** (habilita o resto) | baixa | nova tabela, 7 d | não | 0 | ok | ok | +dado local | estática (L1) | baixo | **IA** | A |
| 20 | avaliação temporal (holdout 70/30) | medir regressão entre versões | alta | médio | baixa | histórico | não | 0 | ok | ok | local | metodologia | leakage | **IAC** | A |
| 21 | shadow mode | comparar políticas sem expor | alta | médio | média | impressão | não | 0 | ok | ok | local | metodologia | baixo | **IF** | M |

## Dados externos e identidade

| # | tecnologia | problema | viab. | impacto | compl. | dados | servidor | API key | custo | licença | privac. | evidência | risco | decisão | conf. |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 22 | MusicBrainz + ISRC para identidade | dedup entre fontes | média | médio | média | rede | não | não | 0 | CC0/uso justo | requisições externas | ver [07](07-data-sources-and-apis.md) | cobertura BR | **IAC** | M |
| 23 | Last.fm como fonte de similares | enriquecer descoberta | baixa | baixo | baixa | conta do usuário | não | sim | gratuito c/ limite | restrita | exfiltra escuta | ver [07](07-data-sources-and-apis.md) | dependência | **OPC** | M |
| 24 | ListenBrainz | histórico importado | média | baixo | baixa | conta | não | token | 0 | aberta | opt-in | ver [07](07-data-sources-and-apis.md) | nicho | **OPC** | M |
| 25 | Spotify/Deezer/Apple APIs | metadados e similares | baixa | baixo | média | chave + conta | não | sim | 0 com limite | **restritiva** | opt-in | ver [07](07-data-sources-and-apis.md) | descontinuação | **OPC** | M |
| 26 | consumo de campos já recebidos do YTM | dado que já chega e é jogado fora | alta | médio | baixa | nenhum | não | não | 0 | — | neutro | precisa verificação | baixo | **IAC** | M |

## Acústica, modelos e colaboração

| # | tecnologia | problema | viab. | impacto | compl. | dados | servidor | custo | Android | licença | privac. | evidência | risco | decisão | conf. |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 27 | embeddings acústicos no aparelho | similaridade além de metadado | baixa | médio | alta | áudio autorizado | não | 0 | pesado | **maioria proibitiva** | ok | ver [12](12-audio-embeddings.md) | licença + bateria | **NR** | M |
| 28 | embeddings pré-calculados em CDN | mesma coisa sem rodar no aparelho | média | médio | alta | catálogo | sim (estático) | ~US$0,02/GB | ok | **mesma objeção** | ok | ver [12](12-audio-embeddings.md) | licença | **INV** hoje | M |
| 29 | collaborative filtering / ALS / two-tower | usar gosto de outras pessoas | **zero** com N=1 | baixo até haver base | alta | matriz usuário-item | sim | — | ok | ok | **viola premissa** | ver [05](05-state-of-the-art.md) | sem dados | **INV** | A |
| 30 | aprendizado federado | treinar sem centralizar | baixa | baixo | altíssima | base grande | sim | — | pesado | ok | boa | literatura imatura p/ mobile | alto | **INV** | M |
| 31 | LLM como ranqueador | ranking por linguagem | baixa | baixo | média | prompt + catálogo | sim | por chamada | latência | ok | exfiltra | sem evidência | alto | **NR** | M |
| 32 | LLM como descoberta (já existe) | consultas textuais | alta | baixo | já feito | chave | sim | por chamada | ok | ok | opt-in | estática | baixo | **OPC** | A |

## Ranking impacto × esforço

| posição | iniciativa | esforço | impacto | por quê |
|---|---|---|---|---|
| 1 | #1 perfil sempre populado | ~0,5 dia | muito alto | custo de 3× mais skip, correção de uma linha |
| 2 | #6 normalização de artista | ~0,5 dia | muito alto | devolve ao modelo todo artista acentuado |
| 3 | #5 desacoplar período | ~0,5 dia | médio | remove acoplamento invisível |
| 4 | #19 impressão + #3 `endReason`/`origin` | ~6 dias | muito alto | habilita medir tudo o resto |
| 5 | #4 chave de gravação no perfil | ~1 dia | médio-alto | consolida aprendizado entre uploads (exige a coluna da Fase 1) |
| 6 | #20 avaliação temporal | ~3 dias | alto | impede regressão silenciosa |
| 7 | #2 ranqueador único | ~5 dias | alto | acaba com 4 políticas concorrentes |
| 8 | #7 novidade vs saturação | ~2 dias | alto | E3: novidade sobre todo o histórico move a deriva em 18 pp |
| 9 | #10 rank da fonte | ~1 dia | médio | sinal forte e gratuito |
| 10 | #12 Home com política própria | ~3 dias | médio | a Home deixa de ser tradução de título |
| 11 | #9 fila adaptativa | ~2 dias | médio | só depois de proveniência por entrada |
| 12 | #13 coocorrência SQL | ~3 dias | médio | condicionada a a Fase 2 mostrar que falta sinal |

**Fora do ranking, de propósito**: o perfil de sessão (#8). A ablação mostrou que, isolado, ele
melhora 1,3 pp no gosto estável e piora 2,7 pp na deriva — não há ganho demonstrado para ordenar.
Entra como experimento com flag, não como prioridade.

Fora do top 12 por relação custo-benefício: tudo o que depende de base de usuários (#29, #30),
de áudio licenciado (#27, #28) e de infraestrutura própria. Ver
[14 §9](14-proposed-architecture.md#9-app-ou-back-end--a-decisão).
