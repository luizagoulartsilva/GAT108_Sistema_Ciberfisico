# Registro de decisões

## D-01 - Linguagem e escopo da S1
- **Data:** 15/09/2026
- **Decisão:** Java 17 com testes unitários JUnit 5; a S1 entrega somente domínio, contratos e testes de aceitação.
- **Alternativas consideradas:** Kotlin/Android desde a primeira semana; implementar as camadas junto com os contratos.
- **Motivo:** Java deixa explícitos os tipos e contratos avaliados em concorrência e tempo real. A implementação das camadas fica para as semanas previstas no calendário.
- **Consequências:** Os testes de domínio devem passar; os testes de aquisição, reconciliação e agente permanecem vermelhos até a implementação das semanas seguintes.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-02 - Interface do aplicativo
- **Data:** 15/09/2026
- **Decisão:** Views com ViewBinding.
- **Alternativas consideradas:** Jetpack Compose.
- **Motivo:** A interface precisa exibir operacao, eventos, aprendizado, desempenho e frota; Views atende esse escopo sem introduzir Kotlin, Compose e dependencias adicionais.
- **Consequencias:** A interface sera implementada com layouts XML e atualizacoes controladas fora da thread de aquisicao.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-03 - Concorrencia e tarefas periodicas
- **Data:** 15/09/2026
- **Decisao:** `ScheduledExecutorService` para aquisicao periodica e `ExecutorService` para tarefas de melhor esforco.
- **Alternativas consideradas:** Corrotinas; um executor compartilhado para todas as tarefas.
- **Motivo:** Threads e executores tornam visiveis o periodo, o prazo, a carga e a interferencia exigidos pela analise de escalonabilidade.
- **Consequencias:** A regiao critica do `Track` sera protegida explicitamente; os tempos de execucao serao medidos por tarefa na AV2.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-04 - Persistencia dos eventos
- **Data:** 15/09/2026
- **Decisao:** `SQLiteOpenHelper`, com os campos sensiveis cifrados individualmente por AES-GCM.
- **Alternativas consideradas:** Room; arquivo cifrado em anexacao; biblioteca que cifra o banco inteiro.
- **Motivo:** A solucao evita dependencia de processador de anotacoes, permite consultas locais e preserva a implementacao de AES-GCM exigida pela rubrica.
- **Consequencias:** A persistencia sera implementada na fase de seguranca; nenhum evento pessoal sera gravado em claro.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-05 - Serializacao
- **Data:** 15/09/2026
- **Decisao:** `org.json` para chamadas de ferramenta e mensagens pequenas de telemetria entre nos.
- **Alternativas consideradas:** Gson; kotlinx.serialization.
- **Motivo:** `org.json` ja esta disponivel no Android, funciona com Java e e suficiente para objetos pequenos sem nova dependencia.
- **Consequencias:** Toda saida do agente sera validada antes de influenciar o sistema; o formato de telemetria permanecera minimo para reduzir consumo de radio.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-09 - Migração para estrutura de módulos Android
- **Data:** 16/09/2026
- **Decisão:** Mover o código de domínio e contratos para o módulo `:app`.
- **Alternativas consideradas:** Manter estrutura de biblioteca Java pura; usar módulos separados para cada camada.
- **Motivo:** O Android Studio e as APIs de sensores/serviços de localização funcionam de forma mais integrada dentro de um módulo de aplicação. Facilita o uso de recursos (XML) e ViewBinding.
- **Consequências:** Os caminhos de source e test foram atualizados para `app/src/main` e `app/src/test`.
- **Decidido por:** Luiza Goulart Silva, em 16/09/2026.

