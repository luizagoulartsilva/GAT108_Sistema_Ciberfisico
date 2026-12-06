# GAT108 - Sistema ciberfísico para trabalhador isolado (Versão Final)

Projeto da disciplina de Automação Avançada - UFLA 2026.

Um celular Android observa o deslocamento e a vibração do trabalhador. Se detecta uma **queda**
(impacto + imobilidade), abre uma confirmação "você está bem?"; sem resposta no prazo, avisa por SMS os
contatos de segurança cadastrados, com a última posição. Todo o processamento é local (ver D-11 para a
única saída de dado).

## Arquitetura (Figura 1 do enunciado)

| Camada | Tarefa | Período | Onde |
|---|---|---|---|
| 1 - tempo real | T1 aquisição (acelerômetro + GNSS) | 20 ms | `acquisition/SensorService` |
| 2/3 - agente | T3 reconciliação WLS + `SignatureRuleEngine` + `AgentLoop` + confirmação | 100 ms | `safety/FallMonitor` |
| UI | T5 painel | 100 ms | `MainActivity` |

Fluxo: `Track` (buffer circular, 500 amostras) -> `KinematicReconciler` (WLS + erro grosseiro) ->
`AgentLoop` -> `SignatureRuleEngine` -> `CheckInSession` (prazo 15/30/60 s) -> SMS.

## Como testar a detecção de queda

### 1. Laboratório de cenários (reprodutível, sem risco)
Na tela principal, cartão **Laboratório de queda**. Os botões injetam um sinal sintético de 50 Hz
(semente fixa) pelo mesmo caminho do dado real. Tudo é marcado como SIMULAÇÃO e **nenhum SMS é enviado**.

| Botão | O que deve acontecer |
|---|---|
| Simular queda | gráfico mostra vale (queda livre) + pico > 28; ~6 s depois abre "Você está bem?"; sem resposta, registra o alerta simulado |
| Tropeço | pico > 28, mas segue andando: **nenhum** alerta (log explica "sem queda") |
| Pico isolado | 1 amostra de 45 m/s2 com o aparelho parado: **nenhum** alerta (erro grosseiro) |
| Caminhada | nenhum evento |

### 2. Teste real
Com o monitoramento ligado: segure o celular a ~30 cm **sobre um colchão ou almofada**, solte e deixe
parado por 3 s. Se apenas sacudir ou bater o aparelho, nada deve disparar. Use o **modo ensaio**
para não enviar SMS de verdade durante os testes.

### 3. Emulador
O emulador não produz impacto realista; use o laboratório de cenários. Para o GPS, importe uma rota GPX
em *Extended controls > Location > Routes*.

### Permissões
Localização, notificações e SMS (pedidas ao abrir). No Android 14+, permita também "notificações em
tela cheia" (a tela mostra um aviso clicável) para a confirmação aparecer sobre o bloqueio.

## Testes automatizados
`./gradlew :app:testDebugUnitTest` (ou `./gradlew test --tests "*FallMonitorScenarioTest*"`).
Os cenários de queda de `FallMonitorScenarioTest` usam relógio injetado e semente fixa.

## Limitações conhecidas
- Os limiares da queda (D-12) são de partida e **não foram calibrados com quedas reais**.
- Se o sistema matar o processo durante a contagem, o alerta não sai (D-13).
- O motor com modelo é uma regressão logística (não um modelo de linguagem). `LocalEngine` permanece só como stub do teste de contrato.
- Ensaio cego e speedup usam cenários sintéticos; nenhuma queda real foi gravada.
- Imobilidade prolongada fora da rotina ainda não gera alerta; o aprendizado de rotina é só informativo.

## AV2 — o que foi acrescentado (06/12/2026)

| Capacidade | Onde | Na tela |
|---|---|---|
| 8 Agente | `agent/ToolCatalog`, `OutputValidator`, `FallModelEngine`, `FallModel`, `AgentLoop` (orçamento 50 ms) | cartão **Agente e modelo**: JSON da última chamada, contadores de inválidas/estouros/abstenções, **Ligar modelo** / **DESLIGAR modelo** |
| Malha térmica | `realtime/ThermalGovernor`, `SensorService.thermalTick` | cartão **Malha térmica**: temperatura, nível, período de T1; **Simular aquecimento** / **Esfriar** |
| 9 Frota | `cooperation/FleetNode` (HTTP na porta 8765), `docs/frota/no_frota.py` | cartão **Frota**: meu IP, **Sincronizar relógio**, **Enviar queda de teste**, eventos fundidos |
| 10 Validação | `simulation/BlindTrial`, `VariedScenarioGenerator`, `SpeedupBenchmark` | cartão **Validação**: **Ensaio cego**, **Medir speedup** |

Números e figuras: `docs/av2/RESULTADOS_AV2.md` e `docs/images/av2/`. Decisões: D-16 a D-19.

### Roteiro de demonstração (AV2)
1. Iniciar monitoramento → **Ligar modelo** (treina no aparelho em ~1 s) → **Simular queda**: o cartão Agente mostra a chamada `registrar_queda` do modelo.
2. **DESLIGAR modelo** com o monitor rodando → **Simular queda** de novo: o log mostra "Motor ativo: Modelo → RuleEngine (motor indisponível)" e a queda é detectada.
3. **Simular aquecimento**: em ~10–20 s o log mostra a malha térmica mudando T1 para 40 e 50 ms e pausando o modelo; **Esfriar** volta.
4. Frota (celular + notebook): o celular abre o ponto de acesso e o notebook conecta nele. No notebook: `python docs/frota/no_frota.py servir --deslocar 3000` (permita o Python no firewall do Windows). No celular: digitar o IP do notebook → **Sincronizar relógio** (deriva ≈ +3000 ms na tela). Agora uma queda "vista pelos dois": tecle `q` + Enter no notebook no instante em que (a) soltar o celular sobre a almofada, ou (b) tocar **Enviar queda de teste** logo em seguida (menos de 2 s). Quando o celular detecta a queda ele avisa a frota sozinho; o notebook imprime `fundido: True, fundido_sem_correcao: False` (sem corrigir a deriva de 3 s seriam 2 alertas). Com dois celulares: os dois no mesmo ponto de acesso, sincronize um com o outro e solte os dois juntos sobre a almofada.
5. **Ensaio cego** e **Medir speedup** (~1 min) para mostrar os números no próprio aparelho.
