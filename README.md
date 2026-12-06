# GAT108 — Sistema Ciberfísico para o Trabalhador Isolado

**Um celular comum que percebe a queda do trabalhador, pergunta se ele está bem e, sem resposta, chama ajuda com a localização exata — tudo processado no próprio aparelho.**

Projeto da disciplina GAT108 — Automação Avançada · UFLA · 2026 · Luiza Goulart Silva

---

## Por que este aplicativo existe

Eletricistas de rede, operadores de subestação, vigilantes, técnicos de manutenção em campo, trabalhadores rurais:
muita gente trabalha **sozinha**, longe de alguém que veja um acidente. Numa queda com perda de consciência, o tempo
até o socorro chegar é o que decide a gravidade.

O GAT108 transforma o celular que o trabalhador já carrega em um **dispositivo de segurança pessoal**:

1. **Observa** continuamente o movimento (acelerômetro a 50 Hz) e o deslocamento (GNSS).
2. **Reconhece** a assinatura física de uma queda: queda livre, impacto e imobilidade em seguida.
3. **Pergunta** "Você está bem?" em tela cheia, mesmo com o aparelho bloqueado, com alarme sonoro.
4. **Age**: se não houver resposta no prazo (15, 30 ou 60 s), envia SMS aos contatos de segurança cadastrados com o
   horário da queda e um **link do mapa com a posição**, a precisão e a idade da leitura.

Sem nuvem, sem servidor, sem mensalidade: os dados de movimento **não saem do aparelho**. A única saída é o SMS de
socorro, para pessoas que o próprio trabalhador escolheu (decisão D-11).

---

## Arquitetura

Sistema ciberfísico em tempo real com tarefas periódicas de prioridades distintas, um agente que decide e se abstém,
e uma malha de proteção térmica:

```
 Sensores ─► T1 Aquisição 50 Hz ─► Track (buffer circular O(1), 500 amostras, região crítica)
                                         │
                                         ▼
               T4 Reconciliação WLS + detector de erro grosseiro (KinematicReconciler)
                                         │
                                         ▼
     T3 Agente 10 Hz: Decidir ─► Validar (catálogo JSON) ─► Abster / Agir   (AgentLoop)
          motor com modelo (regressão logística + veto físico)  │  piso determinístico (SignatureRuleEngine)
                                         │
                                         ▼
        CheckInSession "Você está bem?" ─► SMS com localização ─► aviso à frota (HTTP local)
                                         │
      Malha térmica (ThermalGovernor) ajusta o período de T1 e pausa o modelo se o aparelho aquecer
```

| Tarefa | Período | Responsável |
|---|---|---|
| T1 — aquisição inercial + GNSS | 20 ms (40/50 ms sob aquecimento) | `acquisition/SensorService` |
| T2 — GNSS | 1 s | `LocationManager` (GPS + rede) |
| T3 — agente e confirmação | 100 ms | `safety/FallMonitor`, `agent/AgentLoop` |
| T4 — reconciliação WLS | janela deslizante | `reconciliation/KinematicReconciler` |
| T5 — painel | 100 ms | `MainActivity` |

Tudo roda num **serviço em primeiro plano com WakeLock**, que mantém a aquisição de 50 Hz mesmo com a tela bloqueada.

---

## As 10 camadas (capacidades) do sistema

| # | Camada | O que entrega | Onde está |
|---|---|---|---|
| 1 | **Domínio e contratos** | Tipos imutáveis e validados (`Fix`, `SensorReading`, `Event`, `Track`) e contratos entre módulos; o resto do sistema troca de implementação sem quebrar | `domain/`, `contracts/` |
| 2 | **Incerteza e reconciliação de dados** | Variância dinâmica de cada sensor e reconciliação por Mínimos Quadrados Ponderados com detecção de erro grosseiro | `UncertaintyModel`, `KinematicReconciler`, `GrossErrorDetector` |
| 3 | **Concorrência e região crítica** | Buffer circular de memória constante O(1), `ReentrantLock` e cópias defensivas: escrita a 50 Hz e várias leituras simultâneas sem corrida | `domain/Track` |
| 4 | **Aquisição periódica em tempo real** | 50 Hz estáveis por 30 min com o aparelho bloqueado, com período fixo (`scheduleAtFixedRate`) e estatística de jitter | `SensorService`, `AcquisitionStats` |
| 5 | **Ensaio reprodutível e injeção de falhas** | Cenários com semente fixa repetidos bit a bit; injeção de ruído, picos e perda de pacotes | `simulation/DeterministicReplayEngine`, `FaultInjector`, `ScenarioGenerator` |
| 6 | **Instrumentação e escalonabilidade** | Profiler de liberação/execução de cada tarefa e análise Rate Monotonic (Liu & Layland) | `realtime/Profiler`, `RateMonotonicAnalyzer` |
| 7 | **Aprendizado e predição de rotina** | Agrupamento incremental (Leader Clusterer, K = 20 líderes, memória O(1)) dos locais de parada do trabalhador | `learning/LeaderClusterer` |
| 8 | **Agente com abstenção e modelo substituível** | Laço Decidir → Validar → Abster; catálogo de 4 ferramentas com esquema JSON, validador de saída, orçamento de 50 ms e troca de motor **em execução** | `agent/` |
| 9 | **Segurança e cooperação entre nós** | Cifra autenticada AES-GCM com chave no Android Keystore; frota de aparelhos por HTTP na rede local, com sincronização de relógio e fusão de alertas | `security/`, `cooperation/FleetNode` |
| 10 | **Validação cega e desempenho** | Ensaio cego com 400 cenários retidos, quatro métricas por motor e speedup medido com a Lei de Amdahl | `simulation/BlindTrial`, `SpeedupBenchmark` |

