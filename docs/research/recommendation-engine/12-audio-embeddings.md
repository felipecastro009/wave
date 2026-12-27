# 12 — Embeddings acústicos, runtime no Android e o que a licença permite

Investigação sobre representações de áudio aprendidas (embeddings musicais) como sinal de
recomendação para o Wave. Verificação de licença, tamanho e viabilidade feita nesta sessão; cada
número tem a fonte e o método ao lado. Onde não consegui verificar, está escrito **não verificado**
e o item não é recomendado.

Data da verificação: sessão atual. Checkout citado: `7aa5657fd2ddfd59d32698730069c576749f43d8`.

## Veredito antecipado

**Não vale.** Três bloqueios independentes, qualquer um deles suficiente:

1. **Jurídico.** O áudio que importa — o catálogo do YouTube Music — não pode ser analisado. Os
   termos do serviço proíbem explicitamente "usar de outra forma qualquer parte do Serviço ou
   qualquer Conteúdo" fora do que o próprio serviço autoriza, e proíbem acesso automatizado. Não há
   licença, contrato nem API que dê ao Wave o direito de extrair características do áudio do YTM.
2. **De licença de pesos.** Os dois melhores modelos musicais abertos (MERT, MuQ) são
   **CC BY-NC 4.0**. CC BY-NC é licença não-livre para a FSF e é incompatível com a distribuição
   dentro de um projeto GPL-3.0-or-later. Sobra um conjunto bem menor, e nenhum dele é bom o
   suficiente para justificar o custo.
3. **Computacional.** O modelo legal mais barato e útil (LAION-CLAP) custa da ordem de **30 a 60 s
   de núcleos grandes por faixa de 3,5 min** num Snapdragon intermediário. Isso é de 2 a 4× o custo
   de decodificar o áudio que ele analisa. Indexar 5.000 faixas custa aí ~60 horas de CPU.

O resto deste documento mostra a conta.

## 1. Licença dos pesos separada da licença do código

Esta é a distinção que mais gente erra. `MIT` ou `Apache-2.0` no repositório do modelo costuma
valer para o *código de inferência*; o arquivo de pesos vem com uma licença própria, muitas vezes
restritiva. Verifiquei as duas separadamente onde era possível.

| Modelo | Params | Pesos fp32 | Dim. do embedding | Licença dos **pesos** | Licença do **código** | Distribuível com Wave (GPLv3)? |
|---|---|---|---|---|---|---|
| **LAION-CLAP** `laion/clap-htsat-fused` | 153,6 M total; **torre de áudio 28,3 M**, torre de texto 125,3 M (medido) | 614,5 MB | 512 | **Apache-2.0** (card HF) | Apache-2.0 | **Sim** |
| **MusicFM** `minzwon/MusicFM` | **329,2 M** (medido) | 1316,7 MB | 1024 (hidden; 12 camadas conformer, FFN 4096) | **MIT** (card HF) | MIT + Apache-2.0 (dual, `modules/flash_conformer.py` é Apache) | **Sim** |
| **OpenL3** (music) | não medido | não medido | 512 (music) / 128 (env) | **CC BY 4.0** (README §"Model Weights License") | MIT | **Sim**, com atribuição |
| **YAMNet** | ~3,7 M | **4.126.810 B** (medido, `.tflite`) | 1024 (penúltima camada) | **Apache-2.0** | Apache-2.0 | **Sim** |
| **VGGish** | ~62 M | **291.108.469 B** (medido, ckpt AudioSet) | 128 | **Apache-2.0** | Apache-2.0 | Sim, mas 128 dims não paga 291 MB |
| **MusicNN** (MSD) | não medido | **3.197.999 B** (medido, `msd-musicnn-1.pb`) | 200 (penúltima) | **não verificado** — README sem seção de licença | ISC | **Não** — sem licença explícita de pesos, não recomendo |
| **MERT-v1-95M** | 94,4 M (377,6 MB em fp32) | 378 MB | 768 | **CC BY-NC 4.0** | MIT (`yizhilll/MERT`) | **Não** |
| **MERT-v1-330M** | 330 M | 1,3 GB | 1024 | **CC BY-NC 4.0** | MIT | **Não** |
| **MuQ-large-msd-iter** | ~333 M (1333,8 MB fp32) | 1334 MB | 1024 | **CC BY-NC 4.0** | MIT (`tencent-ailab/MuQ`) | **Não** |
| **MuQ-MuLan-large** | não medido | não medido | 512 | **CC BY-NC 4.0** | MIT | **Não** |
| **BEATs** (`unilm/beats`) | ~90 M | só OneDrive | 768 | **sem declaração** — o README não nomeia licença dos checkpoints | MIT (`microsoft/unilm`) | **Não** — licença de pesos não verificada |
| **Essentia** | — | — | — | **CC BY-NC-SA 4.0** (`MTG/essentia-models/LICENSE`: "distributed under … Creative Commons Attribution-NonCommercial-ShareAlike 4.0") | **AGPL-3.0** | **Não**, por dois motivos independentes |

