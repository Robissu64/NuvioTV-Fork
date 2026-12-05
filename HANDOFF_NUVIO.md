# Handoff Nuvio — 04/10/2026

## V2.0 (1377) — desempenho, 05/12/2026 (Claude Code)

- Medido na TV (TCL, 4 núcleos ARM32, 2,7 GB): navegação na tela inicial com 36% de frames travados (p90 150 ms), abertura 1,65 s, PSS 288 MB.
- Maior causa isolada: o app instalado por ADB não era pré-compilado (a TV só compila no ocioso). `nuvio_fast.sh` agora roda `cmd package compile -m speed-profile -f` após instalar. Só isso: 0,89 s de abertura e 18% de jank.
- R8 no tvTest (`-PnuvioTvTestR8=true`, padrão no `nuvio_fast.sh`; `--quick` desliga): dex 120 MB → 32 MB, PSS ~140 MB. Regras novas em `proguard-rules.pro` e `ffmpeg-decoder-downmix/consumer-rules.pro` (JNI do decoder). O mapping vai compactado ao lado do APK em Deliverables.
- Código: removida a varredura de diretórios de cache no início (~0,9 s de CPU), JankStats e logs de depuração só com `setprop log.tag.NuvioJank D` / `NuvioCache D`, chave de configuração de fontes e preferências de debrid memoizadas, caches TMDB limitados (LRU) e `onTrimMemory` (UI_HIDDEN só solta janelas de prefetch; scrapes/TMDB só sob pressão real), shadow copy do DataStore atômica e sem cópias repetidas, tela inicial sem recompor o corpo inteiro a cada tecla, cache de imagens com chave por tamanho, `recompositionHighlighter` sem custo quando desligado, scrub do player sem recompor o PlayerScreen inteiro, MPV atualiza faixas só quando algo mudou, laços pausados em segundo plano. Nada no caminho de áudio mudou.
- Build local: lint-vital fora do loop (~80 s), Gradle paralelo + cache. Incremental ~50–70 s sem R8; com R8 ~2–3 min a mais.
- Resultado na TV (1376, mesmas mudanças antes das correções da revisão): abertura 0,54 s, 15% de jank, p90 20 ms, PSS 147 MB.
- Testes unitários: 36 falhas já existentes antes da V2.0 (as mesmas 36 no commit 0606209); 5 arquivos de teste antigos não compilam (Trailer, BluetoothAudioRoute, SearchViewModelSuggestions, CatalogRepositoryMalformedEntry, StreamRepositoryPluginIsolation).

## V1.9 (1375) — legendas: busca online, arquivos da TV/pendrive e celular, 04/12/2026 (Claude Code)

- Inclui também a correção da V1.8.2 (1374, feita em outra sessão e ainda não commitada no `nuvio-test`): o `PlayerScreen` deriva só `isLive` do `playbackTimeline` (`derivedStateOf`) em vez de ler `.value` na composição, o que recompunha a tela inteira a cada tick de 500 ms.

- Versão tvTest 1375 / `0.9.0-center-v1.9-subtitles`. Não compilada nesta rodada (feita sem Gradle); a primeira build pode ter erros de compilação a corrigir.
- Botão de legenda: sempre aparece na barra do player (saiu o `hasSubtitleControl`). `isLoadingAddonSubtitles` volta a falso em todas as saídas de `fetchAddonSubtitles` (finally, cancelamento, nada a publicar). Se o filtro "só idiomas preferidos" esconderia todas as legendas de addon, mostra todas com um aviso.
- Painel de legendas (`SubtitleSelectionOverlay`): no topo "Buscar legendas na internet", "Da memória da TV / pendrive", "Enviar do celular (QR)" (e "Usar o seletor de arquivos do sistema" só se `SystemSubtitlePicker.hasRealDocumentPicker`), depois estilo e a lista. Sem faixas: mensagem amigável e foco em Buscar; com faixas: foco na faixa selecionada.
- Busca online (`SubtitleSearchPanel.kt`, em Dialog próprio): a consulta vem do controller (`buildSubtitleSearchQuery`: IMDb/TMDB do id, temporada/episódio, título/ano, hash OpenSubtitles calculado em até 6 s, nome do arquivo via `ReleaseNameParser`). Progresso por fonte, resultados com os idiomas preferidos primeiro e "Mostrar todos os idiomas", selos (✓ feita para este arquivo, Surdos, IA), downloads, crédito do OpenSubtitles.com quando há resultados dele, dica para configurar o OpenSubtitles.com (abre o setup por QR), "Editar a busca" (título, ano, temporada, episódio). Clicar baixa no escopo do controller, valida, importa e seleciona; erro aparece na própria linha. Voltar retorna ao painel.
- Controller: até 5 legendas baixadas e 5 importadas ao mesmo tempo (o mesmo resultado substitui a si mesmo). Downloads persistentes em `filesDir/subtitle_downloads/<sha1>/` com `index.json` (`DownloadedSubtitleStore`), últimas 20 mídias. A escolha por mídia/episódio é lembrada e restaurada ao reabrir (gancho no início de `tryAutoSelectPreferredSubtitleFromAvailableTracks`, espera STATE_READY no ExoPlayer ou a primeira varredura de faixas no MPV). Escolher faixa embutida ou desligar limpa a lembrança.
- Navegador de arquivos (agente STORAGE): `SubtitleFileBrowserOverlay` com `mediaNameHint` (nome do arquivo, ou título + SxxEyy); a escolha vai para `importLocalSubtitle` (idioma deduzido do nome, ex. `filme.pt-BR.srt`). O player pausa enquanto o navegador está aberto e retoma ao fechar (inclusive se o pedido de permissão pausar a activity).
- Arquivos novos: `PlayerRuntimeControllerSubtitleSearch.kt`, `PlayerRuntimeControllerSubtitleDownloads.kt`, `SubtitleSearchPanel.kt`, `strings_subtitle_panel.xml` (en e pt-BR). `PlayerViewModel.kt` passou a injetar `SubtitleSearchService` e `SubtitleSourceSettingsStore` no controller.
- Não verificado: compilação; foco do D-pad entre Dialogs aninhados (busca → editar / setup por QR); momento da restauração no MPV com ASS (recarga do libass); interação da preferência de legenda salva por série com a escolha por episódio; limites reais do OpenSubtitles.com (5/20 por dia) e do SubDL; strings só em inglês e pt-BR.

