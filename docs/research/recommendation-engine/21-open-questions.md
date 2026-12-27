# Questões abertas

O que esta fase não conseguiu decidir, com o motivo e o que fecharia cada uma. Uma pergunta
aberta sem plano de fechamento é desculpa; todas aqui têm um.

## Bloqueadas por falta de execução em aparelho

**Q1 — O perfil vazio (ou congelado) acontece no uso real de Felipe?**
A prova estática é sólida (`MusicModel.kt:1925-1935`, consumidor único na tela de estatísticas),
mas há dois estados distintos e nenhum foi medido em campo: **vazio** em abertura fria, e
**congelado** depois de visitar a tela, porque o `StateFlow` preserva o último valor (correção da
revisão independente; a primeira versão dizia que ele voltava ao vazio).
Protocolo P1 em [16](16-experiments-and-benchmarks.md#e5--protocolos-que-exigem-aparelho-não-executados).
Fecharia com: log do tamanho de `topArtists` e da idade do snapshot na geração de cada rádio.

**Q1.1 — A memória de sessão ajuda ou atrapalha?**
A ablação em mundo sintético não decidiu: isolada, melhora 1,3 pp no gosto estável e piora 2,7 pp
na deriva. A resposta depende da frequência real de viradas de gosto — que ninguém mediu, porque
exige `sessionId` e `playOrigin`.
Fecharia com: Fase 1 do roadmap e, depois, ~4 semanas de M1/M2 por superfície com a flag ligada e
desligada alternando por sessão.

**Q2 — Quanto do skip é falha técnica?**
H8 está confirmada no código, não em número. Sem `endReason`, não há como saber se 5 % ou 40 %
dos skips são falha de rede, interrupção ou rejeição.
Fecharia com: Fase 1 do roadmap + duas semanas de uso.

**Q3 — O status de "reproduzido" no YTM volta e contamina o perfil?**
O app empurra histórico para o YTM (`SyncController.enqueueHistory`) e lê a home autenticada.
Se o YTM recomendar de volta o que o Wave marcou como tocado, há um laço externo que não
consigo ver do código. Não investigado nesta fase.
Fecharia com: comparar `related` autenticado vs anônimo para a mesma seed, com conta de teste.

**Q4 — O desempenho no OPPO Find X9 Ultra e num aparelho de entrada.**
Só tenho a medição em Python ([15 §2](15-performance-and-privacy.md#2-o-que-foi-medido)). O
custo real em Kotlin/ARM não foi medido.
Fecharia com: macrobenchmark de `UserTasteProfile.compute` com 10 000 eventos reais.

## Bloqueadas por decisão de produto (não técnica)

**Q5 — O histórico é do aparelho ou da conta? — DECIDIDA em 2026-12-27**
Felipe escolheu o **escopo neutro**: a Fase 1 grava `accountScope` com a conta ativa, sem separar
retroativamente o que já existe. Isso evita migrar o banco duas vezes e mantém a porta aberta para
qualquer das duas respostas. Consequência aceita: o histórico anterior fica num escopo único, e
duas contas usadas no mesmo aparelho continuam somando no mesmo perfil até a decisão final, que
passa a ser só de leitura de dados — não de esquema.
Continua em aberto apenas *qual* será o critério final (aparelho ou conta), e ela deixa de bloquear
código.

**Q6 — Vale manter a descoberta por IA?**
`AiDiscovery.kt` existe, depende de chave, e o caminho de novidade por gravação só roda em build
privada (`RadioGenerator.kt:69-70`). É funcionalidade que existe pela metade.
Decide: Felipe, com base em uso real — se ele usou a descoberta por IA nos últimos 30 dias.

**Q7 — O app deve ter seções editoriais novas na Home?**
A lista de 18 seções do prompt original ("Sua vibe agora", "Fora da sua bolha", "Seu DNA
musical") exige dados que o app não tem. Três ou quatro são viáveis com o que existe
("Voltar a ouvir" já existe; "Descobertas da semana" depende de impressão; "Novidades dos seus
artistas" depende de `relatedArtists` + lançamentos). Quantas entram é decisão de produto e de
esforço, não de viabilidade.

**Q8 — Qual é a tolerância real a repetição?**
O cooldown de 4 artistas e o peso de saturação que propus (0,40 por replay na janela de 50) são
escolhas, não medições. Não há dado que diga se Felipe quer ouvir o mesmo artista a cada 5
faixas ou a cada 12.
Fecharia com: comparar, no histórico real, a taxa de skip em função da distância desde a última
faixa do mesmo artista.

## Bloqueadas por pesquisa externa ainda em andamento

**Q9 — Quais campos de recomendação o parser do InnerTube descarta?**
Em levantamento. Ver [08](08-youtube-music-capabilities.md) quando concluído.

**Q10 — Quais fontes externas continuam vivas e licenciáveis?**
Em levantamento. Ver [07](07-data-sources-and-apis.md).

**Q11 — Algum cliente open source tem motor próprio que valha copiar em ideia?**
Em levantamento. Ver [06](06-competitor-benchmark.md).

**Q12 — Existe modelo de embedding musical com licença compatível com app GPLv3 público?**
Em levantamento. Ver [12](12-audio-embeddings.md). Esta é a pergunta que decide o destino de toda
a linha acústica: se a resposta for não para todos, o assunto morre nesta fase.

## Estruturalmente inconclusivas

**Q13 — Vale a pena bandit?**
Não dá para responder com um usuário e sem impressão. A resposta honesta é "não agora, e o dado
para responder ainda não existe". Ver [11](11-adaptive-learning.md).

**Q14 — O ganho medido em simulação se traduz em satisfação real?**
Não se sabe, e nenhum experimento sintético pode responder. O experimento E4 mostra uma
propriedade do ranqueador; se ela melhora a experiência de Felipe é o próximo teste, e ele
exige medição no aparelho dele.

**Q15 — Existe justificativa para back-end em algum futuro próximo?**
A decisão atual é "não" ([14 §9](14-proposed-architecture.md#9-app-ou-back-end--a-decisão)), com
três condições de revisão escritas. Não é uma questão aberta hoje; é uma decisão com gatilho.