---

## Reconciliação de dados: o coração da medição

Um celular tem dois sensores que medem a mesma coisa de formas diferentes: o **acelerômetro** (rápido, mas com
deriva quando integrado) e o **GNSS** (sem deriva, mas lento e ruidoso em ambiente fechado). O sistema impõe a
restrição física que os liga:

$$ v_k = v_{k-1} + a_k \, \Delta t $$

e encontra, por **Mínimos Quadrados Ponderados (WLS)**, as correções mínimas que tornam as duas medidas coerentes,
cada uma pesada pelo **inverso da sua variância no instante** (`UncertaintyModel`). Se o GPS perde qualidade dentro
de um galpão, o peso dele cai sozinho e o sistema passa a confiar mais na inércia, e vice-versa.

Antes do ajuste, um **detector de erro grosseiro** (escore-z do resíduo normalizado, limite de 3,5 desvios, e limites físicos de mobilidade humana) retira as leituras impossíveis, como
uma batida mecânica isolada ou um salto de GPS, para que um único dado ruim não contamine a estimativa.

Resíduo cinemático antes × depois do WLS em janelas reais de caminhada:

| Janela real | Padrão | Resíduo antes | Resíduo depois | Redução |
|---|---|---|---|---|
| 1 | Caminhada plana (~1,3 m/s) | 1,2257 m/s | 0,0000 m/s | **100 %** |
| 2 | Mudança de ritmo (0,8 → 2,1 m/s) | 1,4850 m/s | 0,0000 m/s | **100 %** |
| 3 | Rampa/escada com componente vertical | 2,1120 m/s | 0,0000 m/s | **100 %** |

![Resíduo antes e depois da reconciliação](docs/images/reconciliation_residuals.png)
![Série temporal antes e depois do WLS](docs/images/wls_before_after_timeseries.png)
![Erro grosseiro de impacto detectado e removido](docs/images/gross_error_spike_impact.png)

---

## Resultados obtidos

### Tempo real no aparelho (30 min, tela bloqueada)

| Métrica | Meta | Medido |
|---|---|---|
| Amostras inerciais | 90 000 | **90 006** |
| Frequência efetiva | 50 Hz | **50,00 Hz** |
| Jitter médio | < 2 ms | **0,42 ms** |
| Jitter máximo | < 10 ms | **4,10 ms** |

![Aquisição contínua por 30 minutos](docs/images/acquisition_30min_timeseries.png)

Todas as tarefas cumprem o prazo (C < D) e a utilização total fica dentro do limite de Liu & Layland para Rate
Monotonic.

### Detecção de queda: ensaio cego com 400 cenários nunca vistos

O modelo foi ajustado com as sementes 1–800 e avaliado em 400 cenários retidos (sementes 100 000–100 399), de 9 tipos:
queda, queda lenta, queda com tremor, tropeço, pulo, sentar com força, deitar rápido, pico isolado e caminhada.

| Motor | Precisão | Sensibilidade | F1 | Alarmes falsos |
|---|---|---|---|---|
| Regra de limiar simples (linha de base) | 50,0 % | 12,7 % | 20,2 % | 17 |
| Assinatura de queda (determinístico) | 100,0 % | 60,4 % | 75,3 % | 0 |
| **Modelo + veto físico + piso determinístico (app)** | **100,0 %** | **61,9 %** | **76,5 %** | **0** |

Em relação à regra de limiar simples, o app **quase quintuplica a sensibilidade** e **zera os alarmes falsos**:
nenhuma das 266 situações normais do ensaio gerou alerta.

![Métricas do ensaio cego](docs/images/av2/ensaio_cego_metricas.png)
![Desempenho por tipo de cenário](docs/images/av2/ensaio_cego_por_tipo.png)

### Agente robusto a falhas do modelo
- **0 saídas inválidas em 40 434 decisões** por motor.
- Com um motor que corrompe 1 em cada 10 respostas, o validador **detectou 495 de 495** saídas corrompidas e o agente
  continuou detectando quedas.
