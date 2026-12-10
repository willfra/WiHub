# Project: WiHub v1.16.0 — Diagnóstico e Correção da Regressão de Fontes de Reprodução

## 1. Diagnóstico Consolidado (Survey — R1)

O diagnóstico cruzado entre testes ao vivo na TCL Smart TV (`192.168.100.145:5555`, `mt5867`, ARMv7 32-bit, Android 11, `917,6 MiB` RAM), inspeção de código-fonte e artefatos R8 (`app-release.apk`) comprova que a falha pós-v1.16.0 (`versionCode = 30`) resulta de **regressões reais introduzidas na v1.16.0** agravadas por **instabilidade/limitações externas nos addons e mirrors**.

### R8 / ProGuard / Baseline Profile / ABI Splits: DESCARTADOS
- `configuration.txt`, `mapping.txt`, `usage.txt`, `resources.txt` e inspeção do `app-release.apk` confirmam preservação integral de `media3-*`, `okhttp3`, `PlayerActivity`, `MediaDetailActivity` e pacotes `data`/`iptv`/`catalog`. O app não usa Gson/Moshi/Room por reflection (usa `org.json` e `SQLiteOpenHelper`), e não há `.so`/ABI splits.

### Regressões Internas Comprovadas na v1.16.0
1. **Priorização de 4K incompatível com a TV `mt5867` ("erro de decode" e quebra de fontes que funcionavam)**:
   - `media_player.txt` (`dumpsys media.player`) prova que todos os decoders HW da TV (`OMX.MS.HEVC.Decoder`, `OMX.MS.AVC.Decoder`, `OMX.MS.VP9.Decoder`, `OMX.MS.AV1.Decoder`) têm limite máximo **`1920x1088`** (HEVC Level 4.1) e o SW (`c2.android.hevc.decoder`) tem limite `2048x2048` sem `Main10`. Zero suporte HW/SW a 4K, DTS ou TrueHD.
   - `ResolvedStream.prioritizeStreams` (`StremioModels.kt:135-182`) coloca fontes `4K`/`2160p` no topo automaticamente. Ao vivo em *"A Odisseia"* (`logcat_odisseia_after.txt`), o player tentou `FenixFlix 4K · Figgs` e `Farah 4K`, disparando `OMX.MS.HEVC.Decoder ERROR(0x90000001)` e `MediaCodecVideoRenderer ... NO_EXCEEDS_CAPABILITIES` (`3840x2160`, `hvc1.2.4.H153.90`, 10-bit PQ) antes de cair em `1080p` após ~27,3s (ou falhar completamente em títulos sem fallback viável).
   - O `ExoPlayer` é reutilizado sem recriação após erro de `MediaCodec`, e `DefaultTrackSelector` não limita resolução conforme capacidades do dispositivo/low-RAM.
2. **Cache HTTP em `/stream/*.json` + `readTimeout = 10s` + contenção do `Dispatcher` único (`NetworkModule.kt`, `StremioAddonClient.kt`) ("sumiço de fontes" e "Erro 404")**:
   - `NetworkModule.stremioClient` usa `.cache(httpCache)` (24 MiB) sem `CacheControl.FORCE_NETWORK` em `/stream/*.json`. O addon `FenixFlix` retorna `cache-control: private, max-age=3600`, fazendo o app servir tokens/redirects temporários expirados por até 1h (gerando HTTP 404/403) ou respostas vazias cacheadas.
   - `stremioClient` fixa `readTimeout(10s)` e `connectTimeout(7s)` num `sharedDispatcher(maxRequests=32, maxRequestsPerHost=8)` disputado com `CatalogCacheManager` (que dispara ~25 buscas + `metaSemaphore(6)` contra `fenixflix.fenixhub.online`) e `Coil`. Testes ao vivo mostraram `fenixflix.fenixhub.online` oscilando `>12s` (`curl: (28)`) e `Mico-Leão` ~`16s`. `awaitString()` engole qualquer exceção retornando `null` silenciosamente — fazendo fontes sumirem sem erro visível nem `Log.e`.
3. **`probePlayableStream()` via OkHttp separado do `DefaultHttpDataSource` (`PlayerActivity.kt`) + `detectMimeType` + falta de headers/DASH ("Erro 404" e "erro de decode/parsing")**:
   - `probePlayableStream` executa `GET` com `Range: bytes=0-511` via `probeClient` (OkHttp sem `CookieJar`), aborta em qualquer HTTP `>= 400` (exceto `416`) e entrega `probed.finalUrl` para `DefaultHttpDataSource` (`HttpURLConnection` separado, sem cookies). Em redirects com token single-use, sessão via cookie, Xtream `max_connections=1` ou servidores que rejeitam `Range: bytes=0-511`, consome o token ou falha com `404/403/400/405` sem fallback para `rawUrl`.
   - `detectMimeType` perde detecção HLS em respostas `416` (`head = ""`) e em manifestos com BOM UTF-8 (`Charsets.US_ASCII`), não barra respostas `200 OK` JSON/XML/texto não-mídia, e emite `MimeTypes.APPLICATION_MPD` sem `media3-exoplayer-dash` no APK (confirmado no `logcat`).
   - `StremioAddonClient.parseStreamsJson` ignora `behaviorHints.proxyHeaders.request` e `PlayerActivity.launchVod` não recebe `httpHeaders`; `M3uParser` ignora `#EXTVLCOPT`/`#KODIPROP`; `playChannelAt` em IPTV não infere HLS para URLs sem `.m3u8`; `failedServerKeys` bloqueia o servidor pela sessão inteira após uma única falha.
