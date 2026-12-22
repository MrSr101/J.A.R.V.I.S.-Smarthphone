# Jarvis no telemóvel (Android)

App simples para falar com a **Jarvis do PC** a partir do telemóvel (mesma rede Wi-Fi).
Mostra o painel da Jarvis com o **microfone autorizado** e aceita o certificado da Jarvis
**só em endereços da rede de casa** (192.168.x.x, 10.x.x.x…).

## Instalar
1. No telemóvel, abra este link: **[Descarregar Jarvis.apk](https://github.com/MrSr101/j.a.r.v.i.s.-smarthphone/raw/main/Jarvis.apk)**
   (versão 1.5; instala-se por cima da anterior).
2. O Android pergunta se deixa instalar apps desta origem: **Definições › Permitir desta origem**.
3. Abrir a app **Jarvis** › **Permitir** o microfone.

## Ligar ao PC (uma vez)
1. No PC: abrir a Jarvis › **F1** › **TELEMÓVEL** › **ABRIR CONTROLO REMOTO (QR)**.
2. Na app: **Ler o código QR do PC**.
3. Pronto: das próximas vezes liga-se sozinha (mesmo depois de reiniciar o PC).

Se não ligar: na pasta da Jarvis, duplo clique em `telemovel_firewall.bat` (abre a porta 8001) e
confirme que a rede Wi-Fi do Windows está como **Privada**.

## Construir
O `Jarvis.apk` na raiz é sempre assinado com a mesma chave (para o Android aceitar a atualização por
cima). O GitHub Actions só verifica que o código compila.

## Também pelo PC
Com a Jarvis aberta, no Chrome do telemóvel: `IP-DO-PC:8000/app` descarrega a app.

## Fora de casa (dados móveis)
1. Instale o **Tailscale** no PC (tailscale.com/download) e no telemóvel (Play Store), com a mesma conta.
2. Abra a app da Jarvis uma vez em casa (ela aprende os dois endereços do PC).
3. Fora de casa, com o Tailscale ligado no telemóvel, a app usa sozinha o endereço do Tailscale.