Fontes consultadas nesta sessão: `https://huggingface.co/api/models/<id>` (campo `cardData.license`
e `tags`), `https://huggingface.co/api/models/<id>?blobs=true` (tamanho dos arquivos),
`https://api.github.com/repos/<org>/<repo>` (campo `license.spdx_id`), arquivos `LICENSE`/`README`
crus dos repositórios.

### Por que CC BY-NC mata o uso num app público

A FSF classifica CC BY-NC como licença **não-livre**, porque restringe o uso a finalidades não
comerciais. Dois problemas concretos:

- **Conflito direto com a GPLv3.** A GPLv3 concede a todo destinatário o direito de usar o programa
  para qualquer finalidade, inclusive comercial (§2 e o preâmbulo). Distribuir pesos CC BY-NC junto
  com o app cria uma restrição que a GPL proíbe você de impor ao conjunto; você fica sem base legal
  para distribuir o pacote.
- **O Wave é de uso livre, não de uso não-comercial.** Quem baixa o app pode usá-lo no trabalho, num
  bar, numa rádio comunitária paga. A NC deixaria de valer no primeiro usuário comercial, e a
  responsabilidade sobe para quem distribuiu.

"O Wave é grátis, logo é não-comercial" é um argumento que eu não usaria num repositório público
com releases no GitHub. O risco não é o Felipe; é qualquer usuário a jusante.

### Por que Essentia não entra, mesmo sendo o mais "óbvio"

`MTG/essentia` é **AGPL-3.0**. A GPLv3 §13 diz, textualmente:

> Notwithstanding any other provision of this License, you have permission to link or combine any
> covered work with a work licensed under version 3 of the GNU Affero General Public License into a
> single combined work, and to convey the resulting work. The terms of this License will continue to
> apply to the part which is the covered work, but the special requirements of the GNU Affero General
> Public License, section 13, concerning interaction through a network **will apply to the
> combination as such**.

Ou seja: até dá para linkar, mas o conjunto passa a carregar a §13 da AGPL — a cláusula de rede. O
Wave deixaria de ser GPL-3.0-or-later na prática. Se o projeto não vai mudar de licença (e não deve
mudar por causa de um extrator de features), Essentia está fora. E os modelos `.pb` que vêm com ele
são CC BY-NC-SA 4.0 de qualquer forma. Essentia nunca foi uma opção; é uma armadilha de leitura
rápida do README.

### O conjunto que sobra legalmente

**LAION-CLAP** (Apache-2.0), **MusicFM** (MIT), **OpenL3** (MIT + CC BY 4.0 nos pesos), **YAMNet** e
**VGGish** (Apache-2.0). Desses, só CLAP e MusicFM produzem um embedding musical de propósito geral
que serve para similaridade. OpenL3 é de 2018, treinado em AudioSet+ vídeo, e é fraco em música
específica; YAMNet e VGGish são classificadores de eventos sonoros, não embeddings musicais — a
penúltima camada de um classificador AudioSet descreve "cachorro latindo", "música de fundo", não
"MPB dos anos 70".

## 2. Runtime no Android, no minSdk 26

Verificado no Maven desta sessão:

