# 07 — Fontes externas de dados musicais: estado real, licenças e risco

> Verificação feita em **2026-12-27** contra documentação oficial, por `WebFetch` e `WebSearch`.
> Onde a documentação oficial não pôde ser lida, o texto diz **"documentação não localizada"** com a
> data e o motivo (404, 403, site fora do ar). Nada aqui foi inferido de memória e apresentado como
> fato: intuição sobre uma fonte aparece marcada como **não verificado**.

Este documento responde a uma pergunta só: **de onde o motor de recomendação do Wave pode tirar
sinal, hoje, legalmente, sem servidor obrigatório e sem quebrar a GPLv3.** Ele não decide o motor —
isso é o documento 09 e seguintes.

---

## 1. A confusão que precisa morrer antes da decisão

O pedido original mistura seis coisas diferentes sob o nome "API de música". Elas não são
intercambiáveis, custam coisas diferentes e resolvem problemas diferentes. Uma fonte pode ser
excelente numa categoria e inútil na outra — e é exatamente assim que se escolhe a fonte errada.

| Tipo de dado | O que é | Para que serve | Quem realmente entrega |
|---|---|---|---|
| **Identificação de gravação** | Um identificador estável para *esta* gravação (MBID, ISRC) | Deduplicar uploads, casar biblioteca local com catálogo, juntar histórico | MusicBrainz, AcoustID, ISRC (via metadados), Deezer |
| **Fingerprint** | Assinatura acústica do áudio (Chromaprint) | Dizer "este arquivo é aquela gravação" sem metadado | AcoustID |
| **Metadados** | Artista, álbum, ano, créditos, capa, gênero editorial | Enriquecer a tela, agrupar por artista/álbum real | MusicBrainz, Discogs, TheAudioDB, Deezer |
| **Mood / tag descritiva** | Rótulo humano ou estatístico: "melancólico", "dançante" | Filtro grosseiro, rádio por clima | Last.fm (tags), AcousticBrainz (modelos), Essentia (classificadores), Deezer (playlists editoriais) |
| **Similaridade declarada** | A fonte *afirma* "A é parecido com B" | Semear rádio a partir de uma faixa/artista | ListenBrainz, Deezer (`/related`), Last.fm (`similar`), Spotify (fechado) |
| **Co-ocorrência** | "Quem ouviu A também ouviu B", contado a partir de escutas reais | O sinal mais honesto de gosto coletivo | ListenBrainz, LFM/MLHD (dumps), Last.fm (fechado) |

Duas consequências que valem mais que qualquer tabela:

1. **Similaridade declarada ≠ co-ocorrência.** A primeira é opinião (ou modelo) de alguém; a segunda é
   comportamento medido. O Wave hoje usa as duas sem distingui-las, e o resultado é que uma playlist
   editorial da Deezer e um "quem ouviu isso ouviu aquilo" entram no mesmo balde.
2. **Metadado não é recomendação.** MusicBrainz é imbatível em identificação e capa, e não tem
   nenhuma opinião sobre o que combina com o quê. Usar MusicBrainz para "descobrir música" é usar o
   dicionário como romance.

E uma terceira, que é a que mais dói: **o Wave já recebe sinal de recomendação de altíssima qualidade
do próprio YouTube Music e o descarta.** Isso está no documento 08. Nenhuma fonte externa desta lista
chega perto da cobertura e da atualidade do sinal que o app já tem em mãos.

---

## 2. Veredito em uma tabela

Legenda de risco de descontinuação: **baixo** (MetaBrainz/fundação, CC0), **médio** (empresa
pequena, sem licença clara), **alto** (fechou para novos, virou pago, ou some sem aviso).

