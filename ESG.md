# ESG e emissões

## Fatores

A migração `V9__esg_emission_factors.sql` cria a tabela `emission_factor` e carrega fatores publicados no **Inventário Nacional de Emissões Atmosféricas por Veículos Automotores Rodoviários 2025**, Tabela 4.1.1.1.c, para os valores de 2004–2024:

| Combustível | Fator inicial | Referência |
| --- | ---: | --- |
| Diesel mineral | 2,63 kg CO₂/L | Inventário Nacional 2025 |
| Gasolina automotiva | 2,23 kg CO₂/L | Inventário Nacional 2025 |
| Biodiesel | 2,46 kg CO₂/L | Inventário Nacional 2025 |

Fonte oficial: [Inventário Nacional de Emissões Atmosféricas por Veículos Automotores Rodoviários 2025](https://www.gov.br/transportes/pt-br/assuntos/sustentabilidade/mudanca-do-clima/0_ineavar_2025.pdf). Os fatores são de CO₂ de escapamento, não incluem emissões a montante. A aplicação a misturas de diesel e biodiesel depende da composição conhecida; o sistema não estima a fração da mistura.

Administradores podem atualizar ou cadastrar fatores pelo `PUT /api/esg/factors`. Cada fator mantém combustível, valor em kg CO₂/L, ano, fonte, URL, metodologia e estado ativo.

## Cálculos e proveniência

- Emissões = litros registrados em viagem concluída × fator ativo em kg CO₂/L.
- Distância = km final − km inicial.
- Eficiência = distância / litros registrados.
- CO₂ em toneladas = kg CO₂ / 1.000.

O backend usa o tipo de combustível cadastrado no veículo para viagens, pois os abastecimentos atuais não têm vínculo com uma viagem. Abastecimentos não são usados como consumo nem telemetria e não são exibidos neste dashboard. Para viagens sem combustível ou fator compatível, não atribui emissões. A memória de cálculo da interface exibe combustível, fator/ano e resultado por viagem.



## Endpoints

- `GET /api/esg/dashboard`: indicadores e séries, filtros `from`, `to`, `vehicleId`, `tripId`, `fuelType`.
- `GET /api/esg/factors` e `PUT /api/esg/factors`: consulta e atualização administrativa dos fatores.

## CO2 evitado (estimativa comparativa)

Para cada viagem concluída dentro do período, a API procura uma referência anterior com o mesmo combustível e trajeto comparável. Um trajeto é comparável quando origem e destino coincidem, ou quando compartilha ao menos um terminal e a distância difere em no máximo 20%.

A hierarquia é:

1. Eficiência ponderada por quilômetros e litros de até 12 viagens anteriores do próprio veículo, exigindo ao menos 2 observações.
2. Eficiência ponderada de até 12 viagens anteriores de veículos do mesmo modelo, mesmo número de eixos quando cadastrado e mesmo combustível, exigindo ao menos 3 observações de ao menos 2 veículos.
3. Eficiência km/L positiva cadastrada no veículo, associada ao combustível atual do cadastro.

Viagens incompletas, não concluídas, com distância/consumo nulo ou negativo, combustível ausente, id repetido ou sem trajetória comparável não servem de amostra. As amostras precisam ser anteriores à data da viagem avaliada; viagens do mesmo dia são excluídas por não haver ordenação temporal confiável.

- Consumo esperado (L) = distância da viagem (km) / eficiência de referência (km/L).
- Diferença de combustível (L) = consumo esperado - consumo real.
- CO2 evitado (kg) = diferença positiva (L) × fator ativo do combustível (kg CO2/L).
- Emissão adicional (kg) = módulo da diferença negativa (L) × fator ativo (kg CO2/L).

O indicador agregado soma CO2 evitado positivo e informa emissões adicionais separadamente, sem compensar as duas grandezas. A série mensal de economia inclui apenas litros positivos em comparações válidas; um mês sem comparações retorna valor nulo, nunca zero artificial. O endpoint calcula os resultados a cada consulta a partir do estado operacional persistido e dos fatores ativos; não grava comparações duplicadas.
As viagens novas gravam um snapshot do combustível no agendamento e confirmam o combustível cadastrado quando saem para operação. Viagens legadas sem snapshot não são usadas como amostras históricas, pois o modelo anterior não guardava o combustível no momento da viagem; atribuir o combustível atual do veículo a esse histórico poderia misturar combustíveis. Para emissões operacionais já existentes, a tela preserva o comportamento anterior e usa o combustível atualmente cadastrado quando o snapshot está ausente.
A API interpreta timestamps de chegada e saída no fuso `America/Sao_Paulo`, convertendo instantes UTC para a data local antes de aplicar os filtros `from` e `to`. Datas ausentes ou inválidas não são classificadas artificialmente como hoje.