## V1.8.2 (1374) — PlayerScreen sem recomposição a cada tick, 02/12/2026 (Claude Code)

- Medido na TCL C835 durante reprodução 4K HDR (Nuvio Teste 1373): o app usava 35–115% de CPU, e o JankStats registrava travadas de 63–113 ms em pares na tela do player, com os controles escondidos. Threads: `ExoPlayer:Playback` ~18%, `ExoPlayer:SimpleDecoder` (FFmpeg → mixer → AC-3) ~17%, `ExoPlayer:Loader` ~12%.
- Causa das travadas: `startProgressUpdates()` publica o `playbackTimeline` a cada 500 ms, e o corpo do `PlayerScreen` lia `viewModel.playbackTimeline.collectAsState().value.isLive` em dois pontos (`PauseOverlay.showClock` e o `visible` do `SeekOverlayHost`). Ler `.value` na composição inscrevia a função inteira (todos os overlays) em cada tick: duas recomposições completas por segundo, só para um booleano.
- Correção: o fluxo é coletado uma vez no topo e só `isLive` é derivado (`derivedStateOf`); o escopo do `PlayerScreen` só invalida quando `isLive` muda. Os leitores de posição continuam nos composables pequenos (`SeekOverlayHost` etc.), como antes. Nenhuma mudança de comportamento esperada.
- Pendente de validação na TV: comparar o JankStats e o CPU do app durante a reprodução com os da 1373. A 1374 não foi entregue sozinha: a mesma correção entrou na V1.9 (1375) e segue na V2.0.
- Outros pontos levantados na mesma análise e ainda não alterados: a rota AC-3 continua até o fim da sessão mesmo com o mixer neutro (CPU do SimpleDecoder); diagnósticos "shadow" (SNAP_TRACE/SNAP_GATE/recordProgressSnapshot) rodam no tick de 500 ms; a fonte de áudio externa (V1.8) usa um caminho de rede sem cache VOD, e houve ao menos um rebuffer (`Passthrough resync manually armed for rebuffer/recovery`) na sessão medida; o JankStats monta e registra a string completa da rota a cada travada também no build de teste. A TCL só expõe modos de 60/50 Hz ao Android, então o AFR não tem 24 Hz para conteúdo 24p.

## V1.8 / V1.8.1 (1372 / 1373) — áudio de outra fonte, 01/12/2026 (Claude Code)

- Pedido do usuário: assistir o vídeo de uma fonte (ex.: 4K só em inglês) com o áudio de outra (ex.: 1080p dublado), sem baixar e remuxar por fora. Só ExoPlayer.
- Como funciona: `MergingMediaSource(vídeo, ExternalAudioMediaSource)`. A fonte externa passa por `FilteringMediaSource(TRACK_TYPE_AUDIO)` e por um período próprio que desloca a linha do tempo dela pelo ajuste de sincronia (amostra t toca em t + ajuste). O ajuste é lido no prepare/seek e fica fixo entre seeks; o controle aplica com um seek no lugar 700 ms após o último aperto. `seekToUs`/`selectTracks` devolvem a posição pedida (exigência do `MergingMediaPeriod`). Deslocar o áudio, e não o vídeo como o `AudioDelayMediaSource`, mantém honesta a posição bufferizada mesmo com vários segundos de ajuste (limite ±60 s).
- A fonte externa usa um caminho de rede próprio e simples (`createExternalAudioSource`: DefaultDataSource + OkHttp, sem sessão de chunks nem cache VOD), porque o estado por stream do `PlayerMediaSourceFactory` pertence ao vídeo. Log de rede `[PMSF-EXT]`.
- Faixas: o `MergingMediaPeriod` prefixa os ids dos grupos com o índice do filho; grupos `1:` são `TrackInfo.isExternal` ("Outra fonte" no menu). Na primeira vez escolhe a faixa externa num idioma que o vídeo não tem (arquivo DUAL inglês + português → português); depois respeita a escolha do usuário (`externalAudioSelected`). Limpa a preferência de áudio restaurada e o padrão lossless para não brigarem com a escolha.
- Todos os pontos que montam a fonte passam por `withExternalAudio` (início/reconstrução do player, recarga de legenda addon), então reconstruções da rota do mixer mantêm o áudio externo. Trocar a fonte do vídeo descarta o áudio externo. Erro de reprodução com áudio externo: descarta, avisa (toast) e volta ao áudio do vídeo.
- Checagem de duração (`ExternalAudioSync`): ≤1,5 s = mesma versão; razão ~25/23,976 (±0,002) = velocidade diferente (não corrige com ajuste); outro valor = diferença em segundos.
- Interface: Áudio → "Áudio de outra fonte" (escolher/trocar, sincronia −1/−0,1/+0,1/+1 s, remover, aviso de duração); painel Fontes com "Só o áudio: Ligado/Desligado". Links do TorBox são resolvidos antes de usar.
- Teste na TV (Percy Jackson S02E02, 4K + `WEB-DL.1080p.x264.DUAL.5.1.mkv`): pronto em ~3 s, faixas `[pt*, en]`, durações iguais (0,045 s de diferença), mixer/harmônicos aplicados na dublagem, sem erros. Usuário não achou problemas. 1373 força a faixa preferida na primeira vez (na 1372 bastava qualquer faixa externa).
- Pendente (fase 2): lembrar o par vídeo + áudio no "Continuar assistindo"; MPV.

## V1.7.1 / V1.7.2 (1370 / 1371) — rótulo do sub e grave por harmônicos, 01/12/2026 (Claude Code)

- 1370: rótulo do mixer encurtado para "Graves para o sub: %s" (o valor ficava cortado).
- 1371: "Grave por harmônicos" (Desligado/Suave/Médio/Forte = 0/+3/+6 dB) em `bass_manager.h`: banda 20-45 Hz → envelope (5 ms/120 ms) → Chebyshev T2/T3 (0,8·h2 + 0,4·h3, u limitado a ±1) → passa-altas 30 Hz e passa-faixa 45-120 Hz → somado ao LFE. Escolhido pelo usuário em teste A/B de trechos de Whalefall (trecho 5, só harmônicos Forte). O código nativo reproduz o protótipo com diferença máxima de 1,6e-5. Log `CENTER_TEST_V1_7: subwoofer redirect N Hz, sub-bass boost +N dB, harmonics level N`.
- Build local no PC (`build-local/nuvio_fast.sh`: build ARM32 → assinatura → instalação na TCL), ~1,5-5 min por rodada em vez dos ~26 min da CI.

