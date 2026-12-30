# MUTACABIZ Sync API

API independente para operações incrementais por empresa/dispositivo.

## Endpoints
- `GET /health`
- `POST /v1/sync/push` — lotes de até 50 operações; idempotência por `(company_id, op_id)`.
- `GET /v1/sync/pull?since=<seq>&limit=200` — devolve operações posteriores ao cursor, sem eco para o dispositivo de origem.

## Segurança
Todos os endpoints de sincronização exigem HMAC-SHA256. A chave efectiva da empresa é derivada no servidor:
`HMAC-SHA256(MCB_SYNC_MASTER_KEY, "MUTACABIZ|<companyId>")`.
A assinatura cobre método, caminho completo, timestamp e corpo JSON (em GET, corpo vazio). Tolerância temporal: 5 minutos. O segredo mestre nunca deve ser incluído no APK nem no repositório.

## Variáveis Railway
- `DATABASE_URL` — referência privada ao PostgreSQL.
- `MCB_SYNC_MASTER_KEY` — segredo aleatório longo, definido como variável secreta no Railway.
- `PORT` — atribuído pelo Railway.
- `PGSSL` — opcional; `disable` apenas para desenvolvimento local.

## Contrato da operação
`{opId, entity, entityId, field, value, version:{counter,deviceId}, deleted?}`.
O servidor rejeita valores/imagens base64 e chaves de imagem. O cliente deve guardar a fila localmente e só removê-la após ACK correspondente. Nunca enviar imagens, páginas inteiras ou snapshots.