## D-06 - Motor de inferencia local
- **Data:** 15/09/2026
- **Decisao:** O `RuleEngine` sera a linha de base obrigatoria. O `LocalEngine` sera avaliado somente se o levantamento do aparelho confirmar arquitetura e memoria compativeis.
- **Alternativas consideradas:** Usar somente o modelo local; comprometer a entrega com um modelo especifico antes do levantamento.
- **Motivo:** O sistema deve continuar funcionando sem modelo de linguagem, e a proposta exige degradacao graciosa. O hardware ainda precisa ser medido antes da decisao sobre o motor opcional.
- **Consequencias:** O arquivo do modelo nunca sera versionado; a AV2 comparara o motor deterministico com o motor local quando este for suportado.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-07 - Nivel minimo de API
- **Data:** 15/09/2026
- **Decisao:** `minSdk 26`.
- **Alternativas consideradas:** `minSdk 24`; `minSdk 29` ou superior.
- **Motivo:** O nivel 26 preserva ampla compatibilidade e disponibiliza a acuracia de velocidade necessaria para a incerteza das leituras GNSS.
- **Consequencias:** O servico em primeiro plano e as permissoes de localizacao terao verificacoes condicionais quando exigidas pela versao do Android.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-08 - Organizacao do trabalho individual
- **Data:** 15/09/2026
- **Decisao:** Desenvolvimento individual por branches de fase, com uma Pull Request para a linha principal e revisao propria registrada antes do merge; solicitacao de revisao ao docente quando disponivel.
- **Alternativas consideradas:** Trabalho direto na linha principal; dividir o projeto por arquivos como se fosse uma dupla.
- **Motivo:** Branches e Pull Requests preservam o historico das decisoes e permitem revisar cada entrega sem criar uma divisao artificial de componentes.
- **Consequencias:** Cada fase tera commits atribuiveis e concentrados no escopo da semana; mudancas de decisao serao registradas neste arquivo antes ou junto da alteracao.
- **Decidido por:** Luiza Goulart Silva, em 15/09/2026.

## D-10 - Algoritmo de agrupamento incremental e predicao sob memoria constante O(1)
- **Data:** 02/11/2026
- **Decisão:** Implementação do algoritmo Leader Clusterer (`br.ufla.gat108.learning.LeaderClusterer`) sob vetor estático prealocado de $K=20$ clusters líderes.
- **Alternativas consideradas:** DBSCAN online com histórico de pontos em lista dinâmica; Cadeias de Markov discretas com matriz densa de adjacências.
- **Motivo:** O Leader Clusterer com vetor fixo possui complexidade de tempo de inserção/inferência $O(K) = O(1)$ e consumo de memória estritamente constante $O(1)$, eliminando a retenção de dados brutos históricos e prevenindo vazamentos de memória e sobrecarga de Garbage Collection no sistema ciberfísico.
- **Consequências:** A imobilidade e permanência em postos conhecidos é predita com métricas de validação out-of-sample ($> 90\%$ F1-Score) sem alocação dinâmica no laço principal de inferência.
- **Decidido por:** Luiza Goulart Silva, em 02/11/2026.