## V1.7 (1369) — sem limitador, gerenciamento do subwoofer, 30/11/2026 (Claude Code)

- Pedido do usuário: remover "Preservar dinâmica" (removido do modelo, DataStore, mixer, Configurações e strings) e desligar o limitador de pico, aceitando possível distorção. `channel_gain.h` agora é ganho linear com rampa (subida limitada a 10 dB/s, descida no bloco), NaN/inf silenciados; piso volta a -12 dB. Log do mixer: `CENTER_TEST_V1_7: mixer ... no limiter`.
- Análise de Whalefall 73:15-73:50 (E-AC-3 5.1 640k, `C:\Filmes\Whalefall.mkv`): sonar em 20-40 Hz (picos 25-32 Hz); FL/FR/FC carregam esse grave com nível igual ou maior que o LFE (LFE toca +10 dB) e as caixas da soundbar não reproduzem 30 Hz.
- `bass_manager.h`: (1) desvio de graves 80/100/120 Hz: LR4 passa-altas nas 5 caixas e o mesmo LR4 passa-baixas somado ao LFE a -10 dB; (2) reforço de sub-grave 0/+3/+6/+9 dB: low-shelf 50 Hz no LFE + passa-altas 16 Hz enquanto ligado. Antes do mixer (o ganho do Subwoofer escala o grave desviado); pulado durante o tom de teste. Configuração por chamada de decode (JNI `bassCrossoverHz`, `subBoostDb`), ao vivo. Log `CENTER_TEST_V1_7: subwoofer redirect N Hz, sub-bass boost +N dB`.
- Medido offline na cena com o mesmo código: sonar no LFE +2,8 dB (desvio 100 Hz), +7,4 dB (100 Hz + 6), +9,8 dB (120 Hz + 9); 20-40 Hz das caixas cai ~30 dB. Pico do LFE ~-4 dBFS no app (dialnorm -27 aplicado).
- Configurações: `subwoofer_redirect_hz`, `sub_bass_boost_db`; mixer e Configurações → Áudio com "Graves para o subwoofer" e "Reforço de sub-grave".

## V1.6.3 (1368) — upmix sem aceleração, 27/11/2026 (Claude Code)

- Teste da 1367: sincronia corrigida (log `AC3 buffer with 2 syncframes counted as 2`, descontinuidades de buffer vazio ignoradas; Preservar dinâmica confirmado: C+5 → C 0, demais −5), mas áudio ainda acelerado e `UnexpectedDiscontinuityException` a cada ~2,3 s (+204 ms = deriva de 9%).
- Causa real: o transcode gravava a taxa de saída em `codec_context->sample_rate` para o Java ler. O FFmpeg carimba cada quadro decodificado com esse campo (o decoder MP3 só o restaura depois de alocar o quadro), então a fonte 44,1 kHz era rotulada 48 kHz e não era reamostrada. Correção: campo próprio `transcode_output_sample_rate`, devolvido por `ffmpegGetSampleRate`; o contexto do decoder não é mais alterado.

## V1.6.2 (1367) — upmix: velocidade e sincronia, 27/11/2026 (Claude Code)

- Teste da 1366: áudio acelerado/voz fina e ainda ~0,6 s de atraso. Log: `AC3 encoder 48000 Hz (source 44100 Hz)` seguido de `(source 48000 Hz)`. Os quadros que saem do grafo `surround` vêm sem `sample_rate`; o resampler usava `codec_context->sample_rate`, que o próprio código troca para a taxa do encoder, e passava a tratar 44,1 kHz como 48 kHz (~9% rápido). Na 1365 não aparecia porque as duas taxas eram 44,1 kHz. Correção: quadros do grafo recebem a taxa da fonte.
- Atraso: o `DecoderAudioRenderer` do Media3 1.8 entrega cada buffer do decoder ao sink como 1 unidade codificada (`handleBuffer(..., 1)`) e chama `handleDiscontinuity()` a cada buffer vazio (conferido com javap). Com upmix/MP3/AAC/DTS um buffer leva 0 ou 2 quadros AC-3: o sink contava áudio a menos e reancorava o relógio a cada buffer vazio (governor viu o relógio a 1,67x). Fontes E-AC-3/AC-3 5.1 nunca foram afetadas (1 pacote = 1 quadro).
- Correção: `Ac3TranscodeAudioSink` (envolve o sink só do FfmpegAudioRenderer) conta os syncframes AC-3 de cada buffer e ignora as descontinuidades de buffer vazio enquanto a entrada é AC-3; o primeiro quadro AC-3 após início/seek leva o timestamp da primeira entrada (`FfmpegAudioDecoder`). Logs: `FfmpegAc3Sink: CENTER_TEST_V1_6: ...`.

## V1.6.1 (1366) — AC-3 sempre a 48 kHz, 27/11/2026 (Claude Code)

- Teste na TV: tom de teste e upmix funcionaram, mas o upmix num filme estéreo MP3 44,1 kHz ("As Bem Armadas") saiu ~800 ms atrasado (usuário compensou com -0,800 s). `dumpsys media.audio_flinger` mostrou AC-3 **44100 Hz** na saída DIRECT|COMPRESS_OFFLOAD da TCL; as fontes 5.1 a 48 kHz sempre ficaram sincronizadas. O filtro surround soma só ~50 ms.
- Correção: `ac3TargetSampleRate` agora devolve sempre 48000 (32/44,1/88,2 kHz são reamostrados antes do encoder). Log novo: `CENTER_TEST_V1_6: AC3 encoder 48000 Hz (source N Hz)`.

## V1.6 (1365) — tom de teste, upmix estéreo, preservar dinâmica, 27/11/2026 (Claude Code)

