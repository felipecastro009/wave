# Referências

Verificação: 2026-12-27. Cada item diz **como** foi verificado — página aberta, API consultada,
ou apenas identificador de arXiv mencionado com ressalva.

## Fontes primárias da indústria

| fonte | tipo | onde é usada |
|---|---|---|
| Covington, Adams, Sargin — *Deep Neural Networks for YouTube Recommendations* (RecSys 2016), research.google | peer-reviewed | [05 §1.2](05-state-of-the-art.md) |
| Spotify Research — *Explore, exploit, explain: personalizing explainable recommendations with bandits* | publicação da empresa | [05 §1.1](05-state-of-the-art.md) |
| Spotify for Developers — *Changes to the Web API* (2024-11-27) | anúncio oficial | [07 §3.9](07-data-sources-and-apis.md) |
| YouTube — Termos de Serviço | documento legal | [12 §5](12-audio-embeddings.md) |

## Literatura (arXiv)

Todos com identificador conferido; nenhum foi lido como PDF completo nesta fase — foram lidos os
resumos e tabelas das páginas HTML. Isso está declarado em [05 §4](05-state-of-the-art.md).

| id | trabalho | o que sustenta aqui |
|---|---|---|
| arXiv:1803.09587 | Ludewig & Jannach — session-kNN vs. métodos neurais | melhor acurácia documentada em música para N pequeno |
| arXiv:1003.0146 | Li et al. — LinUCB | bandit contextual com features compartilhadas |
| arXiv:2509.05460 | Spotify — bandits para composição de playlist | resultado de produção declarado |
| arXiv:1710.11214 | Chaney et al. — viés de confundimento algorítmico | por que retreinar no próprio log homogeneíza |
| arXiv:2007.13019 | Mansoury et al. — amplificação por feedback loop | por que o laço piora com o tempo |
| arXiv:2305.08845 | Hou et al. (ECIR 2024) — LLM como ranker | LLM erra a ordem do histórico |
| arXiv:2107.11803 | survey conteúdo + colaborativo em música | cold start favorece conteúdo |
| arXiv:1802.08452 | Quadrana et al. — FPMC | por que modelos fatorados precisam de outros usuários |

## APIs e dados externos

Verificados com consulta direta nesta sessão; o detalhe de cada um está em
[07](07-data-sources-and-apis.md).

| fonte | estado em 2026-12-27 |
|---|---|
| MusicBrainz | vivo, sem chave, CC0 no núcleo |
| ListenBrainz | vivo, token gratuito |
| AcoustID | vivo, mas passa a exigir chave de usuário em 2027 |
| Deezer | vivo; termos proíbem base própria |
| Last.fm | fechado para novos usos na prática |
| Spotify Web API | vivo, capado justamente nos campos de análise de áudio |
| Apple Music API | vivo, US$ 99/ano |
| ReccoBeats | vivo, sem licença declarada — não usar |
| AcousticBrainz | congelado; dump CC0 ainda útil |
| Essentia | AGPLv3 + modelos CC BY-NC-SA — incompatível com GPLv3 |
| Audio Commons | fora do ar |
| LFM-2b | retirado por licença |
| Million Song Dataset | site fora do ar |
| Music4All | não verificável |

## Modelos de embedding

Licenças conferidas nas páginas de modelo e nos repositórios; detalhe em
[12](12-audio-embeddings.md).

| modelo | licença dos pesos | veredito |
|---|---|---|
| MERT | CC BY-NC 4.0 | fora: não-comercial |
| MuQ | CC BY-NC 4.0 | fora: não-comercial |
| LAION-CLAP | Apache-2.0 | permitido, mas caro demais (~45 s/faixa) |
| MusicFM | MIT | permitido, 329 M parâmetros |
| OpenL3 | legal, datado (2018) | fraco |
| BEATs | restritiva | fora |

## Concorrentes open source

Repositórios consultados via API do GitHub e leitura de arquivos específicos; matriz completa em
[06](06-competitor-benchmark.md).

| projeto | o que foi lido |
|---|---|
| InnerTune | `YouTubeQueue.kt`, `LocalAlbumRadio.kt` |
| Metrolist | `RadioRecommendationHistory.kt`, `RadioQueueBootstrap.kt` |
| Echo-Music | `LocalTasteEngine.kt` |
| LastWave-Native | `RecommendationRepository.kt` |
| SimpMusic | `RadioBuilderViewModel.kt` |

## Infraestrutura

Preços consultados na data indicada; usados em [18](18-infrastructure-and-costs.md).

| provedor | página | dado |
|---|---|---|
| Hetzner Cloud | hetzner.com/cloud | planos a partir de €5,49 e €36,99/mês |
| Cloudflare R2 | developers.cloudflare.com/r2/pricing | US$ 0,0185/GB-mês, egresso grátis, 10 GB de franquia |

## Fontes internas do projeto

| arquivo | uso |
|---|---|
| `docs/PROJECT.md` | estado e decisões do produto |
| `ENGINEERING-LOOP.md` | processo de validação |
| `AGENTS.md` | regras de trabalho e escopo de QA |
| `app/src/main/java/com/wave/music/*.kt` | toda a auditoria de código, com linha |

## O que não foi verificado

- Nenhum benchmark externo foi reproduzido.
- Nenhuma licença foi checada por advogado. As conclusões de licença em
  [06 §4](06-competitor-benchmark.md) e [12 §1](12-audio-embeddings.md) são leitura técnica de
  termos públicos, não parecer jurídico.
- A cobertura real do MusicBrainz sobre o catálogo que o Felipe ouve **não foi medida** — e sem
  essa medição, [13 §7](13-music-identity.md) recomenda não implementar a consulta.
