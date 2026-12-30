# MUTACABIZ Sync API

API independente para operações incrementais por empresa/dispositivo, com PostgreSQL persistente.

## Endpoints
- `GET /health`
- `POST /v1/company/enroll` — registo inicial, exclusivamente no dispositivo ADMIN, protegido por código de activação configurado apenas no Railway.
- `POST /v1/sync/push` — lotes de até 50 operações; idempotência por `(company_id, op_id)`.
- `GET /v1/sync/pull?since=<seq>&limit=200` — operações posteriores ao cursor, sem eco para o dispositivo de origem.

## Autenticação e activação
O segredo de activação `MCB_SYNC_ENROLLMENT_KEY` é apenas variável secreta do Railway; nunca deve ser incluído no APK ou repositório. O administrador regista a empresa uma única vez enviando companyId, deviceId, a chave mesh existente da empresa e role=ADMIN por HTTPS. O servidor guarda apenas hash scrypt com salt aleatório. Os pedidos seguintes enviam a chave mesh existente em `X-MCB-Key` sobre HTTPS e são validados contra o hash guardado. Não existe substituição automática da chave de uma empresa já registada.

## Variáveis Railway
- `DATABASE_URL` — referência privada ao PostgreSQL.
- `MCB_SYNC_ENROLLMENT_KEY` — código de activação aleatório longo, definido como variável secreta no Railway.
- `PORT` — atribuído pelo Railway.
- `PGSSL` — opcional; `disable` apenas para desenvolvimento local.

## Contrato da operação
`{opId, entity, entityId, field, value, version:{counter,deviceId}, deleted?}`.
O servidor rejeita valores/imagens base64 e chaves de imagem. O cliente deve guardar a fila localmente e só removê-la após ACK correspondente. Nunca enviar imagens, páginas inteiras ou snapshots.