| Fonte | Existe hoje | Aceita dev novo | Conta/usuário | Tipo de dado | Licença para uso em app público | Brasil | Risco | Veredito |
|---|---|---|---|---|---|---|---|---|
| MusicBrainz | sim | sim, sem chave | não | identificação + metadado | CC0 (core) / CC BY-NC-SA (resto) | médio | baixo | **usar** |
| ListenBrainz | sim | sim, token grátis | opcional | similaridade + co-ocorrência | CC0 (dados de escuta) | fraco | baixo | **usar** |
| AcoustID | sim | sim, chave de app | não (até 2026-12-31) | fingerprint → MBID | aberta, mas exige chave de usuário a partir de 2027 | n/a | médio | **usar com prazo** |
| Deezer | sim | sim (`app_id`) | não para leitura | metadado + similaridade + editorial | **não concede licença**; proíbe base própria e cópia local | forte | alto | só em tempo real |
| Discogs | sim | sim, token | sim | metadado + gênero/estilo | restritiva, redistribuição de imagens proibida | médio (físico) | médio | opcional |
| TheAudioDB | sim | sim, chave grátis `123` | não | metadado + "mood" raso | não trata licença comercial | fraco | médio | opcional, baixa prioridade |
| Wikidata | sim | sim, sem chave | não | relações factuais (gênero, membro, influência) | CC0 | fraco | baixo | opcional, custo alto |
| Last.fm | sim, **pago** | **não na prática** | sim | tags + similaridade + co-ocorrência | fechada | fraco | **alto** | **descartar** |
| Spotify Web API | sim | sim, mas capada | sim (OAuth) | audio features + similaridade | proíbe cache, redistribuição e treino | forte | alto | **descartar** |
| Apple Music API | sim | sim, US$ 99/ano | sim (MusicKit + token de usuário) | similaridade + editorial | proíbe cache em massa e treino | forte | alto | **descartar** |
| Qobuz | parceiro | não público | sim | metadado + editorial | fechada | fraco | alto | **descartar** |
| ReccoBeats | sim | sim | não claro | audio features + recomendação | sem licença declarada, fonte não divulgada | desconhecido | alto | **não usar** |
| AcousticBrainz | base congelada | n/a | n/a | mood/tonal por modelo | **CC0** | fraco | n/a | morta como serviço, útil como dump |
| Essentia | sim | sim (local) | não | mood por modelo próprio | **AGPLv3 + modelos CC BY-NC-SA** | n/a | n/a | incompatível com GPLv3 |
| Audio Commons | **fora do ar** | n/a | n/a | (metadado + áudio Creative Commons) | n/a | n/a | n/a | **descartar** |
| Music4All | não verificável em 2026-12-27 | n/a | n/a | co-ocorrência | não verificada | n/a | alto | **descartar** |
| Million Song Dataset | site recusa conexão | n/a | n/a | audio features + tags legadas | por componente, com cláusula Echo Nest que veda armazenamento | fraco | alto | **descartar** |
| LFM-1b / LFM-2b | -2b **retirado por licença** | n/a | n/a | co-ocorrência | retirada | n/a | n/a | **descartar** |
| MLHD / MLHD+ | sim, download aberto | aberto | n/a | co-ocorrência com MBID | licença não declarada na página; uso acadêmico não comercial | fraco | médio | só para avaliar offline |

---

## 3. Fichas fonte a fonte

### 3.1 MusicBrainz — a espinha dorsal de identificação

Verificado em `musicbrainz.org/doc/About/Data_License` em 2026-12-27.

- **Existe e aceita desenvolvedor novo.** Leitura de dados não exige chave. Escrita exige conta e
  token; não é o caso do Wave.
- **Limite:** 1 requisição por segundo por IP, dura. Exige `User-Agent` descritivo. Autenticação por
  *digest* foi marcada para remoção em **agosto de 2027** — não afeta o Wave, que só lê.
- **Licença — a parte que importa:**
  - **Core data: CC0.** "Effectively placing the data into the public domain." Redistribuição
    comercial e não comercial sem atribuição. Isso é o que o Wave pode embutir ou cachear sem medo.
  - **Dados suplementares: CC BY-NC-SA 3.0.** Inclui os *replication packets* do Live Data Feed e a
    documentação. **Não comercial**, com atribuição e copyleft sobre derivados.
  - Código do servidor: GPLv2. Capas: Cover Art Archive, licença separada — **não** entram na CC0.
- **Custo:** grátis para uso não comercial. Uso comercial precisa de plano pago MetaBrainz.
- **Brasil:** cobertura real e crescente em MPB, rock e samba canônico; fraca em sertanejo
  universitário, pagode de balada, funk carioca e gospel. Não é fonte de descoberta — é fonte de
  *identidade*.
- **Risco:** baixo. É fundação (MetaBrainz), financiada por doação e por licença comercial.
- **Para o Wave:** é a única fonte que pode ser **embutida** no app sem discussão jurídica (core CC0).
  Serve para deduplicar gravação, ligar artista a álbum de verdade e ancorar o perfil de gosto em
  MBIDs estáveis. Não serve como sinal de recomendação.

