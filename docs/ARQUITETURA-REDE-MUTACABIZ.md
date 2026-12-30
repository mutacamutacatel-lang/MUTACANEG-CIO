# Arquitectura oficial de rede MUTACABIZ

## Objectivo
Cada instalação MUTACABIZ funciona como um nó autónomo, com servidor/serviços locais, base de dados local e motor de actividades independente do motor de comunicação. A Internet não é necessária para Vitrine própria, Estoque, Caixa, Perfil ou acesso aos dados locais.

## Propriedade e persistência
- Vitrine própria: persistida exclusivamente no dispositivo proprietário.
- Vitrines de terceiros: recebidas como espelhos temporários em memória; nunca inseridas na base local, IndexedDB, localStorage, cache offline ou backup.
- Conversas, SMS e comentários: persistidos localmente nos dispositivos participantes. A fila de saída e os recibos ficam no dispositivo de origem/destino.
- Produtos, estoque, caixa, perfil e registos empresariais: permanecem na base local do dispositivo/empresa, segundo as permissões existentes.
- Imagens: permanecem locais; o relay não aceita imagens, Base64, HTML ou páginas completas.

## Relay online
O serviço sync-api foi convertido para retransmissão WebSocket sem base de dados:
- mantém em RAM apenas sockets, salas e contadores temporários de tráfego;
- retransmite eventos apenas para dispositivos ligados;
- não armazena, indexa, enfileira ou recupera conteúdo depois de uma desconexão;
- não guarda vitrines, mensagens, SMS, comentários, likes, produtos ou perfis;
- não usa GPS nem recolhe coordenadas;
- ao perder a ligação, anuncia presença offline; os clientes removem o espelho remoto.

Eventos: presence:online/offline/request, showcase:announce/withdraw, message:deliver, sms:deliver, comment:deliver, like:deliver e delivery:ack.

## Orçamento de dados
- Tecto de aplicação: 512.000 bytes por hora e por dispositivo (0,5 MB decimal).
- Contabiliza quadros de aplicação recebidos e enviados pelo relay.
- O tráfego real da operadora será ligeiramente superior por causa de TLS/TCP/WebSocket e metadados.
- Ao atingir o tecto, a ligação é encerrada até à janela seguinte.
- O cliente deve usar JSON compacto, deltas, deduplicação, sem polling frequente e sem imagens.
- Não se pode prometer 0,5 MB exactos no contador da operadora; validar em dispositivos e SIM reais.

## Presença e latência
- Heartbeat WebSocket a cada 2 segundos.
- O relay encerra ligações sem resposta e difunde presence:offline.
- Meta: espelhamento em até 4 segundos quando a rede está disponível e o processo Android está activo. É uma meta de engenharia, não uma garantia em redes suspensas/intermitentes.
- A Mesh deve anunciar presença e retirar vitrines directamente entre pares; não depende do servidor online.

## GPS
Foram removidas do AndroidManifest as permissões ACCESS_FINE_LOCATION e ACCESS_COARSE_LOCATION, a feature GPS e a consulta geo; também foi removida a dependência Play Services Location. O código legado de GPS no index.html ainda precisa de remoção integral antes de declarar a funcionalidade completamente eliminada.

## Trabalho de integração obrigatório no APK
1. Derivar no dispositivo roomToken = HMAC-SHA256(chaveMeshDaEmpresa, "MUTACABIZ-RELAY-v1"); nunca enviar a chave original.
2. Ligar ao endpoint WebSocket do relay somente quando houver Internet.
3. Publicar apenas pequenos deltas de vitrine, sem imagens; responder a presence:request com a vitrine própria em memória.
4. Guardar vitrines remotas apenas em memória e removê-las em presence:offline, timeout ou perda de sessão.
5. Nunca gravar vitrines remotas na base local, IndexedDB, localStorage, cache ou backup.
6. Guardar conversas/SMS/comentários localmente e usar fila local com IDs idempotentes e ACK; se o destinatário estiver offline, manter a mensagem no dispositivo de origem e tentar novamente quando voltar.
7. Implementar o mesmo ciclo de presença/expiração para Mesh Bluetooth/Wi-Fi, sem relay de Internet.
8. Remover todos os botões, funções, campos, eventos e metadados GPS restantes no index.html e eliminar qualquer chamada de localização.
9. Isolar o motor de rede do motor da interface; todas as operações locais devem continuar sem esperar por rede.
10. Medir consumo por dispositivo durante 60 minutos e testar anúncio/remoção de vitrine em dois dispositivos, online e Mesh.

## Estado desta alteração
Implementado no repositório: relay sem PostgreSQL, sem persistência de conteúdo, WebSocket de retransmissão, limite de 512.000 bytes/h/dispositivo, heartbeat e remoção das permissões/dependência Android de GPS.
Ainda não implementado: integração do WebSocket no APK, armazenamento apenas em memória das vitrines secundárias, filas persistentes locais de mensagens, remoção completa do código GPS legado e testes de dois dispositivos.
