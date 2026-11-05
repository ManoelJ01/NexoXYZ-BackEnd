# Backend NEXO

Spring Boot 4.1.1, Java 21, MySQL 8.4, Flyway, Spring Security, JWT HS256 e chat em tempo real via WebSocket/STOMP.

## Iniciar

1. Copie `.env.example` para `.env` e troque todas as senhas e o segredo JWT. O arquivo documenta as configurações de servidor, banco, autenticação, CORS, mapas/roteamento e pedágios. Para executar o processo Java fora do Docker, disponibilize essas variáveis no ambiente do processo.
2. Em `backend/`, execute `docker compose up -d`. Pode usar um MySQL próprio com banco `nexo` e usuário configurado por `DB_URL`, `DB_USER` e `DB_PASSWORD`.
3. Execute `mvn spring-boot:run` em `backend/`.
4. Em `frontend/`, execute `npm install` e `npm run dev`; o Vite encaminha `/api` para `localhost:8080`.
5. Entre com `BOOTSTRAP_EMAIL` e `BOOTSTRAP_PASSWORD`. A conta inicial é criada somente quando a tabela de usuários está vazia. Em **Configurações → Contas de acesso**, crie as contas dos demais perfis.

O `JWT_SECRET` precisa ter ao menos 32 bytes. O token de login expira após oito horas. O chat valida o mesmo JWT no quadro STOMP `CONNECT`; depois de conectado, o usuário só pode enviar para `/app/chat/send` e assinar sua própria fila `/user/queue/chat`.

Exemplo de variáveis no PowerShell antes de iniciar o Java (substitua os valores):

```powershell
$env:DB_PASSWORD = 'senha-do-usuario-mysql'
$env:JWT_SECRET = 'segredo-aleatorio-com-pelo-menos-32-bytes'
$env:BOOTSTRAP_EMAIL = 'admin@example.com'
$env:BOOTSTRAP_PASSWORD = 'senha-inicial-forte'
mvn spring-boot:run
```

Em produção, encaminhe `/api` pelo mesmo domínio do frontend ou configure um proxy reverso. O token expira após oito horas.

## API

| Método | Rota | Uso |
| --- | --- | --- |
| POST | `/api/auth/login` | `{ "email": "...", "password": "..." }` → token JWT e perfil |
| POST | `/api/users` | Cria usuário; apenas administrador; senha mínima de 12 caracteres |
| GET | `/api/state` | Estado operacional e revisão |
| PUT | `/api/state` | Salva `{ "revision": 0, "data": {...} }`; rejeita revisão desatualizada |
| GET | `/api/chat/users` | Usuários ativos disponíveis para conversa direta |
| GET | `/api/chat/conversations` | Canais e conversas do usuário autenticado |
| POST | `/api/chat/direct` | `{ "userId": 2 }` → inicia ou recupera o par direto único |
| GET | `/api/chat/conversations/{id}/messages?limit=50&beforeId=...` | Histórico paginado; somente participantes autorizados |
| POST | `/api/chat/conversations/{id}/read` | Marca como lidas as mensagens atuais da conversa |
| GET | `/api/chat/unread` | Contador de mensagens não lidas |
| GET | `/api/insights/metrics?from=YYYY-MM-DD&to=YYYY-MM-DD&vehicleId=...` | Indicadores financeiros e operacionais no mesmo período |
| GET | `/api/insights/alerts` | Alertas calculados a partir dos registros atuais |
| POST | `/api/routes/trips/{tripId}/estimate` | Calcula a geometria da viagem persistida e grava uma estimativa demonstrativa pelo total de eixos |
| GET | `/api/routes` | Rotas do usuário autenticado |
| GET | `/api/routes/summary` | Resumo das rotas associadas às viagens e das estimativas demonstrativas |
| GET | `/api/routes/reverse-geocode?lat=...&lon=...` | Município e UF do ponto selecionado no mapa |
| GET | `/api/routes/{id}` | Geometria persistida e histórico da estimativa |
| POST | `/api/routes/{id}/refresh` | Atualiza a geometria e estimativa da viagem associada |