### 3.2 ListenBrainz — o melhor sinal aberto de gosto coletivo

- **Existe e aceita dev novo.** API em `api.listenbrainz.org/1`, versão 1 estável. Token pessoal
  gratuito; leitura pública não exige. **1 chamada por segundo**, cabeçalhos `X-RateLimit-*`,
  `User-Agent` obrigatório.
- **Dados:** o próprio site declara, no rodapé de todas as páginas, que **dados de escuta e texto do
  usuário são públicos sob CC0** (verificado por `WebSearch` em 2026-12-27; a página `/data` é
  renderizada por JS e não devolveu conteúdo a fetch automatizado, e as URLs de documentação de dumps
  testadas retornaram **404** — a lista de dumps em si é **documentação não localizada** nesta data).
- **O que entrega de fato:** *similaridade declarada* e *co-ocorrência* via LB Radio
  (`/1/explore/lb-radio?prompt=...&mode=easy|medium|hard`) e os endpoints de artistas similares.
  É o único sinal de gosto coletivo aberto e licenciado que sobrou depois do fechamento do Last.fm.
- **Brasil:** base de usuários pequena e muito anglófona. Co-ocorrência para música brasileira
  popular é esparsa — o risco concreto é o LB Radio devolver catálogo indie internacional para um
  pedido de "sertanejo".
- **Risco:** baixo (MetaBrainz), mas **dependência de terceiro**: um endpoint de rádio pode mudar de
  heurística sem aviso, e a latência não é garantida.
- **Para o Wave:** o app já integra LB Radio (`ListenBrainzClient.fetchLbRadio`). É a fonte com
  melhor relação esforço/proveito **para descoberta fora do YTM** — mas o motor não pode depender
  dela para tocar; precisa de fallback local imediato (o briefing já exige: o motor nunca bloqueia o
  início do playback).

### 3.3 AcoustID — fingerprint, com prazo de validade para o modelo atual

- **Existe.** Registro de chave de aplicação aberto; ~3 requisições/segundo; uso não comercial
  gratuito (`acoustid.biz` para comercial).
- **Mudança com data:** a partir de **2027-01-01**, consultas passam a exigir **chave de usuário**
  (erro 21 sem ela). Verificado em 2026-12-27. Um app que hoje só manda a chave de aplicação quebra
  em quatro dias a partir desta data.
- **O que entrega:** fingerprint (Chromaprint) → MBID da gravação. **Não entrega** mood, gênero nem
  similaridade.
- **Para o Wave:** resolve um problema que o app tem hoje — arquivos locais sem metadado confiável e
  uploads duplicados (o documento 08 documenta que `seconds = 0` em `musicTwoRowItemRenderer` já
  quebra a deduplicação por duração). Fingerprint resolve isso de forma definitiva. Custo: precisa
  enviar áudio ao serviço — o que **conflita com "privacidade por padrão"** e tem de ser opt-in
  explícito, com fingerprint calculado no aparelho.
- **Licença dos resultados:** não é CC0; o serviço é gratuito para uso não comercial. **A licença
  específica dos dados de retorno não está declarada na página de registro** — "documentação não
  localizada" em 2026-12-27. Tratar como "consulta em tempo real, sem armazenar base derivada".

### 3.4 Deezer — a melhor API viva que o Wave não pode usar como base

- **Existe e aceita dev novo** com `app_id`; leitura pública não exige usuário. Rate limit publicado:
  **50 requisições por 5 segundos** por IP para chamadas sem autenticação de usuário.
- **O que entrega:** metadado rico, `/track/{id}/related` (similaridade **declarada por algoritmo
  da Deezer**), charts e playlists editoriais (incluindo Brasil), preview de 30 s.
- **O bloqueio está na licença, não na API.** A documentação de termos **não concede licença**: dá
  um direito pessoal, não exclusivo e revogável; **proíbe explicitamente constituir base de dados
  separada, manter cópia local, uso comercial e uso para treinar IA/TDM**. Reprodução só pelo widget
  oficial. Foro francês.
- **Consequência dura:** a tentação de "baixar o catálogo da Deezer uma vez e usar local offline" é
  exatamente o que os termos vedam. Qualquer cache de metadado Deezer no aparelho é uso de cópia
  local.
- **Brasil:** cobertura forte, incluindo popular brasileiro. Isso torna o bloqueio mais frustrante,
  não menos real.