- Tom de teste por caixa: ruído rosa (~-30 dBFS RMS, fade-in de 20 ms) substitui o áudio do filme numa caixa só, com o ganho do mixer aplicado por cima. Botão em cada linha do mixer; para sozinho em 30 s, ao sair do mixer ou ao fechar o painel. Precisa da rota AC-3 ativa e do vídeo rodando. Gerador em `test_tone.h`; logs `CENTER_TEST_V1_6: test tone on <canal>` / `off` e `CENTER_GAIN_TEST: tone ...`.
- Upmix estéreo → 5.1: filtro `surround` do FFmpeg (libavfilter agora entra na build com `abuffer,abuffersink,aresample,surround`), `win_size=2048` (~21 ms de atraso algorítmico a 48 kHz). Interruptor próprio "Expandir estéreo para 5.1"; faixas estéreo passam a ir para a rota AC-3 e o mixer vale nelas. Alternar o upmix com faixa estéreo tocando reconstrói o player (mesmo mecanismo da primeira ativação). Se o filtro falhar, cai para estéreo nas frontais. Log `CENTER_TEST_V1_6: stereo upmix to 5.1 active`.
- Preservar dinâmica: em vez de subir caixas, desloca a mixagem inteira para baixo pelo maior reforço (`SpeakerMix.outputGains`). Equilíbrio idêntico, limitador nunca atua, volume geral cai N dB. Piso nativo de ganho foi para -24 dB (`kMinDb`); a interface continua em -12..+6.
- Resampler: comparador de formato de entrada agora usa `configured_input_sample_format` (os quadros do upmix são float planar seja qual for o formato do decodificador).
- Mixer no MPV adiado: a biblioteca mpv-android-lib 0.1.12 não tem codificador AC-3 (conferido nas .so); exigiria recompilar o MPV.
- Testes: C++ (inclui tom de teste e piso -24) com MSVC e 87 testes JVM passaram localmente.

## V1.5 (1364) — mixer 5.1, 27/11/2026 (Claude Code)

- Ganho por caixa (FL, FR, C, LFE, SL, SR), de -12 a +6 dB cada, na mesma rota FFmpeg → AC-3 5.1. Ordem dos canais compartilhada entre `SpeakerMix.toArray()`, `FfmpegAudioDecoder.setChannelGainsDb` e `channel_gain.h` (JNI recebe `int[6]`).
- `channel_gain.h` (antigo `center_gain.h`): rampa e limitador de segurança por canal; atenuação é linear pura. Log a cada mudança: `CENTER_TEST_V1_5: mixer FL.. FR.. C.. LFE.. SL.. SR.. dB`; limitador: `CENTER_TEST_V1_5: <canal> safety limiter engaged`.
- Predefinições: Original (tudo 0), Diálogo (C +4), Noite (FL/FR -3, C +3, LFE -8, SL/SR -4), Cinema (C +2, LFE +3, SL/SR +2). Qualquer canal diferente de 0 ativa a rota AC-3 (primeira ativação recarrega; depois é ao vivo).
- Persistência: a central mantém a chave `center_channel_gain_db` (migração automática da V1.4); novas chaves `speaker_mix_*_db`. `force_optical_passthrough` espelha "mixer ativo".
- Player: Áudio → "Mixer 5.1 · <predefinição>" abre o painel com a predefinição e as seis caixas. Configurações: predefinição + seis controles.
- Testes: C++ (mixer, inclusive atenuação e transições -12..+6) e 81 testes JVM passaram localmente.

## V1.4 (1363) — correções de áudio, 26/11/2026 (Claude Code)

- Dialnorm: decodificador AC-3/E-AC-3 agora usa `target_level=-31` na rota de recodificação. Antes o FFmpeg ignorava o dialnorm da fonte e o encoder gravava -31, deixando a rota recodificada 4–7 dB mais alta que o passthrough (atrapalhava a comparação ligado/desligado e consumia margem). Log: `CENTER_TEST_V1_4: AC3/EAC3 dialnorm applied`.
- Ganho da central (`center_gain.h`): mudança de ganho em rampa (sem estalo) e limitador de segurança sem latência que só devolve o reforço adicionado quando a central passaria de -0,5 dBFS. Abaixo disso o ganho é linear como na V1.2; nunca atenua o sinal original nem outros canais. Logs: `CENTER_TEST_V1_4: FC +N dB, ramped gain, safety limiter` e `FC safety limiter engaged`.
- Avaliação do dispositivo não recomenda nem aplica mais desligar o AC-3 forçado (zerava o ganho em HDMI); o "desfazer" restaura o ganho exato.
- Configurações: ganho da central oculto quando o player é só MPV (não tem efeito lá).
- `tests/center_gain_test.cpp` reescrito (11 cenários); passou localmente com MSVC /W4 /WX. Build Android e teste na TV pendentes.
- Nuvio Teste: versionCode 1363, versionName 0.9.0-center-v1.4-safe-gain. Assinar com `tools/sign_nuvio_test.py` e a chave existente.

## Estado atual para retomar no Codex ou ChatGPT Work

### Atualização prioritária — 07/10/2026, APKs assinados entregues (1362)

