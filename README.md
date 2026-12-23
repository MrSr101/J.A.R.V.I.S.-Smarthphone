# Jarvis no telemóvel (Android)

App simples para falar com a **Jarvis do PC** a partir do telemóvel (mesma rede Wi-Fi).
Aceita o certificado da Jarvis **só em endereços da rede de casa** (192.168.x.x, 10.x.x.x…).

## O que faz (2.3)
- **A Jarvis fala no telemóvel** e pode interrompê-la, a falar por cima ou com um toque.
  Só uma voz a cala: teclas, cadeiras e sopros não, e a voz dela a sair do PC também não. Uma falha curta da rede não se ouve.
- **Funciona fora da app**: bolinha por cima das outras apps, notificação, e ouve com o ecrã desligado.
- **Acorda com "Hey Jarvis"**, ou só com "Jarvis" depois de *Ensinar-lhe a minha voz* (30 segundos).
- **Faz as coisas no telemóvel**: música no Spotify, calendário, abrir apps.
- **Não o ouve?** ⋮ › Voz e permissões › "Ela ouve-o?": uma barra que mexe quando fala e o motivo quando não ouve. Sobe o
  som dos telemóveis que entregam a voz muito baixa e troca de microfone sozinha se, ao tocar, não chegar som nenhum.
- **WhatsApp**: conta e lê as mensagens por ler no WhatsApp do PC. A app não pede acesso às notificações: com essa
  permissão, o Google Play Protect bloqueia apps instaladas pela internet (`src/completa` guarda essa variante).

A palavra é reconhecida no próprio telemóvel: no modo "só quando a chamo", o som só vai para o PC depois disso. As mensagens
só são lidas quando as pede; o texto passa pelo PC e pelo Gemini (Google) para a Jarvis o poder dizer.

## Instalar
1. No telemóvel, abra este link: **[Descarregar Jarvis.apk](https://github.com/MrSr101/j.a.r.v.i.s.-smarthphone/raw/main/Jarvis.apk)**
   (versão 2.3; instala-se por cima da anterior).
2. O Android pergunta se deixa instalar apps desta origem: **Definições › Permitir desta origem**.
3. Abrir a app **Jarvis** › **⋮** › **Voz e permissões** › seguir a lista.
   Se o Android disser *definição restrita*: Definições › Apps › Jarvis › ⋮ › **Permitir definições restritas**.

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

Precisa da Jarvis v15.9 ou mais nova no PC. Depois de reiniciar o telemóvel, abra a app uma vez.

## Créditos
Reconhecimento da palavra: modelos do [openWakeWord](https://github.com/dscripka/openWakeWord) de David Scripka
(código Apache 2.0; modelos `hey_jarvis`, `melspectrogram` e `embedding` CC BY-NC-SA 4.0, **só uso não comercial**).