- **Para o Wave:** uso legítimo = chamada em tempo real para exibir (ex.: "relacionados") enquanto o
  app está na tela; nada de cache persistente, nada de base derivada, nada de alimentar o perfil com
  dados Deezer guardados. Dado o custo de conformidade e o ganho marginal sobre o que o YTM já
  entrega, a recomendação é **não construir nada em cima da Deezer**.

### 3.5 Discogs — metadado de físico, termos ilegíveis por automação

- **Existe e aceita dev novo** com token pessoal. Limites publicados: **60 req/min autenticado,
  25 req/min não autenticado**, com `User-Agent` + token obrigatórios (informação vinda de resultados
  de busca em 2026-12-27; a página `discogs.com/developers` respondeu **HTTP 403** a fetch
  automatizado — os **termos completos são documentação não localizada** nesta data).
- **O que entrega:** releases, créditos, selo, ano, gênero/estilo, e listas/coleções de usuário
  (co-ocorrência fraca e enviesada para colecionador).
- **Brasil:** bom em prensagem física histórica brasileira; irrelevante para lançamento digital.
- **Risco:** médio. A redistribuição de imagens é proibida; a de dados é restrita. Uso comercial
  exige contato.
- **Para o Wave:** só faz sentido se o produto abraçar "álbum físico/coleção". Para rádio, não.

### 3.6 TheAudioDB — pequeno, útil em capa, fraco em humor

- **Existe.** Chave gratuita literalmente `123`, **30 req/min** com resultados reduzidos; premium
  **US$ 8/mês** para 100 req/min (`theaudiodb.com/free_music_api`, verificado 2026-12-27; a página
  `api_guide.php` retornou 404).
- **O que entrega:** biografia, capa, logo, e um campo `Mood` — texto livre, preenchido à mão, sem
  taxonomia, cobertura irregular. Chamar isso de "dado de humor" é generoso.
- **Licença:** a gratuidade é declarada; **licença de redistribuição comercial não é tratada** na
  página. "Documentação não localizada".
- **Brasil:** fraco.
- **Risco:** médio/alto — projeto pequeno, financiado por assinatura.
- **Para o Wave:** no máximo, capa e biografia ao vivo. Não usar como sinal de recomendação.

### 3.7 Wikidata — CC0 e quase inútil sozinho

- **Existe.** REST e SPARQL (WDQS) abertos, sem chave. **Licença: CC0** para os dados estruturados.
  Os limites do WDQS **não estão na página de licenciamento** — "documentação não localizada" para
  os números exatos em 2026-12-27.
- **O que entrega:** relações factuais — gênero, membro de banda, influenciado por, prêmios. Não é
  co-ocorrência nem similaridade.
- **Brasil:** cobertura de artistas brasileiros existe em nível enciclopédico; gênero musical
  brasileiro é mal modelado (o item "sertanejo" não distingue as vertentes que importam).
- **Para o Wave:** CC0 é ótimo, mas o custo de construir um grafo de gosto a partir de Wikidata é
  alto e o retorno em recomendação é quase nulo. Não priorizar.

### 3.8 Last.fm — morta para um app público e gratuito

- **A API ainda existe.** A chave não. Desde **2026-12-01**, novas chaves de API exigem assinatura
  **Pro (€ 4,99/mês ou € 49,99/ano)** e **chaves existentes deixam de funcionar sem assinatura**.
  Isso atinge tanto *scrobbling* quanto leitura de metadado/recomendação. Fonte: anúncio do Last.fm
  citado em discussão de projeto consumidor (verificado por `WebSearch` em 2026-12-27); a página
  `last.fm/api` respondeu **HTTP 402 Payment Required** a fetch automatizado.
- **Impacto direto no Wave:** o app **não embarca chave** — `lastFmApiKey`, `lastFmSharedSecret` e
  `lastFmSessionKey` são digitados pelo usuário em `ScrobblingScreen.kt:39-217` e guardados em
  `ScrobbleStore.kt:16-87`; `MusicModel.kt:381-383` consome. Isso significa que, depois de
  2026-12-01, **cada usuário do Wave precisa de uma assinatura Pro do Last.fm** para conseguir uma
  chave de API própria, e as chaves antigas que já estão nos aparelhos param de funcionar quando a
  assinatura de quem as registrou cair. Não é bug do Wave; é o serviço deixando de ser gratuito para
  desenvolvedor individual. Um app GPL público não pode ratear assinatura nem pedir que o usuário
  pague para uma função secundária.
