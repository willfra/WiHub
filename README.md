# WiHub

**WiHub** é uma tela inicial e central de entretenimento para **Android TV**, desenvolvida para entregar navegação rápida, visual limpo e reprodução fluida até em Smart TVs com 1 GB de RAM.

## O que o WiHub oferece
- **Tela inicial elegante:** papéis de parede dinâmicos (Dia/Noite ou foto própria enviada pelo celular), relógio, clima em tempo real, *Continuar assistindo*, *Acesso rápido* (TV ao vivo, entradas HDMI/USB e dispositivos conectados) e seus aplicativos favoritos reorganizáveis no controle.
- **Filmes, Séries e Próximas Estreias:** catálogo organizado com tradução em português, trailers automáticos ao navegar pelos pôsteres, prateleira dedicada **Em breve** com contagem regressiva, avisos de títulos **Nos cinemas** e destaque automático quando um título salvo na sua lista finalmente estreia.
- **TV ao Vivo integrada:** suporte a listas IPTV (M3U/M3U8) e guia de programação (EPG), com troca rápida de canais no controle remoto.
- **Minha área e Busca Global:** histórico de reprodução, *Favoritos*, *Assistir depois* e busca por texto ou voz em filmes, séries, canais ao vivo e aplicativos.
- **Configuração fácil pelo celular:** escaneie o QR Code na TV para configurar clima, papéis de parede, listas de canais e fontes de catálogo direto do navegador do celular, sem precisar digitar no controle remoto.

---

## Como instalar na sua TV

### 1. Baixe o aplicativo (APK)
Acesse a página de **[Releases](../../releases)** deste repositório e baixe o arquivo `.apk` mais recente (ex.: `WiHub-v1.16.0-release.apk`).

---

### 2. Escolha como instalar na TV

#### Opção A — Direto na TV com pen drive (mais simples)
1. Copie o arquivo `.apk` baixado para um pen drive e conecte-o na porta USB da TV.
2. Na TV, abra um gerenciador de arquivos (como *FX File Explorer* ou *File Commander*).
3. Selecione o arquivo `.apk` do **WiHub** e confirme a instalação.
4. Se o sistema solicitar, habilite **Permitir desta fonte** (instalação de apps desconhecidos) e conclua.

#### Opção B — Pelo celular na mesma rede Wi-Fi
1. Instale um app de envio de arquivos na TV e no celular (como *Send Files to TV*).
2. Envie o `.apk` do celular para a TV.
3. Abra o arquivo recebido na TV e clique em **Instalar**.

#### Opção C — Via computador (ADB na rede local)
Se a **Depuração USB / Depuração de rede** estiver ativada nas *Opções do desenvolvedor* da TV:
```powershell
adb connect <IP_DA_TV>:5555
adb -s <IP_DA_TV>:5555 install -r WiHub-v1.16.0-release.apk
```
Para abrir o WiHub imediatamente:
```powershell
adb -s <IP_DA_TV>:5555 shell am start -n com.wihub.tv/.MainActivity
```

---

### 3. Configuração inicial (pelo celular)
1. Abra o **WiHub** na TV.
2. Acesse **Ajustes → Configurar pelo celular (QR Code)**.
3. Aponte a câmera do celular para o QR Code na tela (conectado no mesmo Wi-Fi) e digite o PIN de 6 dígitos exibido na TV.
4. Pelo painel no celular, configure sua cidade para o clima, escolha o papel de parede e adicione suas listas M3U/EPG ou fontes de catálogo.

### 4. (Opcional) Definir o WiHub como tela inicial padrão
Caso queira que o WiHub abra automaticamente ao pressionar o botão **Home** do controle remoto (requer ADB):
```powershell
adb -s <IP_DA_TV>:5555 shell cmd package set-home-activity --user 0 com.wihub.tv/.MainActivity
```

---

## Requisitos
- Smart TV ou TV Box com **Android TV 8.0 (API 26) ou superior**.
- Conexão com a internet para clima, catálogos, trailers e canais ao vivo.
