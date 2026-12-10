# WiHub

**Launcher e hub de entretenimento para Android TV / Google TV**, desenvolvido em **Kotlin + Views/RecyclerView + Media3** e otimizado para rodar fluido mesmo em TVs com **1 GB de RAM**.

## Recursos (v1.16.0)
- **Tela inicial híbrida em 2 páginas (Fluent Acrylic):**
  - **Página 1 (Launcher):** Wallpaper WebP Dia/Noite (ou foto customizada enviada pelo celular), relógio + **Widget de Clima real** (Open-Meteo), **Continuar assistindo**, card inteligente **Assista agora / Já disponível / Na sua espera**, **Acesso rápido** (TV ao vivo, Entradas HDMI/USB e detecção automática de dispositivos) e **Seus apps** com reordenação no controle.
  - **Página 2 (Hub de Streaming):** Hero cinematográfico com trailer ambiente, barra lateral retrátil e fileiras de **Filmes populares**, **Séries em alta**, **Recém-adicionados**, **Lançamentos do ano**, **Em breve**, **Mais bem avaliados (IMDb)** e **Ao vivo agora**.
- **Ciclo de lançamento completo ("Em breve", "Nos cinemas" e avisos de estreia):**
  - Separação automática de títulos futuros das prateleiras assistíveis e do Hero principal, reunidos na prateleira dedicada **Em breve** (Home, Filmes e Séries) via IMDb `comingSoon` + datas ISO de Cinemeta/FenixFlix, com tradução PT-BR em background e trailers inline ao focar o pôster.
  - Tela de detalhes adaptada para títulos ainda não lançados com data exata e contagem regressiva, priorizando **Ver trailer** e **Lembrar na estreia** — liberando **Assistir (Pré-estreia)** automaticamente se algum add-on retornar stream HTTP.
  - Sinalização de filmes **Nos cinemas** (recém-lançados que só possuem fontes CAM/TS ou aguardam lançamento digital) e marcação de **episódios futuros** em séries em andamento.
  - Destaque automático **ESTREOU!** em **Minha área** e no card da Página 1 quando um título salvo em *Assistir depois* finalmente estreia.
- **Filmes, Séries, Trailers & Minha Área:**
  - Protocolo aberto de add-ons HTTP do Stremio (`manifest.json`, `catalog`, `meta`, `stream`), cache em disco com abertura instantânea, tradução PT-BR em segundo plano e seleção de fontes compatível com as capacidades reais de codec da TV.
  - **Trailers oficiais** inline nos pôsteres/Hero e em tela cheia (dublados PT-BR + fallback IMDb).
  - **Minha área** (`UserAreaActivity`) com histórico *Assistidos e onde parou*, *Favoritos* e *Assistir depois*.
  - **Busca Global** por texto e voz pesquisando simultaneamente em canais ao vivo, filmes/séries e apps instalados.
- **TV ao Vivo 100% embutida (`LiveGuideActivity` + `PlayerActivity`):**
  - Parser streaming de playlists **M3U/M3U8** (com `#EXTVLCOPT`/`#KODIPROP`) e guia **EPG XMLTV** em SQLite leve.
  - Player **Media3 / ExoPlayer** integrado com zapping no controle (`▲ / ▼`), troca de fonte/faixa/legenda e failover automático.
- **Painel Web local via QR Code sob demanda (`SetupServerActivity`):**
  - Servidor HTTP local protegido por PIN de 6 dígitos para configurar cidade do clima, wallpapers, playlists M3U/EPG e add-ons direto pelo celular na mesma rede Wi-Fi.

## Build & Testes (Docker — sem instalar JDK/Android SDK)
Usa a imagem `ghcr.io/cirruslabs/android-sdk:34` com o volume de cache Gradle (`cleanyourtv-gradle`):
```powershell
.\tools\docker-build.ps1
```

## Instalar na TV via ADB
```powershell
# Instalar para teste (mantém o launcher anterior):
.\tools\install.ps1 -TvHost 192.168.100.145:5555

# Instalar e definir o WiHub como tela inicial padrão (HOME):
.\tools\install.ps1 -TvHost 192.168.100.145:5555 -SetAsHome
```

## Licença
[MIT](LICENSE)