- Base conferida localmente e no remoto: 5784c37210aac5deb96021ae1fdfeda4e35ec1ea, branch nuvio-test. CONTINUIDADE_nuviotv-teste-v13.md já existia não versionado e foi preservado.
- Relato novo do usuário: ganho da V1.3 funcionou após reiniciar o app. Código anterior atualizava o valor no renderer, mas não reconstruía a rota ao sair de 0 dB.
- Implementada política por sessão: primeira ativação do ganho reconstrói ExoPlayer para priorizar FFmpeg/AC-3; ajustes seguintes, inclusive retorno a 0, mantêm a rota e alteram somente o ganho. A retenção termina ao iniciar outra URL. Zero não amplifica a central; nesta sessão continua a recodificação AC-3 para evitar novas interrupções.
- Reconstrução captura posição e estado pausado, usa o mecanismo existente de restauração de faixas e mantém legendas addon/locais, cache, velocidade e atrasos. Primeira ativação pode causar breve interrupção; validação real na TCL C835 ainda pendente.
- Menu de áudio contém Ganho do canal central, passos de 1 dB, preferência existente sincronizada com configurações. Controle disponível no ExoPlayer com decoder do app habilitado e sem Bluetooth; não implementado no MPV.
- fullTvTest: versionCode 1362, versionName 0.9.0-center-v1.3-live-gain. Identidades e versão principal preservadas; .github sem alterações; keystore existente reutilizada para assinatura, sem modificações.
- 76 testes JVM passaram: 6 novos da política, 46 existentes de legendas/servidor e 24 existentes de passthrough/recodificação. Comando reproduzível: tools/test_center_gain_and_subtitles.py --runtime C:/Users/Robson/Documents/Nuvio-Entregas-2026-10-04/jvm. Teste nativo ampliado para frames consecutivos 0/4/6/0/6 passou na CI.
- Build autorizado concluído: https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37708505776, código e141668fb6b27343cd09a9ce9d8be5e0f301b9c6, Gradle BUILD SUCCESSFUL em 20m27s. FFmpeg ARM32/ARM64, fullDebug, fullTvTest, staging e upload passaram; .github permanece árvore 553e4971b321a530396a538ee7390cb4ba49c2bd.
- APKs finais em C:/Users/Robson/Documents/NuvioTV-Fork/Deliverables/Nuvio-Teste-1362: Nuvio-Teste-V1.3-1362-ARM64.apk e Nuvio-Teste-V1.3-1362-ARM32.apk. Assinados por tools/sign_nuvio_test.py com chave existente, sem executar init. Identidade com.nuvio.tv.center.test, nome Nuvio Teste, versionCode 1362 e versionName 0.9.0-center-v1.3-live-gain verificados com aapt; assinaturas v2/v3 e alinhamento verificados; marcador FFmpeg modificado, controle de ganho, legendas/upload, login e abertura externa encontrados no APK.
- Certificado compatível com entrega 1361: 4953b9702476ac1820633877f44057ff6a3f81a0ce8b35453844a3f2c605e08c. Conteúdo dos três arquivos privados de assinatura permaneceu inalterado antes/depois da assinatura. SHA-256 ARM64: 612ee59929b090c3a0c0551a9e3cb582dbbcd810b965255474416516c2e98299; ARM32: bcaa61b054e20d9b4b8cb471eb0253cba91ffd8f4204571de8aacac09cf05ab6. Evidências públicas em NUVIO_TESTE_GANHO_APK_VALIDACAO.json e VALIDACAO.json na entrega.
- Usuário não sabe qual ABI está instalada na TCL C835. Ambos entregues; usar arquitetura aceita pelo Android, sem desinstalar se ARM64 for recusado. Nenhuma instalação na TV foi realizada; aplicação efetiva, duração da primeira interrupção, foco, restauração de faixas/legendas e preservação de dados na atualização ainda exigem teste real. Não afirmar que os testes automatizados comprovam esses comportamentos na TV.
- Restrição preservada: não instalar/desinstalar/limpar dados da V1.2. Atualizar somente Nuvio Teste com certificado persistente e versão maior.

### Entrega anterior — 1361 (histórico preservado)

- Variante **Nuvio Teste V1.3** concluída, pacote **com.nuvio.tv.center.test**, versão 1361 / 0.9.0-center-v1.3-local-subtitles. Coexiste com a V1.2; tem armazenamento, conta local, addons e preferências independentes. Nenhum comando de instalação/desinstalação/limpeza foi executado na TV.
- Principal continua com.nuvio.tv.center / Nuvio no código. Todas as fontes de player, áudio, login, abertura externa e legendas da V1.3 anterior preservadas. Ajuste da central 0–+6 dB e FFmpeg modificado mantidos; QR, SRT/VTT/ASS/SSA, seletor e envio pelo celular incluídos.
- Build final: https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37206601339, código **7a49feb13fa1baf192ab5530052879ea8eed3480**, BUILD SUCCESSFUL em 19m37s. Branch nuvio-test. Commits posteriores de relatório/documentação não mudam o código do APK.
- APKs finais assinados ARM32 e ARM64 em **C:/Users/Robson/Documents/Nuvio-Entregas-2026-10-04/Nuvio-Teste**. NUVIO_TESTE_APK_VALIDACAO.json registra todos os hashes, certificado e verificações.
- Keystore persistente fora do Git: **C:/Users/Robson/.nuvio-signing/nuvio-teste/nuvio-teste.p12**. Certificado **4953b9702476ac1820633877f44057ff6a3f81a0ce8b35453844a3f2c605e08c**, o mesmo nos dois APKs finais. Backup privado do diretório completo; não anexar chave/senha ao Work nem ao ZIP de código. Procedimento em ASSINATURA_NUVIO_TESTE.md e tools/sign_nuvio_test.py.
- .github intacta, árvore Git **553e4971b321a530396a538ee7390cb4ba49c2bd**. Workflow original reutilizado; geração de variante e staging configurados somente no Gradle do app.
- Próximo passo: teste real na TCL C835 conforme TESTE_TV_NUVIO.md, preservando a instalação aprovada. Busca online direta por filename segue pendente de API key própria; addons existentes preservados. Os registros abaixo são o histórico das etapas.


## Etapa 1: auditoria concluída

- Fork: https://github.com/Robissu64/NuvioTV-Fork, branch `nuvio-test`.
- Base local e remota verificada: `ee327e3ef694020554f91239ad4ce5d337233def`.
- Checkout inicialmente limpo; nenhum AGENTS.md encontrado no projeto.
- ZIP antigo e APK oficial não estavam em Downloads. Implementação pendente será recriada.
- Login QR e áudio aprovados na TV pelo usuário; não são validações feitas neste ambiente.
- Fallback público do login presente em app/build.gradle.kts; preservá-lo.
- applicationId `com.nuvio.tv.center`; versão base `1360 / 0.9.0-center-v1.2`.
- Decoder FFmpeg local obrigatório, central 0–6 dB, migração de preferência legada para +4 dB presentes.
- Abertura externa content/file/http/https e DefaultDataSource presentes. CX Explorer ainda exige teste na TV; não pressupor FTP direto.
- `.github/workflows/build-center-test.yml` deve permanecer byte a byte intacto.

## Trabalho em andamento

Restaurar nome e sete recursos oficiais de launcher; implementar importação SRT/VTT/ASS/SSA com limite, charset, cancelamento e alternativa para Android TV sem seletor. Investigar busca online existente e requisitos atuais de provedores. Atualizar este arquivo a cada etapa.

## Compilação

JDK, Android SDK e gh não encontrados no PATH. Verificando credencial Git existente e possibilidade de executar o workflow autorizado. Não substituir o decoder por AAR original para contornar o build.


