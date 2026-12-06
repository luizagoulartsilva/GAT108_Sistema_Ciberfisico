# Evidências AV2 — números medidos (06/12/2026)

Medidos no computador de desenvolvimento (JVM 21, 4 núcleos), com o mesmo código Java que roda no app.
Regerar: compile as classes do app, rode `docs/av2/Av2Evidencias.java` e depois `python docs/av2/gerar_graficos_av2.py`.
No celular, os botões **Ensaio cego** e **Medir speedup** repetem as medições no aparelho.

Testes de JVM: **85 de 85 passando** (`./gradlew :app:testDebugUnitTest`).

## Cap. 8 — catálogo, validador e modelo substituível
- Catálogo: 4 ferramentas com esquema JSON (`dados/catalogo_ferramentas.json`), incluindo `declarar_evidencia_insuficiente`.
- Taxa de saída inválida, motores do app: **0 inválidas em 40 434 decisões** por motor no ensaio cego.
- Validador sob saídas ruins (`ToolCatalogTest`, motor que corrompe 1 em 10 respostas, semente 2026):
  **5 052 decisões, 495 saídas corrompidas injetadas, 495 detectadas (9,8 %), 0 escaparam**; o agente seguiu detectando quedas.
- Orçamento: motor de 400 ms cortado em **51 ms**, decisão pelo RuleEngine (`ModelSubstitutionTest`).
- Modelo removido em execução: 1ª queda pelo modelo, arquivo apagado, 2ª queda pelo RuleEngine, sem exceção
  (figura `troca_motor_em_execucao.png`).
- Tempo por decisão: modelo 0,04 ms; RuleEngine (assinatura) 0,04–0,06 ms (JVM do PC).

## Cap. 10 — ensaio cego (400 cenários retidos, congelado em 06/12/2026)

| Motor | VP | FP | VN | FN | Acurácia | Precisão | Sensibilidade | F1 |
|---|---|---|---|---|---|---|---|---|
| RuleEngine AV1 (limiar 28 m/s²) | 17 | 17 | 249 | 117 | 66,5 % | 50,0 % | 12,7 % | 20,2 % |
| SignatureRuleEngine (determinístico) | 81 | 0 | 266 | 53 | 86,8 % | 100,0 % | 60,4 % | 75,3 % |
| Modelo logístico (sozinho) | 98 | 10 | 256 | 36 | 88,5 % | 90,7 % | 73,1 % | 81,0 % |
| Modelo + piso determinístico (AV2 original) | 100 | 10 | 256 | 34 | 89,0 % | 90,9 % | 74,6 % | 82,0 % |
| **Modelo + veto físico + piso (app no celular)** | 83 | 0 | 266 | 51 | 87,3 % | 100,0 % | 61,9 % | 76,5 % |

Leitura: o modelo **agregou sensibilidade** (+14 p.p., pega 1/3 das quedas lentas que a regra perde) e **perdeu precisão**
(10 falsos positivos, todos em "deitar rápido", fisicamente indistinguível de queda lenta só pelo acelerômetro).
Para segurança do trabalhador, o falso positivo custa uma confirmação "você está bem?"; o falso negativo custa o socorro.
Limitação: dados sintéticos; nenhuma queda real.

**Ajuste de campo (06/12/2026, teste no moto g54).** No aparelho real, girar o celular e apoiá-lo com força gerava
alertas pelo modelo (o mesmo tipo de falso positivo de "deitar rápido"). O app passou a usar um **veto físico**: o modelo
só declara queda com pico ≥ 20 m/s², mudança de postura ≥ 30° e (queda livre ≥ 60 ms ou pico ≥ 28 m/s²); vetado, ele se
abstém e decide o SignatureRuleEngine. A corroboração física voltou a 18 m/s² (AV1). Resultado (última linha da tabela):
**0 falsos positivos** e sensibilidade 61,9 % (acima do determinístico sozinho, abaixo do modelo sem veto). Escolha
consciente: no campo, alarme falso por manusear o celular faz o trabalhador desligar o app.
`FieldVetoTest`: 20 repetições de "girar e apoiar o celular" → **4 alertas sem veto, 0 com veto**; a queda simulada
continua detectada. A linha nova veio da saída do `BlindTrialAndSpeedupTest` (ainda não está em `dados/ensaio_cego.csv`
nem nas figuras).

**Localização do SMS (mesma data).** Cenários simulados sem fix de GPS usavam a posição padrão (Lavras) e essa posição
podia ir no SMS de uma queda real. Agora a posição simulada fica separada da real; o app usa também a localização por
rede como reserva, parte da última posição conhecida (< 2 min) e só troca de posição por outra tão precisa quanto ela
(ou se a atual tiver mais de 30 s). O SMS informa precisão e idade da posição.

## Cap. 10 — speedup medido (5 repetições por configuração, 200 cenários)

| threads | tempo médio (ms) | desvio (ms) | speedup | ± |
|---|---|---|---|---|
| 1 | 526,2 | 41,6 | 1,00 | 0,11 |
| 2 | 337,8 | 69,1 | 1,56 | 0,34 |
| 3 | 235,4 | 21,7 | 2,24 | 0,27 |
| 4 | 221,1 | 15,1 | 2,38 | 0,25 |
| 6 | 196,8 | 6,9 | 2,67 | 0,23 |
| 8 | 188,9 | 8,7 | 2,79 | 0,25 |

**Fração paralelizável estimada P = 0,75** (mínimos quadrados sobre Amdahl; Karp–Flatt e ≈ 0,17–0,28).
Parte serial: gerar o registro a partir de uma única cadeia de semente e consolidar as métricas. Acima de 4 threads
há mais threads que núcleos, então o ganho de 6 e 8 vem só de esconder latência.

## Cap. 9 — frota
- Teste com 3 nós HTTP reais (sockets em localhost), deriva injetada de +3 000 ms no nó B:
  **deriva medida +3 000 ms (20 rodadas, desvio 0 ms), atraso ≤ 1 ms**.
- Mesmo acidente visto por A e B (B 0,4 s depois, a 15 m): Δt cru 3 400 ms → **2 alertas sem correção**;
  Δt corrigido 400 ms → **1 evento fundido**. Nó C a ~5 km: não fundido.
- Interoperabilidade Java ↔ Python (`docs/frota/no_frota.py`) conferida.
- Com dois aparelhos reais: o número da deriva vem do cartão "Frota" do app (não medido ainda).

## Malha térmica
- Lei: 20 ms (< 39 °C) → 40 ms (≥ 39 °C) → 50 ms + modelo pausado (≥ 42 °C); desce em 40,5 / 37,5 °C.
- Simulação 60 min (planta 1ª ordem, τ = 120 s, +6 °C externos entre 10 e 40 min):
  **pico 47,2 °C em malha aberta × 42,0 °C em malha fechada**. É simulação, não medição.
- No app: temperatura real da bateria + aquecimento simulado (botão), transições no log.

## Figuras (docs/images/av2/)
`ensaio_cego_metricas.png`, `ensaio_cego_por_tipo.png`, `speedup_medido.png`, `termica_curva.png`,
`termica_simulacao.png`, `troca_motor_em_execucao.png`.