Todas as rotas exceto login exigem `Authorization: Bearer <token>`. Flyway cria as tabelas relacionais. Na primeira inicializacao, o backend cria um estado operacional vazio; os registros enviados pelo usuario sao persistidos no MySQL. A revisao em `operation_meta` rejeita escritas concorrentes.

### Chat em tempo real

O endpoint `/ws` usa STOMP sobre WebSocket. O cliente envia o mesmo JWT no cabeçalho nativo `Authorization: Bearer <token>` do quadro `CONNECT`; sem JWT válido ou conta ativa, a conexão não pode assinar filas nem enviar mensagens. Os destinos permitidos são `/app/chat/send` e a fila privada `/user/queue/chat`. O remetente é obtido do principal validado no servidor, e cada leitura/envio confere a participação na conversa.

O projeto não tem um campo separado de departamento: contas possuem e-mail, perfil e estado ativo. Por isso, os grupos seguem os perfis cadastrados: “Geral” fica disponível a todos; “Administradores”, “Operações”, “Manutenção”, “Financeiro” e “Diretoria” ficam visíveis apenas ao perfil correspondente. Essa regra é validada no backend, sem inferir acesso a grupos a partir das permissões de módulos. Conversas diretas podem ser iniciadas entre usuários ativos e são únicas por par. A migração Flyway `V7__chat_messaging.sql` adiciona conversas, participantes e mensagens. O histórico fica no MySQL e pode ser carregado em páginas de até 100 mensagens.

Permissões de escrita: Administrador pode alterar todos os módulos; Operação altera frota, motoristas, viagens e reconhecimento de alertas; Manutenção altera frota, ordens e alertas; Financeiro altera abastecimentos e alertas; Diretoria consulta. O front desabilita as ações indisponíveis, e o servidor verifica a permissão em cada atualização. O endpoint de estado preserva o contrato agregado das telas; em cargas maiores, vale evoluir para comandos por módulo e atualizações pontuais no banco.

### Rotas, mapa e pedágios

`NOMINATIM_URL` e `OSRM_URL` configuram geocodificação e roteamento; por padrão, usam serviços públicos. A origem, destino e quantidade de eixos vêm da viagem e do veículo salvos. O backend persiste uma única rota por usuário e viagem. O total de pedágio é uma estimativa demonstrativa calculada como distância em km × (R$ 0,20 + R$ 0,12 por eixo). Esse número não representa tarifas reais, não identifica praças e não vem de um provedor comercial. O alerta "Valor fictício para demonstração — não representa uma tarifa real." é exibido no Financeiro. Configure `NEXO_CONTACT_EMAIL` para identificar as consultas de geocodificação conforme as políticas do serviço público.

`MUNICIPALITY_QUERY_URL` configura a consulta pontual dos polígonos municipais do Serviço Geológico do Brasil usada nos popups do mapa. Se o ponto não cair em um polígono identificável, `MUNICIPAL_SEATS_QUERY_URL` busca a sede municipal mais próxima em uma camada do IBGE, limitada a 25 km. As respostas são cacheadas por coordenada; sem município confiável, o mapa informa que a localização está indisponível.

Os valores monetários usam `DECIMAL`; `toll_price_history` registra a primeira estimativa e suas alterações. A migração `V5__trip_route_estimates.sql` adiciona a configuração de eixos e preserva os vínculos das viagens. O modelo ainda mantém tabelas para futuras respostas de provedores, mas nenhum dado é tratado como tarifa oficial. Sem eixos cadastrados, a rota é salva sem valor e a interface informa o dado faltante.

O mapa usa tiles OpenStreetMap com atribuição visível. As linhas vêm da geometria do OSRM e não são linhas retas entre pontos. O projeto não possui uma fonte de telemetria/GPS: veículos sem coordenadas reais não recebem marcadores, e a interface informa "Rastreamento real não configurado". Não há posições artificiais na aplicação.

## Verificação

`mvn verify` valida migrações, persistência relacional, permissões, autenticação e cálculo de rotas com respostas controladas apenas nos testes. Em `frontend/`, `npm test` valida os cálculos e transições do front. Não são exigidas credenciais de pedágio. Geocodificação e roteamento dependem dos serviços públicos configurados por `NOMINATIM_URL` e `OSRM_URL`.
