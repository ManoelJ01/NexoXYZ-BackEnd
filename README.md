# Backend NEXO

Spring Boot 4.1.1, Java 21, MySQL 8.4, Flyway, Spring Security, JWT HS256 e integração com API de chat compatível com OpenAI.

## Iniciar

1. Copie `.env.example` para `.env` e troque todas as senhas e o segredo JWT. O arquivo contém todas as configurações suportadas pelo backend: servidor (`PORT`), banco (`DB_URL`, `DB_USER`, `DB_PASSWORD` e `MYSQL_ROOT_PASSWORD`), autenticação (`JWT_SECRET`, `BOOTSTRAP_EMAIL` e `BOOTSTRAP_PASSWORD`), assistente (`AI_API_URL`, `AI_API_KEY` e `AI_MODEL`) e CORS (`FRONTEND_ORIGIN`). Para executar o processo Java fora do Docker, disponibilize essas variáveis no ambiente do processo.
2. Em `backend/`, execute `docker compose up -d`. Pode usar um MySQL próprio com banco `nexo` e usuário configurado por `DB_URL`, `DB_USER` e `DB_PASSWORD`.
3. Execute `mvn spring-boot:run` em `backend/`.
4. Em `frontend/`, execute `npm install` e `npm run dev`; o Vite encaminha `/api` para `localhost:8080`.
5. Entre com `BOOTSTRAP_EMAIL` e `BOOTSTRAP_PASSWORD`. A conta inicial é criada somente quando a tabela de usuários está vazia. Em **Configurações → Contas de acesso**, crie as contas dos demais perfis.

O `JWT_SECRET` precisa ter ao menos 32 bytes. `AI_API_KEY` é exigida apenas para `/api/assistant/ask`. `AI_API_URL` e `AI_MODEL` permitem trocar o provedor compatível; o padrão é a [API de Chat Completions](https://platform.openai.com/docs/api-reference/chat/create) e `gpt-4.1-mini`. O assistente pode receber dados operacionais enviados pela aplicação; revise a política de dados do provedor antes de habilitar o serviço com registros reais.

Exemplo de variáveis no PowerShell antes de iniciar o Java (substitua os valores):

```powershell
$env:DB_PASSWORD = 'senha-do-usuario-mysql'
$env:JWT_SECRET = 'segredo-aleatorio-com-pelo-menos-32-bytes'
$env:BOOTSTRAP_EMAIL = 'admin@example.com'
$env:BOOTSTRAP_PASSWORD = 'senha-inicial-forte'
$env:AI_API_KEY = 'chave-do-provedor'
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
| POST | `/api/assistant/ask` | `{ "question": "..." }` → `{ "answer": "..." }` |
| GET | `/api/insights/metrics?from=YYYY-MM-DD&to=YYYY-MM-DD&vehicleId=...` | Indicadores financeiros e operacionais no mesmo período |
| GET | `/api/insights/alerts` | Alertas calculados a partir dos registros atuais |

Todas as rotas exceto login exigem `Authorization: Bearer <token>`. Flyway cria as tabelas relacionais. Na primeira inicializacao, o backend cria um estado operacional vazio; os registros enviados pelo usuario sao persistidos no MySQL. A revisao em `operation_meta` rejeita escritas concorrentes.

Permissões de escrita: Administrador pode alterar todos os módulos; Operação altera frota, motoristas, viagens e reconhecimento de alertas; Manutenção altera frota, ordens e alertas; Financeiro altera abastecimentos e alertas; Diretoria consulta. O front desabilita as ações indisponíveis, e o servidor verifica a permissão em cada atualização. O endpoint de estado preserva o contrato agregado das telas; em cargas maiores, vale evoluir para comandos por módulo e atualizações pontuais no banco.

## Verificação

`mvn test` valida migração, persistência relacional, permissões e o fluxo HTTP de login, leitura, escrita e assistente com um provedor simulado. Em `frontend/`, `npm test` valida os cálculos e transições do front. A integração com um provedor externo real requer `AI_API_KEY` válida.