- **Licença:** fechada. Redistribuição de tags/similaridade proibida.
- **Para o Wave:** não construir nada novo em cima. Avaliar se o scrobbling continua viável (a
  resposta depende da conta que registrou a chave, não do código) e, se não, oferecer ListenBrainz
  como destino principal — que já está integrado e é CC0.

### 3.9 Spotify Web API — viva, porém capada exatamente no que interessa

- **Existe e aceita dev novo**, mas com OAuth de usuário e modo development limitado a 25 usuários
  por app até pedido de extensão aprovado.
- **Mudança de 2024-11-27**, ainda em vigor (verificada em 2026-12-27): endpoints de
  `related-artists`, `recommendations`, `audio-features`, `audio-analysis`, playlists editoriais e
  de categoria, e previews de 30 s em multi-get ficaram **fechados para apps registrados a partir
  dessa data** e para apps em modo development sem extensão aprovada. Apps com acesso estendido
  prévio não foram afetados.
- **Termos:** proíbem armazenar/cachear além do necessário para exibir, proíbem redistribuir e
  proíbem usar conteúdo para treinar modelo.
- **Consequência:** para o Wave (app novo, público, sem servidor), os três endpoints que dariam
  sinal útil estão fechados. **Descartar.**

### 3.10 Apple Music API — tecnicamente boa, economicamente impossível

- **Existe.** Exige **Apple Developer Program pago: US$ 99/ano individual, US$ 299/ano
  organização**, mais chave MusicKit. `/v1/me/recommendations` exige **token de usuário** (Music User
  Token), não só o token de desenvolvedor.
- **Termos:** conteúdo não pode ser revendido, redistribuído nem usado para treinar modelo; cache em
  massa vedado.
- **Ressalva de método:** a página `developer.apple.com/documentation/applemusicapi` é renderizada
  por JS e devolveu apenas o título a fetch automatizado. O parágrafo acima reflete os termos
  públicos conhecidos, mas **a leitura direta da página não foi confirmada em 2026-12-27** — tratar
  os números como "a reconfirmar" antes de qualquer decisão.
- **Para o Wave:** US$ 99/ano pagos pelo desenvolvedor, para um app gratuito e GPL, sem poder cachear
  nem redistribuir. **Descartar.**

### 3.11 Qobuz — não é uma API pública

- **Não há portal de desenvolvedor público.** `qobuz.com/us-en/developer` retornou **404** em
  2026-12-27; a via conhecida é contato comercial para parceiros. "Documentação não localizada".
- **O que o Wave faz hoje:** `QobuzAddonSource.kt` não fala com a Qobuz oficial — usa um **relay de
  terceiro** (`https://qbz-api.fly.dev`, `DEFAULT_QOBUZ_ADDON_URL`) configurável pelo usuário. Isso é
  uma dependência de disponibilidade e de confiança de um serviço alheio, não uma integração
  licenciada.
- **Para o Wave:** nada de recomendação. Manter o add-on como está (opcional, configuração do
  usuário) e deixar claro que não é fonte de sinal.

### 3.12 ReccoBeats — grátis, sem licença declarada, fonte desconhecida

- **Existe e se anuncia "completely free"** (LatteBits), oferecendo audio features e recomendações.
- **O problema não é preço, é proveniência:** **de onde vêm os dados não é divulgado**, e a licença de
  uso/redistribuição **não está declarada** na documentação pública — "documentação não localizada"
  em 2026-12-27. Há página de termos, mas ela não estabelece licença de dados.
- **Para o Wave:** um app público GPL não pode embutir dados de origem desconhecida e licença
  indefinida. Se algum dia for usado, só em tempo real e nunca alimentando base derivada. **Não usar.**

### 3.13 AcousticBrainz — morta como serviço, excelente como dump CC0

- **Coleta descontinuada em 2022**, estatísticas congeladas em **2022-07-06**; os dados continuam
  baixáveis. **Licença: CC0** — a melhor licença de toda esta lista para dado de humor.
- **O que entrega:** features tonais e classificadores de humor/estilo por gravação (modelos
  Essentia), o único corpus aberto de "humor computado" com licença limpa.
- **Limite fatal:** cobertura encerrada em 2022 e enviesada para repertório ocidental — lançamento
  brasileiro de 2023 em diante simplesmente não está lá.