4. **Resolução de IDs/séries e limites IPTV**:
   - `MediaDetailActivity` espera `fetchMeta()` terminar antes de `resolveStreamsFor()` (se `fetchMeta()` falhar em série, consulta sem `:S:E`).
   - `PlayerActivity:1113` chama `fetchStreamsFromAddons` sem `preferredSourceManifestUrl` (e `StremioAddonClient.kt:237-254` restringe IDs não-`tt` a um único addon se `preferredSourceManifestUrl` estiver presente).
   - `StremioAddonClient.baseUrl` não trata query strings após `/manifest.json`.
   - `IptvRepository` aplica `LIMIT 400`/`600` sobre 768 canais brutos padrão e usa `httpCache` mesmo em refresh forçado.

### Falhas Externas Concomitantes (Comprovadas ao Vivo)
- `iracemaflix-addon.eu.cc`: retornando `{"metas":[]}` e timeout `>15-20s`.
- `Mico-Leão Dublado`: retorna apenas `infoHash` (torrents), filtrados por `isDirectHttp`.
- Mirrors específicos do `FenixFlix`: `Crown` (`rzolucx.com` sem DNS), `Black` (`od.lk` HTTP 403), `Koyeb` oscilando `>12s`.
- `Samsung TV Plus Brasil`: host `otteravision.com` sem resolução DNS (e com prioridade maior que backups ativos em `ChannelDeduplicator`).

---

## 2. Architecture & Code Layout
- `app/build.gradle.kts` — Dependências Media3, R8/minify, build config.
- `app/src/main/java/com/wihub/tv/network/NetworkModule.kt` — `OkHttpClient`s, pools, dispatchers, cache, timeouts.
- `app/src/main/java/com/wihub/tv/catalog/StremioAddonClient.kt` & `StremioModels.kt` — Busca/parse de streams, `proxyHeaders`, `baseUrl`, `prioritizeStreams`.
- `app/src/main/java/com/wihub/tv/player/PlayerActivity.kt` — Transporte HTTP, `probePlayableStream`, `detectMimeType`, seleção de codecs/resolução, recriação de `ExoPlayer`, failover.
- `app/src/main/java/com/wihub/tv/ui/MediaDetailActivity.kt` (e callers de `launchVod`) — Busca de streams, passagem de `httpHeaders` e `preferredSourceManifestUrl`.
- `app/src/main/java/com/wihub/tv/iptv/IptvRepository.kt`, `M3uParser.kt`, `ChannelDeduplicator.kt` — Limites SQL, cache no refresh, `#EXTVLCOPT`, prioridade de fontes vivas.
- `app/src/test/java/com/wihub/tv/...` — Testes unitários JVM (`testReleaseUnitTest`).

---

## 3. Feature Inventory (Escopo de Correção)
| # | Item | Descrição | Milestone / Ciclo | Source |
|---|------|-----------|-------------------|--------|
| F1 | Rede e Cache de Streams | Desabilitar cache HTTP em `/stream/*.json` e refresh forçado IPTV; aumentar `readTimeout`; isolar `Dispatcher` de streams/playback do prefetch de catálogo/Coil; registrar erros leves (`Log.w`). | Ciclo Único (2B) | Survey R1 |
| F2 | Transporte HTTP & Probe no Player | Evitar consumo de tokens/cookies em `probePlayableStream` (fallback para `rawUrl`, compatibilidade com `400/403/405/416`, `CookieJar`/unificação com `OkHttpDataSource` se disponível offline), corrigir `detectMimeType` (BOM UTF-8, payload não-mídia, DASH condicional ao cache offline), escopar `failedServerKeys`. | Ciclo Único (2B) | Survey R1 |
| F3 | Compatibilidade de Codec / 4K em TVs Low-RAM | Consultar capacidades reais de `MediaCodecList` (e `isLowRam`) para não priorizar 4K/perfis não suportados acima de 1080p/720p; recriar `ExoPlayer` após falha de `MediaCodec` antes do failover. | Ciclo Único (2B) | Survey R1 |
| F4 | Propagação de Headers & Resolução de Fontes/IPTV | Parsear `behaviorHints.proxyHeaders.request` e `#EXTVLCOPT`/`#KODIPROP` até o player; corrigir `baseUrl`, `preferredSourceManifestUrl` e busca paralela com `fetchMeta`; ampliar `LIMIT` em `IptvRepository`. | Ciclo Único (2B) | Survey R1 |
| F5 | Testes, Build Release & Validação na TV | Adicionar testes unitários, rodar `testReleaseUnitTest` + `assembleRelease` via `tools/docker-build.ps1`, instalar APK na TV (`192.168.100.145:5555`) e validar reprodução real via `adb logcat`. | Ciclo Único (2B) | Survey R1 |

---

## 4. Milestones
| # | Name | Scope | Dependencies | Status |
|---|------|-------|--------------|--------|
| 1 | Correção Integral da Regressão v1.16.0 & Validação na TV | F1 + F2 + F3 + F4 + F5 via ciclo 2B (Explorer -> Worker -> Reviewer -> Challenger -> Auditor -> Gate) | Survey concluído | IN_PROGRESS |

---

## 5. Interface Contracts
- `ResolvedStream`: deve carregar `httpHeaders: Map<String, String>` (oriundos de `behaviorHints.proxyHeaders.request`) de forma retrocompatível com testes existentes (`default = emptyMap()`).
- `ResolvedStream.prioritizeStreams`: assinatura existente deve permanecer compatível com `CatalogAndWatchTests`, adicionando parâmetro opcional ou helper específico para TVs sem suporte 4K / `isLowRam`.
- `PlayerActivity.launchVod`: manter parâmetros existentes compatíveis com todos os callers (`MainActivity`, `UserAreaActivity`, `MediaDetailActivity`), adicionando `httpHeaders: Map<String, String> = emptyMap()` (ou passando no `VodStreamEntry`).