## D-11 - Alerta por SMS: unica excecao consciente ao "nenhum byte sai do aparelho"
- **Data:** 02/12/2026
- **Decisao:** Apos queda confirmada sem resposta no prazo (ou pedido manual de ajuda), o app envia um SMS com a ultima posicao GNSS valida aos contatos que o proprio trabalhador cadastrou. E o unico caminho de saida de dado de localizacao.
- **Alternativas consideradas:** (a) nunca enviar nada e so alertar localmente; (b) intent de SMS que exige toque do usuario; (c) servidor/nuvem de alertas.
- **Motivo:** (a) e (b) falham exatamente no caso de uso (trabalhador inconsciente nao toca em nada); (c) violaria a tese de soberania e a LGPD. SMS usa a rede da operadora, nao ha servidor intermediario nem conexao IP do app, e o destinatario e escolhido pelo titular do dado. Contatos e nome ficam cifrados em repouso (AES-GCM, chave no Keystore).
- **Consequencias:** A inspecao de trafego IP continua mostrando zero envio. O relatorio deve declarar que a posicao sai por SMS apenas neste fluxo, que o conteudo e ASCII sem dado alem de nome, hora e coordenada, e que a rede de SMS nao e cifrada fim a fim (modelo de ameaca, Cap. 9). Cenarios simulados e o "modo ensaio" nunca enviam SMS. Sem contatos ou sem permissao, o app registra "alerta NAO enviado" em vez de falhar em silencio.
- **Decidido por:** proposto com assistencia de IA em 02/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-12 - Motor deterministico por assinatura de queda (SignatureRuleEngine)
- **Data:** 02/12/2026
- **Decisao:** Em campo o agente usa `SignatureRuleEngine`: impacto + (queda livre opcional) + imobilidade pos-impacto numa janela ancorada no impacto. O `RuleEngine` original permanece intacto como linha de base da comparacao da Cap. 10.
- **Alternativas consideradas:** manter o limiar de uma amostra do `RuleEngine`; usar o `LocalEngine`; calcular a imobilidade sobre as leituras reescritas pelo WLS.
- **Motivo:** O limiar de uma amostra perde a queda se essa unica amostra for descartada (tabela de sensibilidade: 0/10 com 10% de perda) e dispara em qualquer batida. Reescrever a janela pelo WLS foi descartado: com v GNSS fixando v' = 0 o ajuste forca |a| -> g e apaga a variancia que mede a imobilidade; por isso a reconciliacao entra como filtro de erro grosseiro e as estatisticas usam as leituras brutas sobreviventes. Pico isolado sem queda livre e sem vizinhos elevados e tratado como erro de sensor.
- **Consequencias:** A decisao sai ~2,1 s apos o impacto (0,6 s de acomodacao + 1,5 s de imobilidade). Limiares (28 / 18 m/s2, 4 m/s2, variancia 0,6) sao de partida e precisam ser calibrados com quedas reais; o relatorio deve dizer que os cenarios sinteticos nao os validam. `AgentLoop` ganhou janela e limiar de corroboracao configuraveis (padrao inalterado: 10 amostras, 20 m/s2).
- **Decidido por:** proposto com assistencia de IA em 02/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-13 - Fluxo de confirmacao "voce esta bem?"
- **Data:** 02/12/2026
- **Decisao:** O prazo e o envio do alerta vivem em `FallMonitor`/`CheckInSession` (tarefa T3 do servico), nao na Activity. A tela `CheckInActivity` e a notificacao de tela cheia apenas observam e respondem. Prazo configuravel (15/30/60 s, padrao 30 s).
- **Alternativas consideradas:** dialogo dentro da MainActivity; temporizador na Activity.
- **Motivo:** A queda real ocorre com o aparelho no bolso e a tela bloqueada; um dialogo na Activity nao aparece e um temporizador na Activity morre com ela. Parar o monitoramento durante a confirmacao dispara o alerta em vez de engolir o acidente.
- **Consequencias:** Limitacao declarada: se o processo for morto pelo sistema durante a contagem, o alerta nao sai (START_STICKY recria o servico, mas nao a contagem). Android 14 exige permitir "tela cheia" nas configuracoes do app para o aviso sobre o bloqueio.
- **Decidido por:** proposto com assistencia de IA em 02/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-14 - Correcoes na aquisicao e no servico
- **Data:** 02/12/2026
- **Decisao:** (1) copiar os valores do `SensorEvent` no callback; (2) reter o evento de maior |a| entre duas leituras de 50 Hz; (3) acuracia de velocidade padrao 1,0 m/s quando o GNSS nao informa (hasSpeedAccuracy); (4) `scheduleAtFixedRate` no lugar de `scheduleWithFixedDelay`; (5) remover os listeners de acelerometro e GPS em `onDestroy`; (6) WakeLock sem prazo, liberado em `onDestroy`; (7) T1 e T3 em threads separadas com prioridade monotonica; (8) `allowBackup=false`; (9) `AuthenticatedCipher` deixa o provedor gerar o IV (`getIV()`) e `KeyStoreManager` so usa chave em memoria quando o AndroidKeyStore NAO existe (JVM dos testes).
- **Alternativas consideradas:** manter o comportamento anterior.
- **Motivo:** (1) o Android reaproveita o objeto do evento; (2) um impacto dura 20 a 60 ms e a leitura de "ultimo evento" a 50 Hz pode pular o pico; (3) `getSpeedAccuracyMetersPerSecond()` devolve 0 quando nao informado, o que daria peso infinito ao GNSS no WLS; (4) "WithFixedDelay" soma a execucao ao periodo e deriva; (5) os sensores continuavam ligados apos parar; (6) o WakeLock de 35 min existia para o ensaio e faria o detector parar sozinho; (8) dado pessoal cifrado com chave do Keystore nao e restauravel de qualquer forma. (9) chaves do Android Keystore exigem cifragem randomizada e rejeitam IV fornecido pelo chamador (`Caller-provided IV not permitted`): a cifra original so funcionava na JVM, onde caia numa chave em memoria; no aparelho, nenhum contato nem nome de operador era gravado. O fallback silencioso para chave efemera tambem foi removido do caminho do aparelho, pois tornaria os dados ilegiveis apos reiniciar o app.
- **Consequencias:** O retem-pico enviesa levemente |a| para cima em caminhada (maximo de poucos eventos por leitura). A bateria sofre mais com o WakeLock continuo; `PowerPolicy` (Anexo H) nao foi implementada.
- **Decidido por:** proposto com assistencia de IA em 02/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-15 - Tabela de tarefas medida e laboratorio de cenarios
- **Data:** 02/12/2026
- **Decisao:** A tabela de tarefas da tela vem do `Profiler` (media, p99, maximo, jitter) e o tempo de resposta e calculado por `RateMonotonicAnalyzer`; os valores fixos anteriores foram removidos. Cenarios sinteticos (queda, tropeco, pico isolado, caminhada) com semente fixa percorrem o mesmo caminho do dado real.
- **Alternativas consideradas:** manter a tabela estatica; testar somente com quedas reais.
- **Motivo:** "Ci medido, nao afirmado" (Cap. 6); quedas reais sao dificeis de repetir e perigosas, e os cenarios tornam o ensaio reproduzivel (Cap. 5).
- **Consequencias:** Ci = maximo observado (estimativa conservadora, nao prova de WCET); analise uniprocessador sem bloqueio. Os cenarios sao aproximacoes fisicas, nao dados reais, e devem ser rotulados como simulacao no relatorio e na apresentacao. Corrigido tambem `LeaderClusterer.predict()` (distancia infinita sem cluster aprendido lancava excecao).
- **Decidido por:** proposto com assistencia de IA em 02/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-16 - Catalogo de ferramentas JSON, validador de saida e motor com modelo substituivel
- **Data:** 06/12/2026
- **Decisao:** Todo motor responde com uma chamada JSON `{"ferramenta","argumentos"}` de um catalogo de 4 ferramentas (`registrar_queda`, `registrar_imobilidade`, `seguir_monitorando`, `declarar_evidencia_insuficiente`), conferida pelo `OutputValidator` (extrai da primeira `{` a ultima `}`, confere ferramenta, obrigatorios, tipos, faixas e campos extras) e contada. O motor com modelo e um `FallModelEngine`: regressao logistica sobre 8 caracteristicas fisicas (pico, queda livre, variancia pos-impacto, mudanca de orientacao...), gravada em arquivo JSON no diretorio do app. O `AgentLoop` roda o modelo numa thread com orcamento de 50 ms; estouro, excecao, saida invalida, arquivo ausente ou abstencao do modelo levam ao `SignatureRuleEngine` (piso).
- **Alternativas consideradas:** LiteRT-LM com modelo de linguagem (D-06); manter o `LocalEngine` stub.
- **Motivo:** sem modelo que rode, "desligar o modelo em execucao" e a comparacao da Cap. 10 nao tinham significado. Um LLM nao cabia no prazo e nao e versionavel; a regressao logistica treina no aparelho em ~1 s a partir das sementes de ajuste.
- **Consequencias:** nao e um modelo de linguagem; a abstencao e por limiar (p entre 0,35 e 0,65), nao calibrada por predicao conforme. O arquivo do modelo nao e versionado: e gerado pelo botao "Ligar modelo". O `LocalEngine` antigo continua so como stub do teste de contrato.
- **Decidido por:** proposto com assistencia de IA em 06/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-17 - Malha termica
- **Data:** 06/12/2026
- **Decisao:** `ThermalGovernor` le a temperatura da bateria a cada 2 s e reconfigura o periodo de T1 (20 -> 40 -> 50 ms) e pausa o modelo acima de 42 °C, com histerese (sobe 39/42, desce 40,5/37,5).
- **Alternativas consideradas:** `PowerManager.getThermalHeadroom` (API 30+ e nem todo fabricante implementa); reduzir apenas a UI.
- **Motivo:** requisito "Aquecimento" e "Protecao do aparelho"; o modelo e acessorio e e o primeiro a sair; 20 Hz ainda pegam o impacto e a janela de 1,5 s.
- **Consequencias:** na demonstracao o aquecimento e simulado (deslocamento somado a leitura real, rotulado). A curva malha aberta x fechada do relatorio vem de uma planta termica simulada (tau = 120 s), nao de medicao.
- **Decidido por:** proposto com assistencia de IA em 06/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-18 - Frota por HTTP minimo na rede local
- **Data:** 06/12/2026
- **Decisao:** `FleetNode` (socket puro, porta 8765): `GET /tempo` (4 carimbos, fica a troca de menor atraso), `POST /alerta` (fusao se Δt corrigido <= 2 s e distancia <= 50 m), `GET /estado`. Um no em Python (`docs/frota/no_frota.py`) fala o mesmo protocolo para usar o notebook como segundo no.
- **Alternativas consideradas:** Wi-Fi Direct/Nearby (mais codigo e permissoes), MQTT (precisa de broker).
- **Motivo:** o enunciado pede transporte HTTP minimo; a rede da universidade isola clientes, por isso um aparelho abre o ponto de acesso.
- **Consequencias:** o alerta entre nos leva posicao em claro dentro da rede local (registrar no modelo de ameaca). Deriva medida em teste com sockets reais em localhost (deriva injetada); com aparelhos reais o numero vem da tela.
- **Decidido por:** proposto com assistencia de IA em 06/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-19 - Ensaio cego e speedup medido
- **Data:** 06/12/2026
- **Decisao:** separacao congelada em 06/12/2026: ajuste com sementes 1-800, avaliacao com 400 cenarios retidos (sementes 100000-100399) de 9 tipos com parametros sorteados (inclusive casos-limite: queda lenta, sentar com forca, deitar rapido). Os 4 motores sao avaliados nos mesmos dados, decidindo a cada 100 ms. Speedup: reprocessar o ensaio com 1-8 threads, 5 repeticoes cada apos aquecimento; P por minimos quadrados sobre Amdahl e Karp-Flatt.
- **Alternativas consideradas:** manter o `AmdahlLawTest` teorico (P arbitrado); dados reais de queda (nao ha).
- **Motivo:** o enunciado pede metricas nos dois motores e speedup medido com dispersao.
- **Consequencias:** os dados sao sinteticos; o "cego" e de separacao (o modelo nunca viu as sementes de avaliacao), nao de origem. O speedup do relatorio foi medido no computador de desenvolvimento (4 nucleos); o botao "Medir speedup" repete no aparelho.
- **Decidido por:** proposto com assistencia de IA em 06/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.