- **Para o Wave:** não é fonte viva. Serve como **verdade de avaliação offline** (documento 09) e,
  talvez, como semente de um modelo local que o app rode no aparelho para as faixas que faltam.

### 3.14 Essentia — ótimo tecnicamente, incompatível com a GPLv3 do Wave

- **Existe e é local** (biblioteca C++/Python, sem API de rede, sem conta, sem limite de chamadas).
- **Licença:** **AGPLv3** para uso não comercial, com licença comercial sob consulta. Os
  **modelos pré-treinados são CC BY-NC-SA 4.0**, com opção proprietária.
- **Por que isso barra:** o Wave é **GPL-3.0-or-later** e público. AGPLv3 é incompatível com GPLv3
  para obra combinada; e CC BY-NC-SA 4.0 adiciona restrição de uso comercial, que a GPLv3
  explicitamente proíbe acrescentar. Além disso, as dependências de terceiro (FFTW, Chromaprint,
  FFmpeg, Taglib) não são sublicenciáveis nos termos que o Essentia pressupõe.
- **Para o Wave:** **não embarcar**. Se algum dia houver análise local de áudio, ela precisa ser
  escrita com biblioteca de licença compatível (por exemplo Chromaprint, LGPL/MPL, via AcoustID) ou
  carregada pelo usuário por fora do APK.

### 3.15 Audio Commons — fora do ar

- `audiocommons.org` não respondeu em 30 s em 2026-12-27 (**sem resposta**, não 404). O projeto de
  metadado/áudio Creative Commons que ele representava deve ser tratado como **dormente ou morto**.
  **Descartar.**

### 3.16 Music4All — não verificável

- A página do dataset (`sites.google.com/view/music4all`) devolveu corpo vazio (apenas o esqueleto do
  Google Sites) e o registro no Zenodo retornou **HTTP 500** em 2026-12-27. Tamanho, composição e
  licença **não confirmados** — "documentação não localizada".
- Mesmo que estivesse disponível, é dataset acadêmico de avaliação, não serviço. **Descartar.**

### 3.17 Million Song Dataset — legado, sem licença utilizável

- **O site canônico (`millionsongdataset.com`) não aceita conexão HTTPS** (upgrade resultou em
  `ECONNREFUSED`), então a disponibilidade atual **não foi confirmada** em 2026-12-27.
- **A licença é por componente** e o componente Echo Nest é o problema: o acordo da API Echo Nest
  veda **armazenamento persistente** além de cache efêmero, é não comercial e não sublicenciável. As
  tags herdadas do MusicBrainz são CC BY-NC-SA 2.0.
- **Para o Wave:** um dataset de 2011, sem áudio, com features que o próprio provedor extinguiu. Não
  há motivo para usar. **Descartar.**

### 3.18 LFM-1b / LFM-2b — retirado

- A página do **LFM-2b** declara que o dataset **"não está mais disponível para download por questões
  de licença"** (≈ 2 bilhões de eventos, 120.322 usuários, ~50 milhões de faixas, com demografia e
  URIs Spotify na época em que existia). Verificado em 2026-12-27.
- **LFM-1b:** a disponibilidade hoje **não foi confirmada** — "documentação não localizada".
- **Descartar** como fonte de produto. Continua valendo como benchmark histórico publicado.

### 3.19 MLHD / MLHD+ — o maior corpus de co-ocorrência, licença nebulosa

- **MLHD:** ~27 bilhões de eventos de escuta do Last.fm **com MBIDs do MusicBrainz**, download por
  Globus a partir da Compute Canada, com atributos demográficos e comportamentais.
- **MLHD+** (re-lançamento corrigido): baixável em
  `data.musicbrainz.org/pub/musicbrainz/listenbrainz/mlhd/`, 16 arquivos tar, colunas
  `timestamp, MBIDs de artista, MBID de release, MBID de recording`, snapshot do MusicBrainz de
  **março de 2023**.
- **Licença: não declarada na página de download.** Os agradecimentos e o contexto acadêmico apontam
  uso **não comercial**; isso é insuficiente para embarcar num app público. "Documentação não
  localizada".
- **Para o Wave:** excelente para **avaliar offline** um modelo de co-ocorrência (documento 09) — dá
  para medir se "quem ouviu A ouviu B" melhora a rádio do app. Inutilizável para embarcar no APK.
  Nota de cobertura: é Last.fm, portanto enviesado para fora do Brasil.

---

