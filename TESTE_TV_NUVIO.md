# Teste experimental — Nuvio V1.3

## V1.9 (1375) — legendas online, da TV/pendrive e do celular

- Botão: abrir qualquer vídeo (inclusive um sem legendas e um arquivo aberto por outro app). O botão de legenda deve aparecer sempre e não ficar girando para sempre.
- Painel: no topo "Buscar legendas na internet", "Da memória da TV / pendrive", "Enviar do celular (QR)". Num vídeo sem legendas aparece a mensagem e o foco começa em Buscar; com legendas o foco vai na faixa marcada. Com "só idiomas preferidos" ligado e nenhuma legenda nesses idiomas, devem aparecer todas com o aviso.
- Busca: Buscar → conferir o progresso de cada fonte, os idiomas preferidos primeiro, "Mostrar todos os idiomas", selos (✓, Surdos, IA), downloads e a linha "Legendas fornecidas por OpenSubtitles.com". Escolher uma legenda: deve baixar, aplicar e voltar marcada "Aplicada". Voltar fecha a busca e volta ao painel.
- Editar a busca: num arquivo sem dados (ex.: aberto pelo gerenciador de arquivos), "Editar a busca" → mudar título/ano/temporada/episódio → Buscar.
- OpenSubtitles.com: sem chave aparece a dica "Configure o OpenSubtitles.com…"; ela abre o QR; configurar pelo celular (chave e, se quiser, login) e, ao fechar, a busca roda de novo com o OpenSubtitles.com. Testar também SubDL com chave (Configurações → Fontes de legendas online).
- Da TV / pendrive: deve pausar o vídeo, pedir permissão de arquivos na primeira vez (aceitar e também testar negar), listar sugestões com nome parecido com o vídeo e permitir navegar pelas pastas e pelo pendrive. Escolher um `.srt`: aplica e o vídeo continua.
- Do celular: "Enviar do celular (QR)" → enviar um `.srt` pelo celular → aplica.
- Várias legendas: baixar 2-3 resultados diferentes; todas ficam na lista e dá para alternar.
- Lembrar ao reabrir: escolher uma legenda baixada, sair e reabrir o mesmo filme/episódio. Deve voltar com a mesma legenda (testar no ExoPlayer e no MPV, e com uma legenda .ass). Escolher "Desligado" ou uma faixa embutida e reabrir: não deve forçar a baixada.
- Não verificado antes da build: compilação, foco entre janelas (busca → editar/QR), restauração no MPV com .ass.

## V1.8.1 (1373) — áudio de outra fonte

- Abrir o vídeo (ex.: 4K em inglês) → Áudio → "Áudio de outra fonte" → "Escolher a fonte do áudio…" → escolher a versão dublada no painel Fontes.
- Conferir: a dublagem entra sozinha marcada "Outra fonte"; aviso de duração; sincronia com a boca; avançar/voltar mantém a sincronia; botões de sincronia aplicam após uma pausa curta; "Remover o áudio externo" volta ao áudio original.
- No painel Fontes, "Só o áudio: Ligado/Desligado" alterna entre trocar a fonte inteira e pegar só o áudio.
- Testado 01/12 com Percy Jackson S02E02 (4K + 1080p DUAL): sem problemas.

## V1.7.2 (1371) — grave por harmônicos

- Mixer: "Grave por harmônicos" (Desligado → Suave → Médio → Forte). Igual ao trecho 5 do A/B: sub Desligado, reforço Desligado, harmônicos Forte.

## V1.7 (1369) — subwoofer e sem limitador

- Mixer: "Graves para o subwoofer" (Desligado → 80 → 100 → 120 Hz) e "Reforço de sub-grave" (Desligado → +3 → +6 → +9 dB). Testar Whalefall 73:15-73:50 com Desligado/Desligado e depois 100 Hz + 6 dB; comparar o sonar.
- Conferir que vozes e música continuam normais nas caixas (só o grave abaixo do corte vai para o sub).
- "Preservar dinâmica" não existe mais; caixas reforçadas não são mais limitadas (picos muito altos podem distorcer).

## V1.6.3 (1368) — upmix sem aceleração

- Mesmo teste da 1367: vozes no tom normal, sincronia mantida, inclusive após avançar/voltar.