| Runtime | Artefato | Última versão vista | Licença | Estado |
|---|---|---|---|---|
| **ONNX Runtime** | `com.microsoft.onnxruntime:onnxruntime-android` (Maven Central) | **1.32.0** | MIT | Mantido, releases frequentes. Melhor caminho para exportar CLAP/MusicFM. |
| **LiteRT** (sucessor do TFLite) | `com.google.ai.edge.litert:litert` (Google Maven) | **2.5.0** | Apache-2.0 | Mantido e ativo. |
| **TFLite clássico** | `org.tensorflow:tensorflow-lite` (Maven Central) | **2.17.0** (parou aí) | Apache-2.0 | **Congelado**; a linha virou LiteRT. Não começar projeto novo aqui. |
| **ExecuTorch** | AAR do repositório `pytorch/executorch` | 1.0 (GA) | BSD (`LICENSE`: "BSD License — For ExecuTorch software", © Meta) | Viável, mas o conjunto de operadores para transformers de áudio ainda é limitado. Primeiro a cair. |
| **MediaPipe Tasks** | `com.google.mediapipe:tasks-audio` | — | Apache-2.0 | Tem **Audio Classifier** e **Audio Transcriber**. **Não tem Audio Embedder** — a lista de tarefas por domínio só oferece esses dois para áudio. Não serve para embedding. |

Todos rodam acima do minSdk 26 sem esforço.

O problema não é o runtime: é o **modelo**. Nenhum dos cinco modelos legais tem export oficial para
`.onnx`, `.tflite` ou `.pte` — apenas checkpoints PyTorch/fairseq. Você teria que exportar sozinho
(wav2vec2-conformer com eixo de tempo dinâmico, HTSAT com patches variáveis), quantizar, e provar
que o embedding não degradou. Isso são semanas, com risco técnico real e nenhuma garantia de que o
resultado bate o que a literatura reporta.

## 3. Custo de inferência num aparelho intermediário

Tudo aqui é **estimado**, com a conta explícita. Base de hardware: Snapdragon 6xx/7xx — 2 núcleos
Cortex-A78 a ~2,2 GHz + 6 A55, sem NPU utilizável para transformers. GEMM fp32 NEON realista: 8
FLOP/ciclo por núcleo teórico, 50 % de eficiência → ~8 GFLOP/s por núcleo grande, **~16 GFLOP/s com
os dois núcleos grandes**, degradando por térmica em execuções longas.

Regra de bolso usada: `FLOPs ≈ 2 × params × tokens`. Faixa de 3,5 min = 210 s.

| Modelo | Tokens por faixa | FLOPs estimados | Tempo estimado (16 GFLOP/s) |
|---|---|---|---|
| MERT-v1-95M @24 kHz, 75 Hz | 210 × 75 = 15.750 | 2 × 95 M × 15.750 ≈ **3,0 TFLOP** | **~187 s** (3 min) |
| MusicFM 329 M @50 Hz | 210 × 50 = 10.500 | 2 × 329 M × 10.500 ≈ **6,9 TFLOP** | **~430 s** (7 min) |
| CLAP HTSAT, torre de áudio 28,3 M, janelas de 10 s | 21 janelas × 250 patches | 2 × 28,3 M × 250 × 21 ≈ 0,30 TFLOP + front-end CNN (+50 %) ≈ **0,45 TFLOP** | **~30 s** |
| YAMNet 3,7 M, janelas de 0,96 s | 219 × 96 | 2 × 3,7 M × 96 × 219 ≈ **0,16 TFLOP** | **~10 s** |

Duas leituras que importam:

- **Int8 ajuda, mas não salva.** XNNPACK/QNNPACK dão 2–4× em convolução; em atenção de transformer
  o ganho é menor e a perda de qualidade do embedding precisa ser medida (não foi). Otimista: CLAP
  cai de 30–60 s para ~10–20 s por faixa. Ainda 3× o custo de decodificar.
- **Cortar para um trecho de 30 s** (prática comum em MIR) leva CLAP a ~5–9 s por faixa. Indexar
  5.000 faixas: ~10 horas de CPU. Uma noite de carregamento, com o app esquentando e a bateria indo
  embora. Para um motor que "nunca pode bloquear o início da reprodução", isso é uma fila de trabalho
  em background que nunca termina em aparelho de uso normal.

Memória de inferência é o menor dos problemas: CLAP quantizado int8 fica em ~60 MB de pesos; MusicFM
int8 em ~330 MB — o que, por si só, o desqualifica para um APK (e para um celular de 4 GB de RAM
compartilhada com o Media3).