## Etapa 2: nome, recursos e implementação local concluídos; validação Android em andamento

- Nome Nuvio no launcher e em todas as strings app_name, incluindo debug; applicationId preservado.
- Versão experimental: 1361 / 0.9.0-center-v1.3-local-subtitles.
- APK oficial 1.0.0 baixado da release; SHA-256 conferido: b682c455ce3766bce9af250c7a408fe2b1e5b8e207db299854bcce003b9db9b1.
- Sete PNGs extraídos com IDs da tabela resources.arsc. Proveniência e hashes em NUVIO_RECURSOS_OFICIAIS.json. Ícone e banner inspecionados visualmente. Atividades de tema alternativas preservadas; selecionar tema padrão para ver o recurso oficial.
- Importação OpenDocument, fallback GetContent e envio pelo celular na mesma rede com QR temporário (10 minutos). Servidor inicia somente com o painel aberto e para ao fechar/sair/trocar mídia. Upload exige token aleatório e valida tamanho/formato antes de aplicar.
- SRT/VTT/ASS/SSA: limite de 8 MiB durante leitura; detector de charset existente; cache UUID em UTF-8; idioma desconhecido (und), sem atribuir português indevidamente. Cache limitado e limpo ao finalizar o controller; resíduos antigos removidos após 24 horas na próxima sessão.
- Legenda local permanece visível com filtro de idiomas e chegada posterior de addons. Caminhos sidecar/ExoPlayer/libass/MPV existentes reutilizados; extensão ASS/SSA mantida no cache MPV. Não se persiste URL temporária da legenda local; é necessário selecionar novamente após reabrir.
- Seletor preserva pausa/reprodução anterior; cancelamento não troca legenda. Erro de importação não muda fonte de vídeo nem faixa ativa. Ganho, QR e identidade não foram modificados.
- 42 testes JVM passaram: 8 novos de formatos/tamanho/encoding/cancelamento, 2 novos de HTTP/token/upload e 32 existentes do detector de charset. Execução isolada usa Kotlin/JDK17 + JUnit e as fontes reais, sem Android SDK. Compilação Android ainda precisa confirmar integração da interface.
- Credencial do Git autenticada como Robissu64; autorizado enviar para nuvio-test e executar workflow existente. Não há JDK/SDK Android previamente configurados neste computador.
- Diff de .github vazio até esta etapa.

## Etapa 3: pesquisa online concluída; integração direta pendente de configuração

O SubtitleRepositoryImpl já consulta addons habilitados que anunciem subtitles, usando tipo/ID e opcionalmente vídeo hash, tamanho e filename. Há timeout de 20 segundos por addon e resultados progressivos. O controller calcula hash com OpenSubtitlesHasher, porém a busca exige contentId/contentType: arquivo externo sem metadados não tem caminho de busca por consulta livre. Não reutilizar URL externa como se fosse um ID IMDb.

OpenSubtitles.com é viável, mas sua documentação oficial requer API key de consumidor (criada em conta OpenSubtitles.com) e User-Agent de aplicação. Downloads têm cotas por IP/conta e podem exigir autenticação para ampliar o limite. Nenhuma chave própria foi fornecida; não se emprestou chave de terceiros e não se adicionou botão sem funcionalidade. A conta OpenSubtitles é independente do login Nuvio; não exige conta Supabase.

Fontes verificadas em 04/10/2026:
- https://opensubtitles.tawk.help/article/getting-started
- https://opensubtitles.tawk.help/article/about-the-api
- https://github.com/opensubtitles/vlsub-opensubtitles-com/blob/main/docs/languages.md (pt-br e pt-pt distintos; confirmar catálogo do endpoint da versão escolhida)
- https://developer.android.com/training/data-storage/shared/documents-files

Próxima implementação online: configuração de API key em armazenamento privado da instalação (sem logs/commits), autenticação opcional e quotas reportadas pelo serviço; busca editável por título/filename, parsing conservador de SxxExx e tags de release, PT-BR prioritário e seleção manual de resultados com fonte/release/idioma/hash. Usar ranges de início/fim para hash HTTP apenas quando o servidor realmente honrar Range; leitura seekable local quando viável. Validar e baixar pelo mesmo limite/pipeline local. Não baixar o filme inteiro para obter hash. Avaliar addons instalados para resolver metadados antes de duplicar a integração. Não há serviço online novo concluído nesta versão.

## Revisão final da implementação

- Commit inicial enviado: `7c9cf18053d8208b60dada783a5ddbd71c47ac68`.
- Build inicial: https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37201015451 (não usar seus APKs como entrega final; revisão adicional em andamento).
- Teste C++ de ganho da central e cross-compilação FFmpeg ARM32/ARM64 passaram nesse build.
- Revisão adicional elimina cópia duplicada do cache local no MPV, conserva ASS/SSA e atrasa o fechamento do QR para permitir resposta HTTP ao celular.
- 46 testes JVM passaram após acrescentar quatro casos de visibilidade: PT-BR vs PT-PT, idioma desconhecido local, filtro vazio, snapshots progressivos e deduplicação.
- APK anterior da correção QR recuperado do run 35792050378 para conferir a assinatura antes de recomendar atualização. Certificado SHA-256: `dbbaf04c198f64d3114a2581af29186c039361fd10a7a8c0bde7c24f7f15dfec`. A identidade Android sozinha não garante atualização: a assinatura nova também precisa corresponder. Não desinstalar o app aprovado para contornar incompatibilidade.
- Revisão de concorrência: selecionar outra faixa/desativar cancela importação local pendente; uma leitura antiga não pode aplicar depois da escolha mais recente nem apagar o indicador de uma nova importação. Roteiro de teste incluído em TESTE_TV_NUVIO.md.


## Etapa 4: compilação, inspeção dos APKs e entrega concluídas

- Build final bem-sucedido: https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37201800191.
- Código compilado: `948267790a85dcaf1530e55ee3a27c9c8f046b1a`; Gradle assembleFullDebug + decoder local, BUILD SUCCESSFUL em 9m59s.
- Commits de implementação enviados à nuvio-test:
  - 7c9cf18053d8208b60dada783a5ddbd71c47ac68 — nome, PNGs oficiais, importação local e alternativa por QR.
  - 82b629770be364a24cc50f1c93b8db04de3d0e25 — visibilidade, cache MPV e confirmação de upload.
  - 948267790a85dcaf1530e55ee3a27c9c8f046b1a — cancelamento de importação quando chega escolha mais recente e roteiro TV.
