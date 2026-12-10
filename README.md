# WiHub

**WiHub** é uma tela inicial e central de entretenimento para **Android TV**, projetada para oferecer navegação fluida, visual cinematográfico e baixo consumo de memória — rodando suave mesmo em Smart TVs com 1 GB de RAM.

![Tela inicial do WiHub](docs/screenshots/01-home-launcher.png)

---

## Conheça o WiHub

### Tela inicial limpa e inteligente
- Papéis de parede dinâmicos (Dia/Noite ou foto própria enviada pelo celular), relógio e clima em tempo real.
- **Continuar assistindo** com progresso exato de onde você parou e card **Assista agora / Já disponível** conectado à sua lista pessoal.
- **Acesso rápido** para TV ao vivo, entradas HDMI/USB e dispositivos detectados na rede, ao lado de **Seus apps** reorganizáveis direto no controle remoto.

### Hub de Streaming, Filmes e Séries
Deslize para baixo na tela inicial para abrir o hub completo de filmes, séries, trailers automáticos ao focar os pôsteres e barra lateral retrátil:

![Hub de streaming e destaque principal](docs/screenshots/02-hub-hero.png)

### Próximas estreias ("Em breve") e avisos inteligentes
Títulos que ainda não lançaram ganham espaço próprio na prateleira **Em breve** (na Home, em Filmes e em Séries), com badges de contagem regressiva, tradução em português e trailers ao focar o pôster. Na tela de detalhes, você pode assistir ao trailer oficial ou salvar um lembrete — e assim que estrear (ou houver pré-estreia disponível), o WiHub destaca automaticamente para você.

![Prateleira Em breve e Mais bem avaliados](docs/screenshots/03-em-breve.png)

### Minha área pessoal
Acompanhe tudo em um só lugar: histórico de **Assistidos e onde parou**, seus **Favoritos**, a lista **Assistir depois** e a contagem de títulos **aguardando estreia**.

![Minha área com histórico, favoritos e lembretes de estreia](docs/screenshots/04-minha-area.png)

### TV ao vivo com Guia de Programação (EPG) e Player integrado
Assista a canais ao vivo com listas IPTV (M3U/M3U8), guia de programação com linha do tempo em tempo real, favoritos e player embutido com troca rápida de canal no controle remoto.

| Guia de TV ao vivo (EPG) | Player integrado ao vivo |
|---|---|
| ![Guia de TV ao vivo](docs/screenshots/05-tv-ao-vivo.png) | ![Player de TV ao vivo](docs/screenshots/06-player-ao-vivo.png) |

---

## Como instalar na sua TV

### 1. Baixe o APK
Acesse a página de **[Releases](../../releases)** e baixe o arquivo `.apk` mais recente (ex.: `WiHub-v1.16.0-release.apk`).

### 2. Instale na Android TV

#### Opção A — Usando um pen drive (mais simples)
1. Copie o arquivo `.apk` para um pen drive e conecte na porta USB da TV.
2. Abra um gerenciador de arquivos na TV (ex.: *FX File Explorer* ou *File Commander*).
3. Selecione o `.apk` do **WiHub** e toque em **Instalar**.
4. Se o Android TV solicitar, ative **Permitir desta fonte** (instalação de apps desconhecidos).

#### Opção B — Enviando pelo celular no mesmo Wi-Fi
1. Instale um app de envio de arquivos na TV e no celular (ex.: *Send Files to TV*).
2. Envie o `.apk` do celular para a TV.
3. Abra o arquivo recebido na TV e confirme a instalação.

#### Opção C — Via computador (ADB na rede local)
Com a **Depuração de rede / USB** ativada nas *Opções do desenvolvedor* da TV:
```powershell
adb connect <IP_DA_TV>:5555
adb -s <IP_DA_TV>:5555 install -r WiHub-v1.16.0-release.apk
```
Para abrir o WiHub em seguida:
```powershell
adb -s <IP_DA_TV>:5555 shell am start -n com.wihub.tv/.MainActivity
```

---

## Como configurar e usar

### Configuração rápida pelo celular (QR Code)
1. Abra o **WiHub** na TV e acesse **Ajustes → Configurar pelo celular (QR Code)**.
2. Aponte a câmera do celular para o QR Code na tela (no mesmo Wi-Fi) e digite o **PIN de 6 dígitos**.
3. Pelo navegador do celular, configure sua cidade do clima, papel de parede, listas de canais M3U/EPG e fontes de catálogo sem precisar digitar no controle.

### Dicas de navegação no controle remoto
- **Segurar OK** em qualquer filme, série ou canal abre o menu rápido (*Favoritar*, *Assistir depois / Lembrar na estreia* ou *Remover de Continuar assistindo*).
- **Segurar OK** em um app em *Seus apps* permite **reordenar** ou desinstalar.
- **Seta para a esquerda** na borda da página de streaming abre a barra lateral (*Buscar*, *Início*, *Filmes*, *Séries*, *TV ao vivo* e *Minha área*).

### (Opcional) Definir o WiHub como tela inicial padrão
Para que o botão **Home** do controle remoto abra o WiHub diretamente (via ADB):
```powershell
adb -s <IP_DA_TV>:5555 shell cmd package set-home-activity --user 0 com.wihub.tv/.MainActivity
```

---

## Requisitos
- Smart TV ou TV Box com **Android TV 8.0 (API 26) ou superior**.
- Conexão com a internet para clima, catálogos, trailers e canais ao vivo.

## Licença
Software proprietário — **Todos os direitos reservados**. O uso do APK oficial é permitido apenas para uso pessoal e não comercial. Consulte [LICENSE](LICENSE) para os termos completos.