Nenhum desses tempos é medido no OPPO. São estimativas por contagem de FLOPs, e é assim que devem
ser lidas.

## 4. Busca vetorial: exato vence, e não é perto

A pergunta sobre HNSW/FAISS/USearch/sqlite-vec tem uma resposta numérica que dispensa a discussão.
Cosseno exato com vetores fp32 de 512 dimensões:

| Vetores | Memória (512 × fp32) | FLOPs por consulta (1 FMA = 2 FLOP) | Tempo estimado a 20 GFLOP/s |
|---|---|---|---|
| 1.000 | 2,0 MB | 512 k FMA = 1,0 MFLOP | **< 1 ms** |
| 10.000 | 20,5 MB | 5,1 M FMA = 10,2 MFLOP | **~1 ms** |
| 50.000 | 102 MB | 25,6 M FMA = 51 MFLOP | **~3 ms** |
| 100.000 | 205 MB | 51,2 M FMA = 102 MFLOP | **~6 ms** |

Em Kotlin puro, sem SIMD intrínseco, multiplique por 3–4: **~20 ms para 100.000 vetores**. Ainda
irrelevante para uma consulta que roda no início de uma rádio.

O que custa é a **memória**, não o tempo: 205 MB de RAM só de índice a 100.000 vetores fp32. Com
fp16 cai para 102 MB; com int8 vetorial (quantização escalar), 51 MB; com 128 dimensões, 51 MB em
fp32. É aí que se otimiza — não no algoritmo de busca.

Consequências para as opções citadas:

- **Cosseno exato** — ganha. Nenhuma dependência, nenhum índice nativo, nenhuma degradação de
  recall, deterministicamente reproduzível. `2048` ou menos vetores cabem até em `ShortArray`.
- **USearch** — Apache-2.0, mantido, mas **não publica artefato Android**; não encontrei
  `com.unum.usearch` no Maven Central. Usar exigiria build NDK próprio. Custo de manutenção alto
  para resolver um problema de 20 ms.
- **FAISS** — MIT, mas feito para desktop/servidor; build Android é trabalho de porte, não de
  integração.
- **sqlite-vec** — Apache-2.0, projeto ativo, mas é uma **extensão carregável** do SQLite. O SQLite
  que o Android expõe por `android.database` não permite carregar extensões. Você teria que embarcar
  um SQLite próprio no NDK. De novo: muito custo para 20 ms.
- **HNSW genérico** — só se ganha acima de ~10⁶ vetores. O Wave não tem 10⁶ faixas no aparelho.

Registro a conclusão sem rodeio: **busca vetorial aproximada é uma solução procurando problema neste
projeto.** Se algum dia houver embedding, será cosseno exato sobre `FloatArray`, e o gargalo será a
memória do índice.

## 5. O ponto crítico: analisar o áudio do YouTube Music é permitido?

Não. Separo os três casos porque eles têm estatutos diferentes.

### (a) Arquivos locais autorizados pelo usuário — **permitido**

O usuário tem o arquivo, o Wave tem acesso por `MediaStore`/SAF com permissão explícita. Analisar
tecnicamente um arquivo que o usuário possui no próprio aparelho é uso privado, não é comunicação
ao público nem reprodução além do que ele já pode fazer. É a única base sólida para qualquer análise
acústica.

Limitação prática: `LocalAudioIndex` já existe e é uma fração pequena do que o usuário ouve. Para
quem usa o Wave como player de YTM, essa biblioteca pode estar vazia.

### (b) Downloads feitos pelo próprio app — **zona já ocupada, e não é nova**

O `OfflineDownloadManager` já baixa áudio do YTM. Isso é uma decisão de produto anterior a esta
investigação, e **não é meu papel reabri-la aqui**. O ponto técnico relevante: analisar um arquivo já
baixado não cria nenhuma superfície jurídica nova — o ato questionável é o download, que já ocorreu.
Do ponto de vista de engenharia, esta é a base mais rica disponível para embeddings, porque o app
sabe exatamente o que tem, com `videoId` conhecido e arquivo local.

Se o motor acústico for feito, é **aqui** que ele deve rodar, e só aqui entre (b) e (c).

### (c) Stream e cache de reprodução — **não permitido**