- APKs full/debug ARM32 (armeabi-v7a) e ARM64 (arm64-v8a), versão 1361 / 0.9.0-center-v1.3-local-subtitles, applicationId com.nuvio.tv.center.
- Nome Nuvio, sete recursos oficiais, marcador CENTER_TEST_V1_2 no libffmpegJNI.so e fallback público de login (backend e chave anon existentes, sem imprimir a chave) conferidos dentro dos APKs. SHA-256 dos APKs e certificados em NUVIO_APK_VALIDACAO.json.
- 46 testes JVM passaram na revisão final; teste C++ da central passou no workflow final. Não houve teste da nova etapa na TCL C835.
- `.github` permanece intacta: árvore Git da base e do final é 553e4971b321a530396a538ee7390cb4ba49c2bd; diff vazio. MainActivity, Manifest, PlayerMediaSourceFactory, PlayerSettingsDataStore e todo ffmpeg-decoder-downmix também sem mudanças contra a base.
- Fonte modificada, patch binário, metadados, logs, APKs e legendas de teste preservados localmente em C:/Users/Robson/Documents/Nuvio-Entregas-2026-10-04. ZIP do código contém somente arquivos modificados e material de continuação; reaplicar sobre a base indicada, não sobre o upstream oficial.

### Assinatura e preservação dos dados da TV

- Em resposta à pergunta, o usuário informou que não guardou keystore e pediu investigação sem alterar .github. Não autorizou desinstalação ou perda de dados.
- Nenhuma keystore/JKS encontrada no projeto, no histórico completo da branch (clone não raso), em ~/.android ou em Downloads. O artefato aprovado do run 35792050378 contém apenas os dois APKs. A API do fork listou somente artefatos APK desse workflow e nenhum cache.
- Certificado anterior: dbbaf04c198f64d3114a2581af29186c039361fd10a7a8c0bde7c24f7f15dfec, Android Debug, criado em 22/09/2026 22:46:30 UTC no build anterior.
- Certificado final: 3300a5119494072572487b9497cdfb8c37b8320a6d0fcdc368a99bbce5497d38.
- Assinatura compatível com o APK do build aprovado: false.
- A chave privada não está no certificado do APK. A configuração atual usa a keystore debug temporária do runner. Manter package/versionCode não resolve incompatibilidade de assinatura. Fonte oficial: https://developer.android.com/studio/publish/app-signing.
- Nenhum comando de instalação, desinstalação, limpeza de dados ou mudança de applicationId foi executado. Manter a V1.2 instalada até escolher uma alternativa.
- Opções a apresentar: testar os APKs finais em outro aparelho sem a instalação antiga; ou, com autorização explícita para excepcionar a identidade somente do pacote de testes, preparar um app separado para coexistir com a V1.2. Uma migração para nova assinatura só pode ocorrer após revisar exportação/backup viável e obter autorização expressa; não prometer recuperação completa de dados (Manifest atual tem allowBackup=false).
- Para futuras atualizações, guardar uma chave estável privadamente e assinar os APKs localmente após o Actions permite manter .github intacta. Isso não recupera a chave anterior nem autoriza uma migração agora.

### Arquivos e continuação

Novos: LocalSubtitleFiles.kt, SubtitleVisibility.kt, LocalSubtitleTransferServer.kt, LocalSubtitleTransferOverlay.kt, PlayerRuntimeControllerLocalSubtitles.kt; testes LocalSubtitleFilesTest.kt, SubtitleVisibilityTest.kt e LocalSubtitleTransferServerTest.kt; documentos HANDOFF_NUVIO.md, TESTE_TV_NUVIO.md, NUVIO_RECURSOS_OFICIAIS.json e NUVIO_APK_VALIDACAO.json.

Alterados: app/build.gradle.kts (somente nome e versão); domain/model/Subtitle.kt; PlayerRuntimeController.kt, Initialization, Lifecycle, Observers, PlaybackEvents, SubtitleTiming e TrackSelection; PlayerScreen.kt, PlayerUiState.kt e SubtitleSelectionOverlay.kt; sete PNGs e strings app_name das traduções/debug, com strings locais novas em EN/PT-BR. Relação exata em ENTREGA.json no ZIP.

Pendências: decisão segura para testar na TV devido à assinatura; validação real de CX Explorer e legendas; configuração própria para provedor online. Na integração futura, corrigir a verificação de Range do OpenSubtitlesHasher: ele atualmente aceita resposta 200 ao pedir o fim do vídeo e pode gerar hash errado quando o servidor ignora o range. Não tratar esse hash como correspondência certa. Também falta leitura seekable de URI local e caminho de consulta editável para arquivo sem ID.

## Etapa 5: variante separada autorizada — implementação e build em andamento

- O usuário autorizou Nuvio Teste ao lado da V1.2, com applicationId exclusivo e keystore persistente fora do Git. Não autorizou desinstalar ou apagar dados da instalação aprovada.
- Base local/remota novamente conferida: 38bb37755ae9938938b01a6cb76aa4c5d9d616b8, nuvio-test, checkout limpo.
- Novo buildType tvTest deriva de debug, mantém a flavor full, todas as fontes, plugins e dependências. Pacote com.nuvio.tv.center.test; rótulo de todas as atividades do launcher Nuvio Teste. Principal permanece com.nuvio.tv.center / Nuvio.
- assembleFullDebug continua disponível e gera o pacote principal; finalizador assembleFullTvTest copia APKs de teste, distintamente nomeados Nuvio-Teste-CI-*, para o diretório de artefatos existente. Nenhum arquivo de .github foi editado.
- APKs tvTest saem sem assinatura da CI: assinatura persistente será aplicada localmente. Não instalar os APKs unsigned do artefato; usar a entrega final assinada.
- FileProvider usa ${applicationId}.fileprovider e o código usa context.packageName. A identidade separada terá armazenamento/configurações independentes da V1.2.
- Nenhuma fonte de áudio, login, abertura externa ou legendas foi modificada nesta etapa. Compilação e inspeção dos APKs ainda pendentes.

## Etapa 6: chave persistente e procedimento de assinatura concluídos

