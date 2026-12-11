# iScreen Mirror (Open Source)

App Android nativo, independente de middleware, para espelhar a tela do celular em
receptores de espelhamento baratos da família de chip **Hi-Chip B200** (vendidos sob
vários nomes de revenda — no nosso caso um "iScreen" com SSID `iScreen_777`,
servidor HTTP `hccastsmartdisplay/1.0.0`).

Projeto nascido de um processo de engenharia reversa do aparelho: mapeamos a API
HTTP de configuração do dispositivo (`/setting_get`, `/wifi_submit`,
`/upgrade_submit`, etc.) mas **o protocolo de vídeo do espelhamento em si ainda não
foi capturado**. Este repositório existe para documentar o progresso e permitir
que qualquer pessoa com o mesmo tipo de aparelho ajude a completar a engenharia
reversa.

## Por que não usar o app oficial?

O chip Hi-Chip B200 tem um app genérico chamado **HCCast**
(`com.hccast.hccast`), mas ele:
- não é desenvolvido por quem vende o aparelho com a marca "iScreen" (revenda sem
  suporte real);
- é fechado, cheio de anúncio/permissão desnecessária em alguns forks encontrados
  na Play Store;
- não dá controle sobre qualidade, latência ou integração com outros projetos
  (ex: times de música/DJ, automação residencial).

A ideia aqui é ter um app enxuto, 100% sob nosso controle, que a gente entende de
ponta a ponta.

## Estado atual do projeto

| Etapa | Status |
|---|---|
| Mapeamento da API HTTP de configuração do aparelho | ✅ Concluído |
| Wi-Fi do aparelho conectando na rede de casa (sem precisar trocar de rede no celular) | ✅ Concluído |
| Captura de tela no Android (`MediaProjection`) | ✅ Implementado |
| Codificação H.264 (`MediaCodec`) | ✅ Implementado |
| Envio de vídeo pela rede | 🟡 Implementado em modo **genérico de teste** (TCP, H.264 Annex-B cru) — funciona para validar com `ffplay`, mas **ainda não é o protocolo real que o aparelho espera** |
| Protocolo real de recepção do aparelho (porta, formato de pacote) | ❌ Não descoberto ainda — precisa de captura de tráfego (Wireshark/tcpdump) durante uma sessão de espelhamento feita pelo app oficial HCCast |
| Áudio | ❌ Não implementado |

## Como ajudar a descobrir o protocolo real

1. Instalar o app oficial **HCCast** (`com.hccast.hccast`) num celular Android.
2. Rodar `tcpdump` no roteador ou um proxy ARP/Wi-Fi monitor mode num notebook na
   mesma rede, filtrando o IP do aparelho.
3. Iniciar o espelhamento pelo app oficial e capturar os primeiros pacotes
   (handshake) + o fluxo de vídeo.
4. Abrir o `.pcap` e documentar: porta de destino, protocolo de transporte
   (TCP/UDP/RTP), formato dos pacotes (RTP padrão? Formato proprietário com
   cabeçalho simples?).
5. Abrir uma issue ou PR com o achado — a camada de envio (`StreamSender.kt`) foi
   desenhada para ser trocada sem mexer no resto do app.

## Arquitetura

```
app/
  MainActivity.kt          -> UI: pedir permissão de captura de tela, digitar IP:porta do aparelho, iniciar/parar
  ScreenCaptureService.kt  -> Foreground service: MediaProjection + VirtualDisplay + MediaCodec (encoder H.264)
  StreamSender.kt          -> Interface de transporte. Implementação atual: TcpRawH264Sender (modo de teste)
```

Trocar o transporte (quando descobrirmos o protocolo real) é só implementar outra
classe que satisfaça a interface `StreamSender` e trocar a instância usada no
`ScreenCaptureService`.

## Testando o modo atual (genérico, sem o aparelho)

Com o aparelho ainda não resolvido, dá pra validar a captura+codificação local:

```bash
# no computador, na mesma rede do celular
ffplay -f h264 -i tcp://0.0.0.0:5050?listen
```

Depois no app, coloque o IP do computador e a porta `5050`, e toque em "Iniciar".
Se a tela do celular aparecer no `ffplay`, a parte de captura/codificação está
100% funcional — falta só apontar para o protocolo real do aparelho.

## Licença

MIT — ver `LICENSE`.