## D-20 - Veto fisico do modelo e localizacao do SMS no aparelho real
- **Data:** 06/12/2026
- **Decisao:** no app, o modelo logistico so declara queda com pico >= 20 m/s², mudanca de postura >= 30° e (queda livre >= 60 ms ou pico >= 28 m/s²); vetado, abstem-se e decide o SignatureRuleEngine. Corroboracao fisica volta a 18 m/s². Posicao de cenario simulado separada da posicao real; localizacao por rede como reserva, ultima posicao conhecida (< 2 min) e troca de posicao so por outra tao precisa (ou se a atual tiver > 30 s).
- **Alternativas consideradas:** subir o limiar de probabilidade do modelo; retreinar com dados de manuseio (nao ha dados reais); desligar o modelo no aparelho.
- **Motivo:** no teste com o moto g54, girar/apoiar o celular gerava alertas e o SMS saiu com posicao longe da real.
- **Consequencias:** ensaio cego do app passa a 0 falsos positivos e sensibilidade 61,9 % (antes 10 FP e 74,6 %). `FieldVetoTest` cobre o caso de manuseio. Precisao do GPS em campo ainda a confirmar no aparelho.
- **Decidido por:** proposto com assistencia de IA em 06/12/2026; **confirmado por Luiza Goulart Silva em 06/12/2026**.