- Commit da variante: 9482cbba3d25d90b0f24aa4727d9121528b05c9a; build em andamento: https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37203604875.
- Keystore criada em C:/Users/Robson/.nuvio-signing/nuvio-teste/nuvio-teste.p12, fora do Git. RSA 3072, alias nuvio-teste, validade de 30 anos; senha aleatória em arquivo privado, ACL somente Robson/SYSTEM. Nenhum segredo enviado ao GitHub.
- Certificado fixado: 4953b9702476ac1820633877f44057ff6a3f81a0ce8b35453844a3f2c605e08c. Reutilizar essa chave para todas as próximas entregas Nuvio Teste.
- tools/sign_nuvio_test.py cria/verifica a chave persistente, recusa outra identidade ou chave, alinha, assina e verifica APKs. ASSINATURA_NUVIO_TESTE.md descreve reprodução e backup privado. TESTE_TV_NUVIO.md atualizado para instalação ao lado da V1.2.
- Android Build Tools 36.0.0 obtidos do repositório oficial Google e checksum do catálogo conferido. JDK17 portátil da etapa anterior reutilizado. Arquivos de ferramentas/entrega fora do checkout.
- Teste C++ de ganho e FFmpeg ARM32/ARM64 passaram nesta execução; aguardando compilação Android. Launcher usa ComponentName(context.packageName, classe), portanto temas permanecem isolados entre os pacotes. Upload de legenda usa porta dinâmica, sem porta fixa compartilhada.
- Patches completo (base ee327e3) e incremental (base 38bb377) preparados e validados com git apply --cached --check em índices temporários, sem modificar o checkout. ZIP de continuação inspecionado: contém o assinador e não contém keystore, senha ou mudanças em .github. Será regenerado com a validação final dos APKs.

## Correção da compilação das duas variantes

- Run 37203604875 falhou por Java heap space nas tarefas compileFullDebugKotlin e compileFullTvTestKotlin. O log confirma que iniciaram juntas às 12:58:28 e 12:58:43 UTC, compartilhando o heap de 3072 MiB imposto pelo workflow.
- Finalizadores Gradle ordenam a tarefa final, mas não impedem que suas dependências comecem antes. Adicionada ordenação mustRunAfter(assembleFullDebug) para tarefas FullTvTest: agora a variante nova começa somente depois de concluir a principal. Solicitar assembleFullTvTest diretamente não agenda a principal.
- Nenhuma alteração nos argumentos de memória do workflow, em .github ou nas fontes de funcionalidades. Logs da falha preservados na pasta externa de entrega; nova execução necessária.
- Correção enviada em 4ff53722baa7ae2c1b67de6abd3b4faaf1b12f1c; execução de validação iniciada: https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37205458434. Aguardar conclusão antes de instalar/entregar APKs.
- Run 37205458434: memória resolvida; assembleFullDebug terminou às 13:34:20 UTC, compileFullTvTestKotlin iniciou às 13:35:49, assembleFullTvTest terminou às 13:40:49. Ambos compilaram/empacotaram sem OOM. Falhou somente stageNuvioTestApks: Gradle exigiu dependência explícita com createFullDebugApkListingFileRedirect, que lê o diretório compartilhado. Essa dependência foi adicionada à tarefa de cópia para garantir que o listing principal seja concluído antes de acrescentar os APKs de teste. Workflow sem alterações; mais uma execução necessária para upload.
- Correção do staging: 7a49feb13fa1baf192ab5530052879ea8eed3480; build https://github.com/Robissu64/NuvioTV-Fork/actions/runs/37206601339. Sequenciamento/staging corrigidos passaram em reprodução local isolada com Gradle 8.13, sem SDK Android e sem tocar o checkout do app. Aguardar artefatos finais dessa execução.

## Etapa 7: variante separada compilada, assinada e entregue

- Run final 37206601339: teste C++ da central, FFmpeg ARM32/ARM64, principal, fullTvTest, staging e upload concluídos. Artifact 11305048543 contém quatro APKs: dois principais debug e dois testes unsigned. A entrega usa somente os dois testes assinados localmente.
- Sequência confirmada no log: assembleFullDebug às 13:55:43 UTC, compileFullTvTestKotlin às 13:57:34, assembleFullTvTest às 14:04:11, stageNuvioTestApks às 14:04:12. Memória e dependência de staging resolvidas sem editar .github.
- zipalign verificado e assinaturas v2/v3 verificadas pelo apksigner para Android API 24 ou superior; fingerprint dos dois APKs corresponde à keystore persistente. O assinador reutilizou a chave existente e recusou pacote principal e diretório privado dentro de Git nas verificações de proteção.
- Inspeção dos seis APKs (quatro CI, dois assinados): package/version/name corretos, seis atividades do launcher com o mesmo rótulo, autoridades exclusivas incluindo FileProvider, filtros de vídeo externo, sete PNGs oficiais byte a byte, backend/fallback público do QR e classes de legenda/envio pelo celular presentes. Por arquitetura, libffmpegJNI.so é byte a byte igual entre principal, teste unsigned e teste assinado, com marcador CENTER_TEST_V1_2.
- 46 testes JVM da implementação anterior permanecem válidos para fontes não modificadas nesta etapa; não foram reexecutados sem mudança de lógica. Teste C++ passou no build final. Reprodução Gradle 8.13 isolada reproduziu o erro de staging sem a dependência e passou com ela; fontes/logs incluídos em validacao/ no ZIP. Não houve validação real da variante na TV.
- ZIP completo de código modificado, patches completo/incremental, hashes e manifestos preservados na pasta Nuvio-Teste. Aplicar patch completo sobre ee327e3ef694020554f91239ad4ce5d337233def ou incremental sobre 38bb37755ae9938938b01a6cb76aa4c5d9d616b8; nunca sobrescrever uma base desconhecida. Arquivos privados de assinatura excluídos da entrega compartilhável.

### APKs finais Nuvio Teste

- Nuvio-Teste-V1.3-ARM32.apk: armeabi-v7a, SHA-256 fce48349c503cfecea297821d12b0543b070f67f8746d8ebd901ef6d9e873a06.
- Nuvio-Teste-V1.3-ARM64.apk: arm64-v8a, SHA-256 5784d3ea2b833947448d67ebe191d471f1641e230ff0d1088c9a0e8ecf007734.
