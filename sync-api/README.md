# MUTACABIZ Relay — servidor sem armazenamento

Este serviço é exclusivamente um retransmissor em tempo real. Não usa PostgreSQL, Redis, disco, filas persistentes nem armazenamento de vitrines, mensagens, SMS, comentários ou likes.

## Responsabilidades
- Descoberta de dispositivos online por sala privada derivada localmente da chave da empresa.
- Retransmissão em tempo real de presença, vitrines, mensagens, SMS, comentários, likes e confirmações.
- Encaminhamento apenas para sockets ligados. Se o destinatário estiver offline, o relay não guarda nem enfileira o conteúdo.
- Limite de tráfego de aplicação: 100 MiB (104.857.600 bytes) por dispositivo numa janela móvel de 24 horas. Contabiliza quadros recebidos e enviados pelo relay; overhead de rede/TLS do operador não está incluído.
- Heartbeat WebSocket de 2 segundos para detectar desconexões rapidamente.

## Proibições
- Não guardar vitrines, imagens, conversas, SMS, comentários ou likes.
- Não guardar perfis, produtos, estoque, caixa ou dados da empresa.
- Não usar base de dados persistente.
- Não usar GPS nem recolher localização.
- Não sincronizar páginas completas nem imagens.

## Protocolo WebSocket
Endpoint: GET /v1/relay. Primeiro quadro:
{"type":"hello","company":"ID_EMPRESA","device":"ID_DISPOSITIVO","roomToken":"64-hex"}
O roomToken deve ser derivado no dispositivo por HMAC-SHA256 da chave local da empresa e do contexto fixo MUTACABIZ-RELAY-v1. A chave original nunca deve ser enviada. Todos os dispositivos da mesma empresa derivam o mesmo token.

Eventos permitidos após autenticação:
- ping, presence:request
- showcase:announce, showcase:withdraw
- message:deliver, sms:deliver, comment:deliver, like:deliver, delivery:ack

Os conteúdos são retransmitidos sem persistência. Vitrines devem conter apenas campos de texto/número pequenos; nunca imagens ou HTML. O cliente solicita anúncios de vitrine aos pares online ao entrar na rede, sem depender de snapshots guardados pelo relay.

## Railway
- Build a partir de sync-api/Dockerfile.
- Não configurar DATABASE_URL, PostgreSQL ou Redis.
- Apenas PORT (fornecido pelo Railway) é necessário.
- Uma instância mantém apenas sockets e presença transitória em memória. Reiniciar limpa toda a presença; os dispositivos reconectam e anunciam novamente.

## Limites
O orçamento do relay é de 100 MiB (104.857.600 bytes) por dispositivo numa janela móvel de 24 horas. O relay contabiliza bytes de quadros de aplicação recebidos e enviados; o tráfego real da operadora será superior devido a TLS/TCP/WebSocket, cabeçalhos e metadados. O limite é aplicado em memória e reinicia se o processo do servidor reiniciar; por isso, o APK também tem de manter um contador diário persistente no próprio dispositivo para aplicar o limite efectivo mesmo após reinícios. O limite é um tecto, não uma meta de consumo: a aplicação deve usar muito menos quando não houver alterações, comprimir mensagens e nunca transferir imagens.
O objectivo de apresentar a vitrine e os seus dados essenciais em até 4 segundos depende da rede e do estado do Android; não é uma garantia para transferir integralmente conteúdos extensos em qualquer ligação.

## Trabalho ainda necessário no APK
Implementar WebSocket, derivação local do roomToken, aplicação de eventos sem bloquear a interface, armazenamento local apenas da vitrine própria e de mensagens persistentes, remoção de vitrines remotas quando a presença expirar, remoção de permissões/código GPS e partilha de presença pela Mesh local sem depender do relay de Internet.
