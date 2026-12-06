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
- `LocalEngine` ainda não executa modelo algum: só verifica a existência do arquivo e compara |a| com um limiar. Ele não está ligado ao app em campo; a comparação "o modelo agregou algo?" da Cap. 10 precisa de um modelo real (LiteRT-LM) para ter significado.
- Imobilidade prolongada fora da rotina ainda não gera alerta; o aprendizado de rotina é só informativo.