## V1.6.2 (1367) — velocidade e sincronia do upmix

- Atraso de áudio em 0, upmix ligado em "As Bem Armadas": vozes com o tom normal (sem aceleração) e sincronizadas com a boca. Testar também um seek (avançar/voltar) e conferir que a sincronia se mantém.
- Conferir um filme 5.1 (E-AC-3/AC-3) com o mixer: deve continuar exatamente como antes.

## V1.6.1 (1366) — sincronia do upmix

- Voltar o atraso de áudio para 0 e repetir o upmix em "As Bem Armadas": a voz deve ficar sincronizada (no máximo um ajuste fino de algumas dezenas de ms).

## V1.6 (1365) — tom de teste, upmix e preservar dinâmica

- Tom de teste: com um preset diferente de Original e o filme rodando, abrir Áudio → Mixer 5.1 e apertar o botão de onda de cada caixa. Deve soar um chiado só naquela caixa; apertar de novo (ou outra caixa) troca/desliga. Para sozinho em 30 s e ao fechar o mixer.
- Upmix: ligar "Expandir estéreo para 5.1" e abrir algo com áudio estéreo (2.0). Pode recarregar uma vez. Conferir voz na central, ambiência nas traseiras e grave no subwoofer; o mixer deve agir nesse conteúdo. Conferir se a voz continua sincronizada com a boca.
- Preservar dinâmica: ligar com Diálogo (C +4). Tudo deve ficar ~4 dB mais baixo, com a voz igualmente destacada; subir 2–3 pontos na soundbar. Numa explosão, o reforço não deve "afundar".

## V1.5 (1364) — mixer 5.1

- Áudio → "Mixer 5.1": alternar predefinições (Original → Diálogo → Noite → Cinema) e ouvir a diferença. O valor da central da V1.4 deve aparecer já aplicado.
- Mexer em uma caixa de cada vez (ex.: Traseira esquerda -12 dB) e confirmar que só aquela caixa muda. Bom teste para conferir se cada canal chega na caixa certa.
- Subwoofer (LFE) em +6 dB numa cena com graves: sem distorção.
- Configurações → Áudio: a predefinição e as seis caixas devem mostrar os mesmos valores do player.

## V1.4 (1363) — o que conferir

- Com o ganho em 0 dB, comparar o mesmo trecho com o passthrough normal (outra mídia/sessão em 0 dB): o volume geral agora deve ficar praticamente igual. Antes a rota recodificada soava mais alta.
- Em +6 dB, numa cena de ação alta: a voz deve continuar mais presente, sem chiado/distorção na central. Em cenas calmas o ganho é o mesmo da V1.3.
- Mudar o ganho durante a reprodução: a transição deve ser suave (sem estalo).
- Rodar a Avaliação do dispositivo e aplicar as recomendações: o ganho da central não pode mudar.
- Sony: conferir se o Night mode ainda tem efeito na rota recodificada (anotar).

## Ganho durante a reprodução — atualização 1362

- Atualizar somente Nuvio Teste usando APK final assinado (mesma chave), sem desinstalar ou limpar dados. ARM64 somente se a instalação/sistema aceitar arm64-v8a; ARM32 também será entregue.
- ExoPlayer, preferir decodificadores nativos, downmix/tunneling desligados, velocidade 1x, saída digital adequada à cadeia 5.1. Conferir DRC OFF, NIGHT N.OFF, VOICE V.OFF e STANDARD no Sony para a comparação.
- Começar em 0 dB e abrir Áudio → Ganho do canal central. Testar 0→4, 4→6, 6→0 e 0→6, sem encerrar o app. Primeira ativação pode recarregar brevemente; seguintes devem preservar a reprodução e traseiras. Conferir valor também nas configurações gerais e ao reabrir.
- Repetir pausado e reproduzindo; selecionar faixa de áudio não padrão e legenda embutida, local e addon. Conferir posição, pausa, velocidade, atrasos e faixa após primeira ativação. Testar sequência rápida de cliques e limites 0/6 com controle remoto.
- Zero mantém a rota AC-3 nesta sessão sem amplificar a central; começar outra mídia em zero usa a configuração normal. Comparar o mesmo trecho e anotar fonte/codec/ganho e interrupção observada.
- Registrar separadamente: primeiro reload, mudanças positivas, retorno a zero, foco do controle, assinatura/atualização e preservação de dados. Não inferir funcionamento real a partir dos testes JVM/C++ ou do build.