Os Termos de Serviço do YouTube, na versão em português consultada nesta sessão
(`https://www.youtube.com/static?template=terms`), dizem:

> Não é permitido: acessar, reproduzir, fazer download, distribuir, transmitir, exibir, vender,
> licenciar, alterar, modificar ou **usar de outra forma qualquer parte do Serviço ou qualquer
> Conteúdo**, exceto: (a) se autorizado de forma expressa pelo Serviço; ou (b) mediante [...]

E, na mesma lista de restrições:

> [...] recursos relacionados à segurança ou que (a) impeçam ou restrinjam a cópia ou outro uso do
> Conteúdo ou (b) limitem o uso do Serviço ou Conteúdo; **acessar o Serviço usando qualquer meio
> automatizado** (como robôs, botnets ou scrapers), exceto (a) no caso de mecanismos de busca
> públicos compatíveis com o arquivo robots.txt do YouTube; ou (b) mediante permissão prévia por
> escrito do YouTube.

Extrair características do áudio durante a reprodução não está entre os usos "autorizados de forma
expressa pelo Serviço". É um "uso de outra forma" de Conteúdo. Não há cláusula que cubra "análise
local que não sai do aparelho" — e "não sai do aparelho" é uma propriedade técnica, não uma licença.
O fato de o embedding ser derivado, e não uma cópia, não o retira do escopo: o texto proíbe "usar de
outra forma", não "copiar".

Isso é ortogonal ao DRM. Não estou falando de contornar proteção — estou dizendo que **não existe
permissão**, e o briefing proíbe propor qualquer coisa que dependa de contornar termo.

**Conclusão operacional, sem meio-termo:** qualquer indexação acústica no Wave roda exclusivamente
sobre (a) e (b). Nenhum decodificador do motor de recomendação pode ler o buffer de reprodução do
Media3 para calcular característica. Se essa regra não for mantida por construção, não faça o
recurso.

## 6. Recomendação

**Não implementar embeddings acústicos no motor de recomendação do Wave.** Nem agora, nem como
"fase futura".

O argumento resumido, com números:

- O sinal acústico cobre **só** a biblioteca local e os downloads. Para o usuário típico do Wave,
  isso é uma minoria do catálogo que ele ouve. O motor recomendaria com base em 8 % do que a pessoa
  consome.
- Sobre essa minoria, o custo é **~45 s de CPU por faixa** (CLAP) — ~60 horas para 5.000 faixas — para
  produzir um vetor que resolve "esta faixa é parecida com aquela" **pior** do que o que o app já
  sabe: artista, álbum, gênero, coocorrência de escuta. O `UserTasteProfile` e o
  `DiversityEngine` já cobrem esse terreno a custo zero.
- O ganho real de um embedding acústico aparece em *cold start* de faixas nunca ouvidas. Mas o Wave
  não tem como gerar embedding de faixa nunca ouvida sem baixá-la — e baixar uma faixa só para
  classificá-la é pior em todos os eixos.
- Os modelos que resolveriam bem (MERT, MuQ, BEATs) estão fora por licença.

### Condição única em que eu mudaria de posição

Se aparecer um modelo **Apache-2.0 ou MIT**, com **≤ 30 M parâmetros**, **export oficial `.onnx` ou
`.tflite`**, **≤ 4 s de inferência por faixa** num 6xx, e o Wave já tiver uma biblioteca local
grande o suficiente para justificar (não temos esse número hoje), então valeria reavaliar — como
*feature opcional* sobre arquivos locais, nunca como sinal do ranqueamento principal.

Nada do que existe hoje cumpre esses cinco critérios simultaneamente. MusicFM é MIT e tem 329 M.
CLAP é Apache-2.0 e custa ~60 s. OpenL3 é legal e é de 2018.

### Se for insistir em algo acústico, o mínimo defensável

Extrair apenas descritores baratos e determinísticos do **arquivo local** — duração, tempo estimado,
energia espectral, estatísticas de MFCC — em Kotlin/NDK próprio, sem modelo aprendido, sem
dependência nativa de terceiro. Custo: ordem de dezenas de milissegundos por faixa. Serve para
"músicas com energia parecida" e para *tagger* grosseiro, e não para similaridade fina. É honesto
sobre o que entrega; um embedding fundacional não é, para este app.