## 4. Fontes que morreram ou fecharam, em resumo

| Fonte | Estado em 2026-12-27 | Efeito prático |
|---|---|---|
| Last.fm | chaves pagas desde 2026-12-01; existentes sem assinatura param | scrobbling e leitura inviáveis como serviço gratuito de app público |
| AcousticBrainz | coleta encerrada em 2022 | só dump CC0, cobertura congelada |
| Audio Commons | site sem resposta | projeto morto para efeito prático |
| Music4All | site vazio, Zenodo 500 | indisponível |
| Million Song Dataset | site recusa HTTPS; Echo Nest veda armazenamento | inutilizável |
| LFM-2b | retirado por licença | indisponível |
| Spotify (features/similaridade) | fechado a apps novos desde 2024-11-27 | sem sinal |
| Qobuz | sem API pública | sem sinal |
| ReccoBeats | sem licença/proveniência | inutilizável em app público |
| Essentia | AGPLv3 + modelos NC | incompatível com GPLv3 |

Um padrão a registrar, porque deve guiar as próximas escolhas: **o sinal de recomendação de terceiro
está fechando, não abrindo.** Entre 2024 e 2026 fecharam/acabaram Spotify features, Last.fm barato,
AcousticBrainz e Audio Commons. O que sobrou aberto é o ecossistema MetaBrainz (MusicBrainz,
ListenBrainz, AcousticBrainz, MLHD+) e a Deezer, cuja licença não permite base derivada. Isso elimina
qualquer arquitetura em que o Wave dependa de uma API de recomendação de terceiro como caminho
principal — e reforça que o motor tem de ser **local, com o sinal que o próprio app já coleta**.

---

## 5. Licença e risco: o que pode entrar num app GPLv3 público

O Wave é **GPL-3.0-or-later**, distribuído em repositório público, sem cobrança. Três regras práticas
decorrem disso, e uma delas é contraintuitiva.

**5.1 — Pode embutir e redistribuir sem discussão.** Só dado **CC0**:
MusicBrainz **core**, ListenBrainz (escuta e texto), AcousticBrainz, Wikidata. CC0 é compatível com
GPLv3 porque não impõe condição nenhuma. Se o Wave quiser mandar um seed de identificação de gravação
dentro do APK, é daqui que ele sai.

**5.2 — Pode consultar em tempo real, mas não embutir.** Tudo que é **CC BY-NC-SA** (dados
suplementares do MusicBrainz, tags MB do MSD, modelos do Essentia) e tudo que é **AGPLv3** entra em
conflito com a GPLv3 do Wave, porque essas licenças **acrescentam restrições** — e a GPLv3 proíbe
acrescentar restrição a uma obra combinada. A leitura correta: um app gratuito talvez se defenda como
"não comercial", mas **a GPLv3 concede a todo destinatário o direito de usar comercialmente**, e é
esse direito que a cláusula NC anula. Não se embarca material NC num app GPL e se considera seguro.
Se for indispensável, o dado entra **em tempo real por rede ou por download iniciado pelo usuário**,
nunca no APK nem na base que o app distribui.

**5.3 — Não pode cachear nem redistribuir.** Deezer, Spotify, Apple Music, Last.fm, Discogs
(imagens) e ReccoBeats. Aqui o verbo "cachear" é o que engana: **gravar metadado em disco para
funcionar offline já é fazer uma cópia local**, e é isso que os termos da Deezer vedam
nominalmente. Para essas fontes, a única forma de conformidade é a resposta ser usada para desenhar a
tela e esquecida.

**5.4 — O perfil de gosto computado no aparelho não é redistribuição.** Este é o ponto mais
importante e o mais mal entendido. Calcular `UserTasteProfile`, `ListeningSessionTracker` e o motor
de rádio **localmente, por usuário, sem enviar nada a servidor nenhum**, não redistribui dado de
ninguém — nem de catálogo, nem de escuta. O risco aparece só se o Wave passar a publicar, empacotar
ou subir esses perfis (modelo compartilhado, snapshot em repositório, telemetria). Enquanto o
princípio "processamento local, nada sai do aparelho" do briefing for mantido, o motor pode usar o
sinal que o app já tem do YouTube Music sem discussão de licença — o problema do YTM é técnico (o
parser descarta o sinal, ver documento 08), não jurídico.