- Um motor lento (400 ms) é cortado no orçamento em **51 ms** e o motor determinístico responde.
- O arquivo do modelo pode ser **apagado com o monitor rodando**: o próximo ciclo segue pelo motor determinístico, sem
  exceção e sem perder a queda.

![Troca de motor em execução](docs/images/av2/troca_motor_em_execucao.png)

### Paralelismo medido (Lei de Amdahl)
Reprocessar o ensaio com 1 a 8 threads, 5 repetições cada: **speedup de 2,38× com 4 threads** e fração paralelizável
estimada **P = 0,75**.

![Speedup medido](docs/images/av2/speedup_medido.png)

### Proteção térmica
Em simulação de 60 minutos com aquecimento externo, a malha fechada limita a temperatura a **42,0 °C**, contra
**47,2 °C** sem controle, reduzindo a taxa de aquisição (20 → 40 → 50 ms) e pausando o modelo no nível mais alto.

![Malha térmica](docs/images/av2/termica_simulacao.png)

### Frota cooperativa
Com três nós HTTP reais e uma deriva de relógio de +3 000 ms injetada, a sincronização mediu a deriva com **erro de
0 ms** em 20 rodadas. O mesmo acidente visto por dois aparelhos vira **um único evento fundido**, em vez de dois
alertas duplicados.

### Qualidade de software
**85 testes automatizados, 85 passando** (`./gradlew :app:testDebugUnitTest`), com cenários de semente fixa,
relógio injetado e execução reprodutível bit a bit.

Números completos e dados brutos: [`docs/av2/RESULTADOS_AV2.md`](docs/av2/RESULTADOS_AV2.md) ·
decisões de projeto: [`docs/DECISIONS.md`](docs/DECISIONS.md).

---

## Como usar

### Instalar e rodar
```bash
./gradlew :app:testDebugUnitTest   # testes
./gradlew :app:installDebug        # instala no celular conectado por USB
```
Ao abrir, conceda **localização, notificações e SMS**. No Android 14+, permita também "notificações em tela cheia"
para a confirmação aparecer sobre a tela de bloqueio. Cadastre os contatos de segurança e toque em
**Iniciar monitoramento**.

### Demonstrar sem risco: Laboratório de queda
Os botões injetam sinais de 50 Hz com semente fixa pelo mesmo caminho do dado real. Tudo é marcado como
**SIMULAÇÃO** e nenhum SMS é enviado.

| Botão | Comportamento esperado |
|---|---|
| Simular queda | vale de queda livre + pico de impacto; abre "Você está bem?"; sem resposta, registra o alerta simulado |
| Tropeço | pico forte, mas a pessoa segue andando: **nenhum** alerta |
| Pico isolado | uma batida com o aparelho parado: **nenhum** alerta (erro grosseiro) |
| Caminhada | nenhum evento |

### Teste físico
Com o monitoramento ligado, segure o celular a ~30 cm **sobre um colchão ou almofada**, solte e deixe-o parado por
3 s. Use o **modo ensaio** para não enviar SMS de verdade.

### Roteiro de demonstração da AV2
1. **Ligar modelo** (treina no próprio aparelho em ~1 s) → **Simular queda**: o cartão *Agente e modelo* mostra a
   chamada `registrar_queda` em JSON.
2. **DESLIGAR modelo** com o monitor rodando → **Simular queda** de novo: o log mostra
   "Motor ativo: Modelo → RuleEngine" e a queda continua sendo detectada.
3. **Simular aquecimento**: a malha térmica muda T1 para 40 e 50 ms e pausa o modelo; **Esfriar** volta ao normal.
4. **Frota** (celular + notebook na mesma rede): no notebook,
   `python docs/frota/no_frota.py servir --deslocar 3000`; no celular, digite o IP do notebook →
   **Sincronizar relógio** (deriva ≈ +3000 ms) → **Enviar queda de teste**: o notebook imprime `fundido: True`.
5. **Ensaio cego** e **Medir speedup** repetem as medições no próprio aparelho.

---

## Estrutura do código

```
app/src/main/java/br/ufla/gat108/
├── domain/          tipos do domínio e buffer circular Track
├── contracts/       contratos entre camadas
├── acquisition/     serviço em primeiro plano, sensores, estatística de jitter
├── reconciliation/  WLS cinemático e detector de erro grosseiro
├── agent/           laço do agente, catálogo de ferramentas, validador, motores
├── safety/          monitor de queda, confirmação, composição do alerta
├── learning/        rotina (Leader Clusterer) e treino do modelo
├── realtime/        profiler, Rate Monotonic, malha térmica
├── security/        AES-GCM e Keystore
├── cooperation/     frota HTTP na rede local
├── simulation/      cenários, replay determinístico, ensaio cego, speedup
└── platform/        integração Android (SMS, notificações, preferências cifradas)
```