Não há confirmação de funcionamento desta etapa na TV. O usuário aprovou áudio V1.2 e QR na versão anterior; esses caminhos foram preservados no código.

1. **Instalação separada:** manter a V1.2 aprovada instalada. Instalar o APK final assinado **Nuvio-Teste-V1.3-ARM32.apk** ou **ARM64.apk**, conforme a arquitetura aceita pelo Android da TV. Ele usa com.nuvio.tv.center.test e deve coexistir com a V1.2; não atualizar/desinstalar a principal. A variante tem configurações independentes: entrar na conta, configurar addons e conferir preferências nela. Não escolher os APKs principais ou unsigned do Actions.
2. **Nome e launcher:** conferir “Nuvio Teste” ao lado do aplicativo V1.2 já instalado. O tema padrão usa ícone/banner da release oficial 1.0.0; temas alternativos conservam os recursos intencionais anteriores. O launcher da TV pode demorar para atualizar seu cache.
3. **Central:** usar o mesmo trecho e configuração de saída 5.1 já aprovados. Conferir 0, +4 e +6 dB, traseiras discretas, faixa de áudio e persistência. Preferência V1.1 deve continuar em +4 dB ao migrar; não limpar dados para testar isso.
4. **Login:** entrar pelo QR na variante nova e verificar persistência ao reabrir. O teste de legendas não deve derrubar a sessão. A sessão Android local da V1.2 não é copiada para a variante.
5. **CX Explorer:** no celular, ativar o acesso de rede habitual; na TV abrir um MKV e escolher Nuvio Teste. Testar início, seek e áudio. Anotar se Nuvio Teste aparece e a mensagem exata em caso de falha. A URI entregue pode ser content/file/http/https; não presumir ftp. Não enviar URLs com credenciais em relatório público.
6. **Legenda local:** durante o filme, abrir Legendas → “Escolher arquivo de legenda”; selecionar SRT/VTT/ASS/SSA. Validar os acentos e, com libass/MPV, o estilo de ASS/SSA. Os exemplos entregues exibem linhas entre 1 e 12 segundos; buscar esse trecho. Cancelar o seletor e confirmar a legenda/faixa anteriores. Repetir com o filme pausado e em reprodução.
7. **Envio pelo celular:** Legendas → “Enviar legenda pelo celular”; ler o QR com o celular na mesma rede. Escolher e enviar a legenda no navegador. Esse é também o fallback automático quando nenhum seletor Android está disponível. Testar fechar com Voltar e reabrir: o QR anterior deixa de funcionar. O QR expira em 10 minutos. Não exige internet nem conta de legendas.
8. **Erros e estado:** usar arquivo inválido e maior que 8 MiB; o filme e a faixa atual devem continuar. Com “somente idiomas preferidos”, confirmar que a legenda local aparece. Selecionar local enquanto chegam addons; ela deve permanecer selecionada. Trocar local/embutida/addon/desativada preservando posição, pausa, velocidade, faixa de áudio, ganho e atraso de legenda. Trocar filme e reabrir o app: legenda local é uma seleção temporária, não deve reaparecer em outro título; selecionar novamente se necessário.

Busca direta online por nome de arquivo ainda não foi implementada: depende da configuração de API key do provedor. Busca pelos addons existentes continua disponível para títulos com metadados/ID e addons de legenda habilitados.

Para relatar: modelo da TV, APK/arquitetura, player ExoPlayer/libass/MPV usado, formato da legenda, etapa acima, resultado esperado/observado e mensagem exibida. Marcar separadamente o que funcionou no seletor e pelo celular.

Teste adicional de importação lenta: ao ler uma legenda de provedor remoto, selecionar outra faixa ou desativar legendas antes da leitura terminar. A importação anterior deve ser cancelada e não pode substituir a escolha mais recente.

**Identidade e assinatura:** o usuário autorizou a variante separada. Os APKs finais Nuvio Teste foram assinados com a mesma chave persistente; futuras versões dessa variante poderão atualizá-la sem desinstalar quando tiverem a mesma assinatura e versionCode maior. Isso não recupera a assinatura da V1.2 nem migra seus dados.