**5.5 — Três armadilhas operacionais para vigiar no CI.**
1. **Chave de aplicação embarcada.** Qualquer `apiKey`/`sharedSecret` de terceiro dentro do APK de um
   app público é pública. O Wave hoje está limpo nesse ponto — as credenciais do Last.fm e o token do
   ListenBrainz são digitados pelo usuário (`ScrobbleStore.kt:16-87`) e ficam no aparelho. Manter
   assim: nenhuma fonte desta lista deve entrar com chave de aplicação no repositório.
2. **`User-Agent` identificável.** MusicBrainz, ListenBrainz e AcoustID exigem UA descritivo e
   bloqueiam UA genérico. Isso é bom: dá para rastrear abuso do app e reagir.
3. **Rate limit como bug de produto.** MusicBrainz a 1 req/s e ListenBrainz a 1 req/s não são
   números para "respeitar depois": num cold start com várias telas, estourar o limite vira falha
   visível. Qualquer uso dessas fontes precisa de fila única com espaçamento no cliente — e o app já
   tem o andaime (`QaAudit`, contadores de `revalidate`/`httpStarted`) para medir isso.

---

## 6. As três fontes que valem

1. **ListenBrainz** — a única fonte de *co-ocorrência/similaridade* aberta, licenciada (CC0) e
   gratuita que sobrou. Já integrada (`ListenBrainzClient.fetchLbRadio`). É o complemento natural do
   sinal interno do YTM, e o substituto do Last.fm para escuta social. Ressalva: cobertura brasileira
   fraca, então precisa de fallback local e de um filtro que impeça a rádio de "virar indie
   internacional" ao pedir sertanejo.
2. **MusicBrainz (core, CC0)** — identificação de gravação, artista e álbum de verdade. É o que
   conserta a deduplicação do Wave, hoje quebrada por `seconds = 0` em itens de duas linhas
   (documento 08) e pela perda de créditos de artista. É a única fonte que pode ser embutida no APK.
3. **AcoustID** — fingerprint para casar biblioteca local e uploads duplicados sem depender de
   metadado. Ganha prioridade porque resolve um defeito real e medido. Ressalvas: exige opt-in por
   privacidade (manda áudio a terceiro) e **muda de contrato em 2027-01-01**, quando consultas
   passarem a exigir chave de usuário.

Fora dessas três, o que existe é metadado exibível sob termos restritivos (Deezer) ou sinal fechado
(Spotify, Apple, Last.fm, Qobuz) ou corpus para avaliar offline (AcousticBrainz, MLHD+).

---

## 7. Lacunas de verificação (para fechar antes de qualquer decisão final)

Todas com data de 2026-12-27 e motivo declarado, conforme a regra do briefing:

| Item | Estado | Motivo |
|---|---|---|
| MusicBrainz — limites do Live Data Feed e fronteira exata core/suplementar | parcial | página aponta para doc do banco, não lida |
| ListenBrainz — lista e licença explícita dos dumps públicos | **não localizada** | `/data` é JS-only; duas URLs de docs retornaram 404 |
| ListenBrainz — licença dos endpoints de similaridade | **não localizada** | só a API raiz foi lida; o CC0 do rodapé cobre "listen data and text" |
| AcoustID — licença dos dados de retorno | **não localizada** | página de registro não trata |
| Discogs — termos completos | **não localizada** | `discogs.com/developers` → HTTP 403 (Cloudflare) |
| Deezer — números exatos de rate limit por rota | parcial | 50/5 s sem usuário; tabela por rota não lida |
| Apple Music — termos de cache/redistribuição | **não confirmado** | página JS-only; conteúdo atual é conhecimento público, não leitura direta |
| Qobuz — existência de API pública | **não localizada** | `qobuz.com/.../developer` → 404 |
| Million Song Dataset — disponibilidade hoje | **não confirmado** | site força HTTP e recusa conexão HTTPS |
| Music4All — tamanho e licença | **não localizado** | Google Sites vazio; Zenodo HTTP 500 |
| LFM-1b — disponibilidade hoje | **não confirmado** | só a página do LFM-2b foi lida |
| MLHD/MLHD+ — licença de uso | **não localizada** | página de download não declara licença |
| Wikidata — limites do WDQS | **não localizado** | não estão na página de licença |
| Audio Commons — estado do projeto | **não confirmado** | site sem resposta em 30 s |
| Last.fm — texto oficial do anúncio de 2026-12-01 | **não localizado** | `last.fm/api` → HTTP 402; fato sustentado por fonte secundária |
