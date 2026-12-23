# AUD01 Cinema Inteligente

## ML01 â€” InventÃ¡rio concluÃ­do

- Worktree `D:/APK/Worktrees/DanPlus_AUD01_CinemaInteligente_20261129`, branch `feat/danplus-aud01-cinema-inteligente-20261129`, inicialmente limpa. HEAD documental `ba20f60463eabb34727086ada027416c0e7952f1`; pai `2a50292d35f5c21e6b2600a55bd6816c83545d0b`, base 3.0.2/1651 do adendo.
- Perfil gerenciado `workspace-write` com raiz de projeto Ãºnica. Escritas restritas Ã  worktree, inclusive em relaÃ§Ã£o Ã s exceÃ§Ãµes temporÃ¡rias da plataforma. DireÃ§Ã£o Git e Ã­ndice ficam no repositÃ³rio compartilhado fora da raiz. Commits nÃ£o serÃ£o executados neste ambiente.
- Lidos integralmente o contrato AUD01, `CONTRIBUTING.md` e as instruÃ§Ãµes aplicÃ¡veis de `D:/APK/AGENTS.md`. A auditoria Nexus jÃ¡ registrada fornece os critÃ©rios de evidÃªncia de idioma e identidade. Nenhuma nova leitura de fontes privadas foi necessÃ¡ria.

| Base 1651 | ConfiguraÃ§Ã£o e reuso | VerificaÃ§Ã£o prevista |
| --- | --- | --- |
| `ProfileDataStoreFactory`, `PlayerSettingsDataStore` | ConfiguraÃ§Ã£o AUD01 no armazenamento local do perfil. Overlay sobre a escolha de fontes, mantendo independentes as chaves legadas. | Estado inicial, desligar e reativar, perfil Aâ†’Bâ†’A. |
| `PlaybackSettingsScreen`, `EssentialPlaybackSettingsContent`, `LastPlaybackDiagnostics`, `DisplayCapabilities` | Primeira opÃ§Ã£o nas apresentaÃ§Ãµes de ReproduÃ§Ã£o. Capacidades da tela/dispositivo e diagnÃ³stico jÃ¡ disponÃ­vel, com valores conservadores quando desconhecidos. | Primeiro foco e fluxo D-pad em Shield/Fire; capacidades desconhecidas. |
| `MetaDetailsScreen`, `DetailChildHost`, `NuvioNavHost`, `StreamScreenViewModel` | Assistir, retomar e episÃ³dios de detalhes convergem em `Screen.Stream`. `manualSelection` jÃ¡ existe e bloqueia seleÃ§Ã£o automÃ¡tica. Carregar a intenÃ§Ã£o Cinema Inteligente na saÃ­da comum que antecede o player. | Escolha fixa/temporÃ¡ria, cancelar, acesso manual, retomada e modo desativado. |
| `AutoPlaySelection`, `StreamAutoPlaySelector`, `DirectDebridStreamFilter`, `StreamQualityRank` | Reusar escopo e elegibilidade, aplicar evidÃªncia de idioma/identidade e requisitos antes do ranking. Rank legado pode aceitar Ãºnico candidato ou recuperar excluÃ­dos. Regex de idioma usa campos de arquivo, sem URL, nome do addon ou hash. | DUAL/PT-PT, idioma de legenda, URL/nome do addon, episÃ³dio errado, exclusÃµes, Ãºnico candidato, regex invÃ¡lido. |
| `StreamPrefetchCache`, `BingeGroupCacheDataStore`, `StreamLinkCacheDataStore`, `StreamRepositoryImpl` | Reusar coleta concorrente e cache de resultados quando reavaliÃ¡vel. Validar perfil, episÃ³dio, escopo e idioma antes de reaproveitar escolha/binge. | Resposta tardia, cache incompatÃ­vel, falha da fonte, acesso manual e cancelamento. |
| `PlayerRuntimeControllerStreams`, AutoSync e preferÃªncias de faixa | A continuaÃ§Ã£o interna pode selecionar ou trocar a fonte dentro do runtime. O contrato permite apenas o ponto de entrega anterior ao player. AutoSync continua sob o controle existente. | Exercitar continuidade que volte Ã  seleÃ§Ã£o de fontes e registrar a cobertura de continuidade interna e faixas durante o smoke. |

Testes existentes localizados incluem `StreamAutoPlaySelectorTest`, `StreamQualityRankTrashTest`, `DirectDebridStreamFilterTest`, `FilenameEpisodeMatcherTest`, `DirectAutoPlayWatchdogPolicyTest`, `PlaybackSettingsOrganizationTest` e `NextEpisodeSourceTest`. Nenhum teste ou build executado no ML01.

## ML02 â€” Configurador e persistÃªncia

- Adicionados `CinemaPreferences.kt`, `CinemaDevice.kt`, `CinemaSettingsStore.kt` e `CinemaSettingsRow.kt`. A configuraÃ§Ã£o comeÃ§a desligada e usa armazenamento local prÃ³prio por perfil. O dispositivo Ã© consultado localmente, com recepÃ§Ã£o/Ã¡udio e rede apresentados apenas conforme a plataforma os identifica. A capacidade declarada de resoluÃ§Ã£o Ã© limitada por um teto conservador quando desconhecida. REMUX exige autorizaÃ§Ã£o especÃ­fica.
- `PlaybackSettingsSections.kt` e `EssentialPlaybackSettingsContent.kt` mostram a opÃ§Ã£o primeiro e dÃ£o a ela o foco inicial. A ediÃ§Ã£o Ã© aplicada ao salvar. AlteraÃ§Ã£o de perfil descarta o rascunho da tela. Strings padrÃ£o e PT-BR adicionadas.
- Nenhum build ou teste executado neste lote. Foco e comportamento do diÃ¡logo pendem de teste fÃ­sico.

## ML03 â€” Escolha e ranking antes do player

- `StreamScreen`, `StreamScreenViewModel` e `CinemaLanguageDialog` apresentam Dublado/Legendado quando o perfil nÃ£o tem preferÃªncia fixa. A preferÃªncia fixa Ã© local e sÃ³ Ã© salva por escolha explÃ­cita. A tela que jÃ¡ recebe Assistir, Retomar e episÃ³dios centraliza a entrada.
- `CinemaSelection` aplica identidade, evidÃªncia de faixa por campos de arquivo, escopo e requisitos antes de usar o filtro/rank existentes. Metadados genÃ©ricos, URLs e nomes de addons nÃ£o comprovam idioma. O filtro de idioma nÃ£o aceita regex de usuÃ¡rio. O seletor legado segue usando seu regex e ranking atuais.
- `Screen`, `NuvioNavHost`, `PlayerViewModel` e `TrackPreferenceDataStore` passam uma preferÃªncia transitÃ³ria para a restauraÃ§Ã£o de faixas existente. O runtime e a decodificaÃ§Ã£o nÃ£o foram editados. O player externo requer seleÃ§Ã£o manual para esta escolha.
- PRECHECK do gate viu acesso negado em `ANDROID_HOME`. Nenhuma invocaÃ§Ã£o Gradle ou teste Android foi executada.

## ML04 â€” Continuidade, alternativas e acesso manual

- A escolha de idioma pode valer sÃ³ para a reproduÃ§Ã£o, para a sÃ©rie no perfil local ou como preferÃªncia fixa. O Binge Group e o nome do prÃ³ximo arquivo ordenam somente resultados jÃ¡ compatÃ­veis. Pressionamento prolongado continua abrindo a opÃ§Ã£o manual em Detalhes e em Continuar assistindo, com bypass de autoplay e Binge Group.
- O Cinema Inteligente reavalia todas as fontes recebidas dentro do orÃ§amento de busca existente. Usa a sessÃ£o de busca cujo cache inclui o perfil, a identidade do episÃ³dio e a configuraÃ§Ã£o vigente das fontes. Resultados de ranking e links legados nÃ£o sÃ£o considerados elegÃ­veis por si. A revisÃ£o de seleÃ§Ã£o do perfil invalida a intenÃ§Ã£o em curso.
- A alternativa de idioma usa apenas outro resultado elegÃ­vel e depende da polÃ­tica do perfil. A resoluÃ§Ã£o de uma fonte debrid que deixou de estar em cache pode tentar outra fonte elegÃ­vel no mesmo idioma. Os avisos distinguem falta de confirmaÃ§Ã£o, alternativa de fonte/idioma, resoluÃ§Ã£o selecionada e legenda externa vinculada ao arquivo.
- Arquivos principais: `CinemaSelection.kt`, `CinemaSettingsStore.kt`, `CinemaLanguageDialog.kt`, `StreamScreen.kt`, `StreamScreenViewModel.kt`, `MetaDetailsViewModel.kt` e `HomeViewModel.kt`.
- O handoff Cinema Inteligente mantÃ©m a lista de fontes na pilha de navegaÃ§Ã£o. A troca interna de episÃ³dios e o failover do runtime continuam sob o controle do player existente. O filtro AUD01 estÃ¡ nas entradas que passam pela tela de fontes. As faixas reais, o AutoSync e os avisos em hardware ainda precisam de verificaÃ§Ã£o.
- `git diff --check` passou na revisÃ£o intermediÃ¡ria. Nenhum build ou teste Android executado.

## ML05 â€” RevisÃ£o estÃ¡tica concluÃ­da. Gate Android em HOLD

- Adicionados `CinemaSelectionTest.kt` (10 testes JVM de seleÃ§Ã£o com fixtures sintÃ©ticas) e `CinemaSettingsStoreTest.kt` (1 teste instrumentado de isolamento, idempotÃªncia e reversÃ£o). As suÃ­tes Android/JUnit ainda nÃ£o foram executadas.
- PASS local no Java 17 em 14 verificaÃ§Ãµes sobre os 11 padrÃµes extraÃ­dos diretamente de `CinemaSelection.kt`. A verificaÃ§Ã£o cobriu acentos, PT-BR/PT-PT, rÃ³tulos separados de Ã¡udio e legenda, legenda forÃ§ada, episÃ³dio mÃºltiplo e resoluÃ§Ã£o que nÃ£o deve ser interpretada como episÃ³dio. O arquivo Java temporÃ¡rio foi removido.
- PASS na leitura XML e na correspondÃªncia das 40 chaves de texto com os recursos padrÃ£o e PT-BR. PASS em `git diff --check`, whitespace dos arquivos novos e conferÃªncia dos caminhos alterados. A revisÃ£o confirmou que nÃ£o hÃ¡ diffs em `PlayerRuntimeController*`, configuraÃ§Ã£o Gradle, credenciais, fontes, assinatura, versÃ£o, workflows ou OTA.
- HOLD do gate Android observado em leitura. O acesso ao caminho de `ANDROID_HOME` retornou `PermissionDenied`. A distribuiÃ§Ã£o Gradle 8.13 nÃ£o foi encontrada no cache padrÃ£o da conta gerenciada. A rede estÃ¡ restrita. Nenhuma tarefa Gradle foi iniciada.
- HOLD de homologaÃ§Ã£o fÃ­sica. Shield/Fire, controle remoto, AutoSync, faixas realmente selecionadas, continuidade interna, primeiro frame e taxa de acerto permanecem sem mediÃ§Ã£o. O filtro Cinema Inteligente cobre as entradas da tela de fontes. A transiÃ§Ã£o de episÃ³dio que o player executa internamente continua usando as regras legadas. A restauraÃ§Ã£o existente depende das faixas efetivamente declaradas no arquivo.
- HEAD permanece `ba20f60463eabb34727086ada027416c0e7952f1`. O patch e este registro estÃ£o na worktree. Nenhum stage ou commit foi feito porque o Ã­ndice e o ref ficam fora da raiz autorizada.

### PrÃ³ximo gate

Executar a partir desta worktree quando houver SDK, NDK, dependÃªncias e distribuiÃ§Ã£o Gradle 8.13 acessÃ­veis. Preparar o cache local antes do wrapper. O comando de assemble tambÃ©m requer a configuraÃ§Ã£o de assinatura jÃ¡ autorizada da base. Os comandos abaixo usam a versÃ£o da base e nÃ£o incluem instalaÃ§Ã£o ou publicaÃ§Ã£o.

```powershell
$aud01Flags = @(
    '--offline', '--no-daemon', '--console=plain',
    '--gradle-user-home', (Join-Path (Get-Location).Path '.gradle-aud01'),
    '-PdanplusUnifiedOta=true', '-ParcVersionName=3.0.2', '-ParcVersionCode=1651'
)

& .\gradlew.bat :app:testFullReleaseUnitTest @aud01Flags `
    --tests 'com.nuvio.tv.core.player.CinemaSelectionTest' `
    --tests 'com.nuvio.tv.core.player.StreamAutoPlaySelectorTest' `
    --tests 'com.nuvio.tv.core.player.StreamQualityRankTrashTest' `
    --tests 'com.nuvio.tv.core.player.FilenameEpisodeMatcherTest' `
    --tests 'com.nuvio.tv.ui.screens.stream.DirectAutoPlayWatchdogPolicyTest'
if ($LASTEXITCODE -ne 0) { throw 'Gate de testes AUD01 interrompido' }

& .\gradlew.bat :app:assembleFullRelease :app:assembleFullFireFireOta @aud01Flags
if ($LASTEXITCODE -ne 0) { throw 'Gate de compilaÃ§Ã£o AUD01 interrompido' }
```

PrÃ³ximo passo verificÃ¡vel apÃ³s o gate: smoke autorizado em Shield e Fire, incluindo teste instrumentado de persistÃªncia, fakes de fontes com atraso/falha e comparaÃ§Ã£o de tempo e correÃ§Ã£o de Ã¡udio, legenda e episÃ³dio. Sem esse resultado, AUD01 permanece em HOLD para homologaÃ§Ã£o.

## ML06 â€” CatÃ¡logo portÃ¡til preparado. Backup automÃ¡tico integral em HOLD

- PRECHECK 29/11/2026. SessÃ£o 13352 encerrada com `CODEX_EXIT=0` conforme confirmaÃ§Ã£o do proprietÃ¡rio. Worktree inicialmente limpa e Ãºnica raiz de projeto gravÃ¡vel em `workspace-write`. `HEAD` `951175d2b760af1794bc157159059ab3b90719b9`, patch anterior `be9829e71231c80edb056f5d5e070db7c0824b72`, base publicada 1651 `2a50292d35f5c21e6b2600a55bd6816c83545d0b`. Ãndice e refs no repositÃ³rio compartilhado externo. Regras do projeto e adendo lidos integralmente.
- O backup manual existente passa a catalogar intenÃ§Ã£o de qualidade, idioma e alternativa. A ativaÃ§Ã£o, o limite Full HD e a autorizaÃ§Ã£o REMUX ficam no aparelho. A preferÃªncia por sÃ©rie associa tÃ­tulos ao perfil e fica local atÃ© existir um caminho protegido com consentimento. O catÃ¡logo aplica uma lista explÃ­cita, inclusive para futuras chaves locais. O cÃ³digo de seleÃ§Ã£o e reproduÃ§Ã£o do AUD01 conserva o caminho existente.

| Cobertura auditada | SituaÃ§Ã£o na base 1651 |
| --- | --- |
| Perfis e avatares locais | `profile_settings.profiles_json` e `profile_local_avatars`. `BackupStores.collect` percorre slots locais. Para Drive, falta provar quais perfis pertencem Ã  autorizaÃ§Ã£o e capturar uma lista completa e consistente. |
| PreferÃªncias e dados de perfil | AparÃªncia, layout, player portÃ¡til, idioma/faixas, plugins, metadados, coleÃ§Ãµes, Scout e arquivo de gosto estÃ£o no catÃ¡logo. PreferÃªncias autoritativas Nuvio/ARC ou tracker precisam de coordenaÃ§Ã£o com os escritores existentes antes de uma restauraÃ§Ã£o automÃ¡tica. |
| Biblioteca, progresso, assistidos e exclusÃµes | `BackupHistory` inclui os seis stores, inclusive pendÃªncias com exclusÃµes. O caminho manual retira cursores, sanitiza links e pula histÃ³rico na restauraÃ§Ã£o autenticada. Lacuna de transferÃªncia integral e de confirmaÃ§Ã£o de integridade do conjunto. |
| Segredos e sessÃµes | `BackupPart.SECRETS` contÃ©m tanto configuraÃ§Ãµes que podem ser portÃ¡veis (como chaves de API, links de addons e configuraÃ§Ã£o de servidores) como sessÃµes/tokens de provedores (por exemplo Trakt, Simkl e Real Debrid). Separar por autorizaÃ§Ã£o e tipo de credencial antes de exportar para Drive. O catÃ¡logo atual lÃª stores protegidos por slot e pode omitir um valor inacessÃ­vel. `drive_grant`, `drive_journal_progress`, sessÃ£o Nuvio e material do Android Keystore ficam fora do catÃ¡logo. |
| Hardware, rede, cache e diagnÃ³stico | A parte `DEVICE` Ã© descartada por `backUp`. A auditoria ainda encontrou `automatic_quality_tier`, `quality_assessment_key` e escala de tela no store `device_ui_preferences_v2`, e `cache_size` em `torrent_settings`, todos classificados como `SETTINGS` no fluxo manual. TambÃ©m Ã© preciso aprovar o tratamento dos metadados de origem de `BackupHeader` (modelo/fabricante/SDK). A classificaÃ§Ã£o manual existente desses campos foi preservada. |

- **HOLD ML06 â€” autorizaÃ§Ã£o de escopo.** `DriveSyncRuntime.binding()` exige `serverProfileId` do perfil ativo. `DriveGrantVault` guarda a autorizaÃ§Ã£o no slot local e o namespace atual usa conta Google, proprietÃ¡rio efetivo Nuvio e perfil estÃ¡vel. A prova do broker vincula ator e proprietÃ¡rio efetivo, e a admissÃ£o atual tambÃ©m pode aceitar um ator delegado. A prova serve para renovar OAuth, sem atestar consentimento para coletar todos os perfis ou acesso aos dados globais da caixa. Estender a opÃ§Ã£o automÃ¡tica atual com esse grant faria a coleta de outros escopos. Falta um contrato verificÃ¡vel de consentimento integral separado, com identidade autorizada, conjunto de perfis e papel do aparelho, que possa ser reaproveitado na instalaÃ§Ã£o limpa.
- **HOLD ML06 â€” cobertura do exportador para o Drive.** O `BackupManager.backUp(pin)` grava arquivo manual, atualiza o status local e aplica retenÃ§Ã£o local. A coleta permite omissÃµes e as revisÃµes atuais do journal foram dimensionadas para quatro preferÃªncias. Para publicar integralmente, Ã© preciso separar a coleta portÃ¡til estrita do efeito em Downloads, comprovar cobertura e classificar os campos acima, autenticar escopo e manifesto e confirmar a leitura remota da revisÃ£o imutÃ¡vel antes de marcar sucesso. A automaÃ§Ã£o, a UI, o transporte, o broker e o journal jÃ¡ existentes seguem no caminho atual.
- **PASS** em `node --test supabase/tests/danplus-drive-auth.test.mjs`, 12 testes usando apenas HTTP simulado. O caso novo demonstra a admissÃ£o do delegado para o proprietÃ¡rio efetivo e a vinculaÃ§Ã£o da renovaÃ§Ã£o ao ator original. **PASS** em `git diff --check` do patch ML06. `BackupCatalogTest` ganhou fixtures de inclusÃ£o/exclusÃ£o e do cofre. JVM do app e Android **NÃƒO TESTADOS** nesta worktree, com acesso a `ANDROID_HOME` negado e gate de build reservado ao ambiente externo. O comando consolidado consta no ML07.

## ML07 â€” ValidaÃ§Ã£o do Cinema no restaurador manual. RestauraÃ§Ã£o pelo Drive em HOLD

- O restaurador manual existente passou a validar as entradas portÃ¡teis do Cinema antes da escrita. Rejeita entradas com tipo, valor ou parte invÃ¡lidos e slots duplicados. Em sessÃ£o autenticada, mapeia somente IDs de perfil estÃ¡veis presentes no destino, mesmo quando os slots diferem. Sem login, exige a mesma lista de perfis persistida ou o perfil 1 implÃ­cito nas duas pontas. A aplicaÃ§Ã£o do Cinema ocorre apÃ³s a escrita das partes selecionadas e conta uma entrada sem correspondÃªncia como falha. A restauraÃ§Ã£o do Cinema sozinha nÃ£o marca o perfil para publicaÃ§Ã£o de preferÃªncias Nuvio. O formato manual permanece na versÃ£o existente e arquivos antigos, sem entradas Cinema, seguem o caminho anterior.
- **HOLD ML07 â€” descoberta e papel do aparelho.** Uma instalaÃ§Ã£o nova sem `serverProfileId` fica sem `DriveSyncRuntime.binding()` e, portanto, sem sessÃ£o para descobrir a cÃ³pia. O transportador atual lista apenas o namespace de um perfil e o journal pode publicar mesmo em `Sincronizar agora`, com automÃ¡tico desligado. Falta um vÃ­nculo verificÃ¡vel da conta, dos perfis e do papel principal/receptor, independente de slots locais restaurados, incluindo uma prova de descoberta com dois clientes autorizados. A leitura incremental requer bloqueio de publicaÃ§Ã£o tambÃ©m em operaÃ§Ãµes manuais, retentativas pendentes e resoluÃ§Ã£o de conflitos. Nenhum modo receptor foi ativado.
- **HOLD ML07 â€” aplicaÃ§Ã£o integral e rollback.** Com sessÃ£o autenticada, o restaurador atual pula histÃ³rico e nÃ£o aplica `profiles_json`. As escritas atravessam DataStores, preferÃªncias, arquivos e cofres com commits separados. `saveSafetyCopy()` Ã© a cÃ³pia de contingÃªncia de logout e omite segredos. Ela nÃ£o Ã© um rollback do restaurador. `BackupRestoreChecks` protege a escrita de um arquivo e valida entradas selecionadas, mas a decodificaÃ§Ã£o legada tolera omissÃµes. O caminho remoto depende de validaÃ§Ã£o estrita e mapeamento do conjunto completo, cÃ³pia recuperÃ¡vel antes de qualquer escrita, rollback recuperÃ¡vel apÃ³s falha ou reinÃ­cio, e polÃ­tica explÃ­cita para alteraÃ§Ãµes locais e exclusÃµes. A validaÃ§Ã£o acrescentada nesta sessÃ£o Ã© restrita ao Cinema no fluxo manual.
- **PASS local.** ReexecuÃ§Ã£o dos 12 testes simulados do broker. VerificaÃ§Ã£o em Node da correspondÃªncia entre o catÃ¡logo e a persistÃªncia das trÃªs chaves portÃ¡teis do Cinema e da exclusÃ£o das chaves tÃ©cnicas e por sÃ©rie. Esta verificaÃ§Ã£o Ã© de cÃ³digo-fonte. `git diff --check` e revisÃ£o dos caminhos confirmaram o escopo do patch. Nenhuma conta, gravaÃ§Ã£o remota, configuraÃ§Ã£o privada ou segredo real foi acessado.
- **NÃƒO TESTADO.** Os casos JVM focados de restauraÃ§Ã£o de Cinema, preservaÃ§Ã£o de hardware, reaplicaÃ§Ã£o, remoÃ§Ã£o de preferÃªncia antiga e perfis cruzados aguardam execuÃ§Ã£o. SDK/NDK/Gradle 8.13 foram verificados pelo Commander no ambiente autorizado externo conforme informado pelo proprietÃ¡rio. Nenhum Gradle, assemble, assinatura, instalaÃ§Ã£o, upload ou publicaÃ§Ã£o foi iniciado nesta sessÃ£o. AUD01 permanece sem cobertura Android. Restore pelo Drive, receptor, rollback, retomada apÃ³s falha e homologaÃ§Ã£o Shield â†” Fire permanecem sem teste e fora do patch ativo.

### Comandos do gate externo ML08

Quando o gate for autorizado, executar no ambiente externo jÃ¡ verificado, preservando a base 3.0.2/1651. A bateria inclui os casos focados do Cinema, backup local, envelope e journal. O assemble consolidado jÃ¡ consta no bloco ML05.

```powershell
$aud01Flags = @(
    '--offline', '--no-daemon', '--console=plain',
    '--gradle-user-home', (Join-Path (Get-Location).Path '.gradle-aud01'),
    '-PdanplusUnifiedOta=true', '-ParcVersionName=3.0.2', '-ParcVersionCode=1651'
)
& .\gradlew.bat :app:testFullReleaseUnitTest @aud01Flags `
    --tests 'com.nuvio.tv.core.backup.*' `
    --tests 'com.nuvio.tv.core.player.CinemaSelectionTest' `
    --tests 'com.nuvio.tv.core.player.StreamAutoPlaySelectorTest' `
    --tests 'com.nuvio.tv.core.player.StreamQualityRankTrashTest' `
    --tests 'com.nuvio.tv.core.player.FilenameEpisodeMatcherTest' `
    --tests 'com.nuvio.tv.ui.screens.stream.DirectAutoPlayWatchdogPolicyTest'
```

ApÃ³s autorizaÃ§Ã£o especÃ­fica para instalaÃ§Ã£o da instrumentaÃ§Ã£o em ambiente de teste, executar o caso de persistÃªncia de perfil do AUD01.

```powershell
& .\gradlew.bat :app:connectedFullDebugAndroidTest @aud01Flags `
    '-Pandroid.testInstrumentationRunnerArguments.class=com.nuvio.tv.data.local.CinemaSettingsStoreTest'
```

O patch cumulativo estÃ¡ disponÃ­vel no diretÃ³rio de trabalho, com `HEAD` em `951175d2b760af1794bc157159059ab3b90719b9`. Nenhum stage, commit ou push executado. Para concluir o aceite ML06/ML07, retomar primeiro o contrato de identidade, escopo e consentimento acima. A compilaÃ§Ã£o externa pode validar o patch local sem encerrar esses HOLDs.

## ML06-R1 â€” AutorizaÃ§Ã£o e snapshot com transporte simulado

- PRECHECK 29/11/2026. `HEAD` `76fe645780390143158038091920ba35f581974f`, status inicial limpo, ancestrais `be9829e`, `951175d` e `de9054c` conferidos. `workspace-write` com uma Ãºnica raiz de projeto gravÃ¡vel. PIDs 13352 e 10592 ausentes. Nenhuma escrita concorrente foi observada nas checagens de status. A inspeÃ§Ã£o global de linhas de comando via CIM/WMI retornou acesso negado, entÃ£o a ausÃªncia de qualquer outro escritor nÃ£o pÃ´de ser verificada globalmente. Ãndice e refs Git fora da raiz.
- `DriveRecoveryAuthorization.kt`, `DriveRecoverySnapshot.kt` e `DriveRecoveryPublisher.kt` implementam o contrato LAB. O recibo especÃ­fico Ã© resolvido por uma autoridade injetada e conferido contra ator proprietÃ¡rio, conta Google estÃ¡vel, cliente `drive.file`, dispositivo, papel, perfis estÃ¡veis e validade. Dois dispositivos compartilham o namespace do mesmo escopo com recibos distintos, sem depender de slots locais. O transporte simulado faz criaÃ§Ã£o imutÃ¡vel, leitura de conferÃªncia e avanÃ§o condicional da revisÃ£o anunciada. Falhas de coleta e leitura nÃ£o avanÃ§am a Ãºltima cÃ³pia vÃ¡lida. A mesma imagem nÃ£o cria uma nova revisÃ£o confirmada.
- `BackupCatalog.kt` e `BackupStores.kt` compartilham a transformaÃ§Ã£o do exportador manual para stores de perfil, inclusive sanitizaÃ§Ã£o de histÃ³rico. `PortableBackupEnvelope.kt` reutiliza o envelope AES-GCM/PBKDF2 com marcador prÃ³prio para a recuperaÃ§Ã£o e autentica a revisÃ£o, o escopo e o manifesto junto com os dados. O manifesto exige cobertura de cada store do LAB em cada perfil, inclusive ausÃªncia observada. O escopo demonstrado compreende ID estÃ¡vel e nome, intenÃ§Ãµes portÃ¡teis do Cinema e chaves selecionadas dos seis stores de histÃ³rico, inclusive exclusÃµes. Coleta de perfis fora do escopo, dados de caixa, segredos, sessÃµes e hardware nÃ£o fazem parte do formato LAB. A captura usa uma fonte injetada e ainda precisa de consistÃªncia comprovada no Android.
- `supabase/lab/drive-recovery-authorization.ts` Ã© uma polÃ­tica local nÃ£o ligada Ã  funÃ§Ã£o publicada. `danplus-drive-recovery-lab.test.mjs` exercita a polÃ­tica ao lado do broker existente com HTTP simulado e confirma que a renovaÃ§Ã£o legada e a admissÃ£o de delegado nÃ£o concedem recuperaÃ§Ã£o integral. O fluxo legado permanece com a mesma API. `.gitignore` inclui as exceÃ§Ãµes nominais para a polÃ­tica local e o executor JVM, fora das funÃ§Ãµes publicadas.
- PASS em 33 testes Kotlin/JUnit via `node scripts/tests/drive-recovery-lab.mjs <cache Gradle modules-2/files-2.1> DriveRecoveryPublisherTest BackupCatalogTest BackupCryptoTest BackupFormatTest BackupHistoryTest PortableBackupEnvelopeTest`, com JDK 17, Kotlin 2.3.0 e kotlinx.serialization 1.9.0 em cache, sem Gradle. O app declara kotlinx.serialization 1.8.0, a verificar pelo Gradle no ML08. A execuÃ§Ã£o usa o catÃ¡logo, codec, histÃ³rico, envelope e criptografia reais com declaraÃ§Ãµes extraÃ­das de trÃªs dependÃªncias Android e uma dependÃªncia de sync. A tentativa inicial com script PowerShell foi recusada pela polÃ­tica de execuÃ§Ã£o e substituÃ­da pelo executor Node.
- PASS em 14 testes via `node --test supabase/tests/danplus-drive-auth.test.mjs supabase/tests/danplus-drive-recovery-lab.test.mjs`. A tentativa adicional com `danplus-drive-admission.test.mjs` falhou na inicializaÃ§Ã£o por exigir o caminho do PGlite como argumento. O teste SQL nÃ£o cobriu este lote. `git diff --check` do lote passou. Nenhum acesso remoto nem build Android.
- HOLD para integraÃ§Ã£o. O gate requer emitir e revogar consentimento pela autoridade autenticada, resolver perfis pertencentes ao proprietÃ¡rio e verificar `permissionId` e prova do dispositivo. O canal do receptor precisa manter o bearer gravÃ¡vel fora do cliente e autorizar apenas descoberta/leitura. Ã‰ necessÃ¡rio provar descoberta entre autorizaÃ§Ãµes independentes do mesmo cliente `drive.file` e implementar confirmaÃ§Ã£o atÃ´mica do Ã­ndice de snapshots com detecÃ§Ã£o de cabeÃ§as concorrentes. Validar a cobertura e classificaÃ§Ã£o de todos os dados portÃ¡teis restantes antes de chamar o produto de backup integral. O journal existente fica fora desta prova.

## ML07-R1 â€” RestauraÃ§Ã£o e retomada com destino sintÃ©tico em disco

- `DriveRecoveryReceiver.kt` descobre pela autorizaÃ§Ã£o do proprietÃ¡rio e permite consultar origem, data e perfis apÃ³s o desbloqueio. A primeira aplicaÃ§Ã£o exige confirmaÃ§Ã£o da revisÃ£o atual e destino portÃ¡til vazio dentro do escopo. Antes da escrita, valida digest, criptografia, versÃ£o, origem autorizada, escopo, manifesto, tipos e conteÃºdo aceito no LAB. `DriveRecoveryAuthorization.kt`, `DriveRecoverySnapshot.kt` e `PortableBackupEnvelope.kt` reforÃ§am o vÃ­nculo ao publicador designado e rejeitam conteÃºdo fora do contrato. As fixtures incluem biblioteca, progresso, assistidos e pendÃªncias de exclusÃ£o. Links remanescentes e campos sensÃ­veis dentro do histÃ³rico sÃ£o recusados pelo formato LAB.
- O receptor recebe apenas a interface de leitura. `DriveRecoveryPublisherTest.kt` e `DriveRecoveryReceiverTest.kt` verificam o bloqueio de criaÃ§Ã£o, confirmaÃ§Ã£o e retentativa com recibo de receptor, inclusive se ele chamar a entrada de publicaÃ§Ã£o. Duas candidatas imutÃ¡veis concorrentes nÃ£o podem virar cabeÃ§a confirmada ao mesmo tempo no fake. O journal legado e suas entradas de UI nÃ£o foram ligados ao modo receptor nesta sessÃ£o.
- A aplicaÃ§Ã£o escreve sÃ³ registros portÃ¡teis alterados, com imagem anterior persistida antes da primeira escrita e checkpoint confirmado em conjunto com a remoÃ§Ã£o do registro de recuperaÃ§Ã£o no destino simulado. A recuperaÃ§Ã£o local independe de login. As fixtures preservam hardware e perfis fora do escopo. Reabertura do estado em instÃ¢ncia nova apÃ³s interrupÃ§Ã£o simulada recupera a revisÃ£o anterior. O teste inclui nova falha durante o rollback e repetiÃ§Ã£o bem-sucedida. AplicaÃ§Ã£o repetida Ã© idempotente. EdiÃ§Ã£o local, confirmaÃ§Ã£o obsoleta e revisÃ£o intermediÃ¡ria perdida bloqueiam a atualizaÃ§Ã£o automÃ¡tica no LAB.
- PASS em 41 testes Kotlin/JVM via `node scripts/tests/drive-recovery-lab.mjs <cache Gradle modules-2/files-2.1>` e PASS em 14 testes Node via `node --test supabase/tests/danplus-drive-auth.test.mjs supabase/tests/danplus-drive-recovery-lab.test.mjs`. SÃ£o 12 casos JVM de recuperaÃ§Ã£o, 29 de regressÃ£o e 14 casos Node com mocks. Os arquivos temporÃ¡rios do executor foram removidos. O teste de admissÃ£o SQL citado em ML06-R1 continua sem resultado. Nenhum Gradle, APK, upload ou restore real, conta real, mudanÃ§a de produÃ§Ã£o ou operaÃ§Ã£o de escrita no Git. HEAD `76fe645780390143158038091920ba35f581974f`.
- **HOLD de entrega. PrÃ³ximo gate ML08**, no Commander autorizado, revisar o patch e executar `:app:testFullReleaseUnitTest --offline --tests 'com.nuvio.tv.core.backup.*'` com as flags consolidadas acima. O gate de integraÃ§Ã£o seguinte precisa provar coleta consistente e cobertura do catÃ¡logo no Android, mapeamento estÃ¡vel para slots, exclusÃ£o mÃºtua com os demais escritores no startup e journal de reversÃ£o protegido no Android. TambÃ©m precisa provar que o receptor nÃ£o recebe credencial gravÃ¡vel nem dispara publicaÃ§Ã£o indireta pelo journal, por aÃ§Ãµes manuais ou por filas de histÃ³rico. O broker de consentimento, o canal somente leitura, a descoberta real e a confirmaÃ§Ã£o remota exigem o gate separado descrito em ML06-R1. Shield/Fire, recuperaÃ§Ã£o real do Drive e homologaÃ§Ã£o Android seguem **NÃƒO TESTADOS**.

## ML08-R1 - Gate Android iniciado
- Gradle PID 6400 encerrou com exit 1: compileFullReleaseKotlin, PortableBackupEnvelope.kt:43, JSONObject.keySet indisponivel na API Android. Nenhum teste executado neste gate.
- Patch minimo: keys().asSequence().toSet(), mantendo a validacao de conjunto exato. Reteste pendente. Commit LAB 2e0b69e preservado. Integracao real Drive permanece HOLD. Nenhum APK, deploy ou conta real.

## ML08-R2 - Compatibilidade dos testes JVM
- PID 18296 exit 1. Kotlin e Java do app compilaram; compileFullReleaseUnitTestKotlin falhou em DriveRecoveryReceiverTest.kt:305 (Files.readString indisponivel). Nenhuma suite executada.
- Patch minimo apenas na fixture: path.toFile().readText(Charsets.UTF_8), mantendo a leitura e a codificacao. Commit fca8520 preservado. Reteste pendente; integracao real ML09 ainda HOLD. Sem APK ou deploy.

## ML08-R2 - PASS
- PID 3772 exit 0, BUILD SUCCESSFUL 4m32s. Verificados 27 XML, 182 testes, 0 falhas, 0 erros, 0 skipped. HEAD 7dae182. Sem APK, instrumentacao ou Drive real. Proximo ML09 conforme docs/danplus/AUD01_ML09_INTEGRACAO_DRIVE_20261129.md.

## ML09 â€” PRECHECK e patch LAB

- HEAD `af684cc9059a9ff9241169f84ca3d59536c75fc1`, status inicial limpo e `workspace-write` com uma Ãºnica raiz de projeto gravÃ¡vel. PID 3772 ausente. Nenhum escritor foi observado no status ou na consulta de processos Java/Gradle. A inspeÃ§Ã£o global de linhas de comando nÃ£o obteve evidÃªncia adicional. Ãndice e refs externos Ã  worktree.
- Backend em `supabase/lab/drive-recovery-service.ts`, com Ã­ndice e rollback SQL fora das migrations publicÃ¡veis. O serviÃ§o usa autorizaÃ§Ã£o especÃ­fica, assinatura de dispositivo, `permissionId` obtido no servidor, verificaÃ§Ã£o do escopo de perfis e leitura por Ã­ndice transacional. O Ã­ndice sÃ³ avanÃ§a apÃ³s conferir o arquivo imutÃ¡vel. Credenciais Drive ficam dentro da fronteira do backend.
- Android em `AndroidDriveRecoveryLocal.kt`, `DriveRecoveryLocalState.kt`, `AndroidDriveRecoveryDeviceProof.kt` e `DriveRecoveryHttp.kt`. Adaptadores para o formato LAB existente usam IDs estÃ¡veis, DataStore, Keystore e envelope jÃ¡ aprovado. A aplicaÃ§Ã£o exige perfis preprovisionados e uma janela exclusiva de manutenÃ§Ã£o. O app permanece sem conexÃ£o desses adaptadores ao fluxo ativo.

### ML09 â€” EvidÃªncias e cobertura

- **PASS JVM local** em 46 testes JUnit pelo executor abaixo, incluindo 5 casos novos. RequisiÃ§Ãµes Android foram verificadas em interceptor OkHttp, com assinatura RSA em JDK, troca de sessÃ£o, regras de papel e detecÃ§Ã£o de digest incorreto. A prova de restauraÃ§Ã£o usa destino sintÃ©tico em disco e cobre reabertura apÃ³s interrupÃ§Ã£o, segunda falha durante rollback, idempotÃªncia, dados locais e mudanÃ§a da cabeÃ§a durante a aplicaÃ§Ã£o. O codec do estado protegido valida o mapa estÃ¡vel de slots e a imagem anterior. O executor usa OkHttp JVM 5.3.2 e kotlinx.serialization 1.9.0 em cache. O gate do app com SDK continua necessÃ¡rio para compilar os adaptadores de plataforma e validar Android Keystore e DataStore em execuÃ§Ã£o.
- **PASS backend local** em 17 testes Node, com 1 teste SQL ignorado por falta de PGlite local. O contrato usa HTTP em loopback e Google simulado. Duas autorizaÃ§Ãµes distintas descobrem a mesma cabeÃ§a pela API. O mock exige o token do publicador para acessar conteÃºdo pelo ID indexado. A aprovaÃ§Ã£o explÃ­cita Ã© vinculada Ã  instalaÃ§Ã£o, ao proprietÃ¡rio, ao `permissionId`, Ã  finalidade, ao papel e aos perfis e consumida uma vez. Casos negativos incluem delegado, chave de dispositivo errada, replay, escopo removido, troca de recibo, envelope em plaintext e revogaÃ§Ã£o inclusive sem grant Google. Duas confirmaÃ§Ãµes concorrentes produziram um sucesso e um conflito. Falha de leitura de conferÃªncia preservou a cabeÃ§a anterior.
- O formato LAB cobre ID estÃ¡vel, nome, trÃªs intenÃ§Ãµes portÃ¡teis do Cinema e chaves enumeradas dos seis stores de biblioteca, progresso, assistidos e pendÃªncias, inclusive exclusÃµes. Locks e slots preservam o isolamento do conjunto. A validaÃ§Ã£o de histÃ³rico usa campos permitidos e rejeita links restantes e estruturas desconhecidas. Avatares, demais preferÃªncias e addons constam do inventÃ¡rio ML06 e continuam fora deste snapshot. Segredos potencialmente portÃ¡teis exigem classificaÃ§Ã£o e consentimento prÃ³prios. SessÃµes, tokens de provedores, cache, hardware, grants e chaves Keystore ficam fora da cÃ³pia.
- RevisÃ£o de `git diff --check` e arquivos novos concluÃ­da. HEAD `af684cc9059a9ff9241169f84ca3d59536c75fc1`. Acesso ao SDK negado neste ambiente. O resultado ML08-R2 de 182/182 Ã© a evidÃªncia da base. Nenhuma operaÃ§Ã£o de escrita no Git, tarefa Gradle, APK, chamada externa, credencial real ou operaÃ§Ã£o de produÃ§Ã£o nesta sessÃ£o.

### ML09 â€” HOLD e gate de dois dispositivos

1. No Commander, rodar apenas o gate JVM focado abaixo. Validar a migration, privilÃ©gios e rollback no PGlite descartÃ¡vel usando um runtime local jÃ¡ disponÃ­vel. O Ã­ndice usa lock transacional por proprietÃ¡rio e descobre por ID registrado. A corrida observada foi no mock e a compatibilidade real do `drive.file` com acesso por ID usando o grant do publicador continua pendente.
2. No LAB, ligar `authenticate` Ã  sessÃ£o e ao proprietÃ¡rio efetivo verificados pelo broker. Ligar `ownedProfiles` ao cadastro autoritativo e parear a chave pÃºblica do Android com o proprietÃ¡rio durante a confirmaÃ§Ã£o explÃ­cita. A troca e renovaÃ§Ã£o Google da finalidade LAB precisam de armazenamento no servidor e prova com dois grants independentes. O portal chama `recordDriveRecoveryApproval` somente apÃ³s a interaÃ§Ã£o autenticada do proprietÃ¡rio. Usar a API de descoberta/leitura para o receptor, inclusive antes de existir perfil local, e verificar que nenhuma resposta entrega credencial Google.
3. Integrar a janela exclusiva de manutenÃ§Ã£o aos escritores de perfil, preferÃªncias, backup manual, `StartupSyncService`, journal e serviÃ§os de histÃ³rico. Chamar `recoverInterruptedDriveRestore` antes de habilitÃ¡-los. O modo receptor precisa bloquear publicaÃ§Ã£o automÃ¡tica, manual, retry, resoluÃ§Ã£o de conflito e drenagem de filas mesmo apÃ³s reinÃ­cio. O adaptador atual exige esse contrato e permanece desligado atÃ© que a integraÃ§Ã£o demonstre o bloqueio.
4. Em A, preparar dois perfis e dados sintÃ©ticos, incluindo exclusÃµes e uma preferÃªncia tÃ©cnica local. Em B limpo, usar autorizaÃ§Ã£o distinta, descobrir e visualizar a mesma revisÃ£o, provisionar os mesmos IDs estÃ¡veis em slots diferentes e confirmar a cÃ³pia atual antes da escrita. Repetir com PIN incorreto, revisÃ£o vencida, ediÃ§Ã£o local, grant revogado e interrupÃ§Ã£o apÃ³s a primeira escrita. ApÃ³s reinÃ­cio, verificar reversÃ£o antes de qualquer escritor, reaplicaÃ§Ã£o idempotente, preservaÃ§Ã£o dos dados fora do escopo e contadores de publicaÃ§Ã£o e drenagem zerados no receptor. LiberaÃ§Ã£o integral depende de cobrir o inventÃ¡rio restante e de homologaÃ§Ã£o autorizada em Shield e Fire.

```powershell
node scripts/tests/drive-recovery-lab.mjs '<cache Gradle modules-2/files-2.1>'
node --test supabase/tests/danplus-drive-auth.test.mjs supabase/tests/danplus-drive-recovery-lab.test.mjs supabase/tests/danplus-drive-recovery-service.test.mjs

$env:DANPLUS_LAB_PGLITE = '<caminho absoluto do PGlite dist/index.js local>'
node --test supabase/tests/danplus-drive-recovery-index.test.mjs

# Commander, flags da base 3.0.2/1651 definidas no ML05 deste checkpoint.
& .\gradlew.bat :app:testFullReleaseUnitTest @aud01Flags `
    --tests 'com.nuvio.tv.core.backup.DriveRecovery*' `
    --tests 'com.nuvio.tv.core.backup.PortableBackupEnvelopeTest' `
    --tests 'com.nuvio.tv.core.backup.BackupCatalogTest'
```

### AUD01 Cinema â€” gate dedicado

- `PlayerRuntimeControllerStreams.kt` usa `selectEpisodeAutoPlayStream` para a lista de episÃ³dios e trÃªs caminhos distintos na prÃ©-busca do prÃ³ximo episÃ³dio, incluindo Binge Group e filename. `PlayerRuntimeControllerErrorRecovery.kt` usa `nextFailoverSource` com heurÃ­sticas legadas. O handoff de `PlayerViewModel.kt` recebe idioma/faixa e o seletor prÃ©-player tambÃ©m exige identidade de episÃ³dio, polÃ­tica do perfil e escopo das fontes. Uma troca isolada de seletor deixaria caminhos internos ativos com critÃ©rios diferentes. O runtime segue sem patch.
- O gate dedicado deve propagar a intenÃ§Ã£o Cinema e a revisÃ£o do perfil para os ramos internos, aplicar o mesmo filtro de elegibilidade antes de qualquer ranking ou failover e testar, no mesmo player, episÃ³dio errado, Binge Group inelegÃ­vel, timeout, fonte que falha, troca de perfil e caminhos manual e desativado. Continuidade interna AUD01 e smoke fÃ­sico seguem **NÃƒO TESTADOS**.

## ML09.3 - PASS
- PID 276 exit 0, BUILD SUCCESSFUL 3m32s, 29 XML, 187 testes, 0 falhas, 0 erros, 0 skipped. HEAD 97e5ac1. Adaptadores compilados, ativacao Drive e smoke fisico NAO TESTADOS. SQL PGlite pendente. Proxima missao ML09.4 e ML10 conforme docs/danplus/AUD01_ML094_ML10_MEGALOTE_20261129.md.

## ML09.4 â€” HOLD de ativaÃ§Ã£o Drive

- PRECHECK em `e733b278ba6df427e761e47b345e2de63b0608a5`, status limpo e `workspace-write` na raiz solicitada. PID 276 ausente e nenhum processo Java/Git observado na checagem inicial. Esta sessÃ£o Ã© o Ãºnico escritor autorizado. CIM retornou acesso negado para a inspeÃ§Ã£o global de linhas de comando.
- No LAB, um aparelho receptor deve ser distinto do publicador designado. A transaÃ§Ã£o do proprietÃ¡rio recusa papÃ©is simultÃ¢neos na mesma instalaÃ§Ã£o, inclusive em escopos diferentes. A revogaÃ§Ã£o pelo proprietÃ¡rio invalida recibos e aprovaÃ§Ãµes ainda pendentes na mesma transaÃ§Ã£o. O cliente Kotlin tambÃ©m recusa um recibo receptor para o prÃ³prio publicador. O LAB reutiliza a autoridade, o Ã­ndice e o transporte existentes.
- **PASS local** em 18 testes Node de broker, polÃ­tica e serviÃ§o com HTTP simulado. Cobrem descoberta, leitura, comprovante de dispositivo, retry, concorrÃªncia, revogaÃ§Ã£o e recusa de criaÃ§Ã£o/confirmaÃ§Ã£o por receptor. `git diff --check` passou no marco. SQL/rollback **NÃƒO TESTADOS**. PGlite nÃ£o foi resolvido nos caminhos locais consultados.
- **PASS local** em 15 testes JVM nas suÃ­tes `DriveRecoveryPublisherTest`, `DriveRecoveryReceiverTest` e `DriveRecoveryHttpTest`, pelo executor Node/Kotlin do repositÃ³rio usando o cache local. A primeira rodada falhou porque a fixture HTTP usava a identidade receptora como publicadora. A fixture corrigida passou na reexecuÃ§Ã£o.
- **HOLD autoridade Android.** O endpoint LAB depende de autenticaÃ§Ã£o do proprietÃ¡rio efetivo, cadastro da chave de instalaÃ§Ã£o e OAuth retido no servidor. O broker legado e `DriveSyncRuntime.binding()` continuam vinculados a grant/slot de perfil e admitem outro contrato de ator. Falta conectar a autoridade de pareamento com fonte de perfis estÃ¡veis, emissÃ£o/revogaÃ§Ã£o e API de leitura do receptor. Segue pendente provar o acesso Drive com autorizaÃ§Ãµes independentes.
- **HOLD restauraÃ§Ã£o integral e receptor no app.** O destino Android ainda recebe uma janela de manutenÃ§Ã£o sem provedor comum. `StartupSyncService` instala um observador no construtor, o journal expÃµe `syncNow` e resoluÃ§Ã£o de conflito, e perfis, backup manual, preferÃªncias e filas de histÃ³rico tÃªm entradas prÃ³prias. Um mutex sÃ³ no restaurador deixaria escritores e drenagens ativos durante restore/rollback. A ativaÃ§Ã£o segue fechada, sem expor o papel receptor. O formato LAB segue restrito a nomes/IDs estÃ¡veis, intenÃ§Ãµes Cinema e histÃ³rico selecionado, inclusive exclusÃµes. Avatares, preferÃªncias e addons restantes, consentimento separado para segredos portÃ¡teis, provisionamento dos slots e recuperaÃ§Ã£o de todos os stores antes dos escritores continuam sem cobertura integral.
- PrÃ³ximo gate Drive. Primeiro validar SQL e rollback no PGlite local quando disponÃ­vel. No LAB de dois clientes, substituir os provedores sintÃ©ticos de autoridade e validar a janela compartilhada e o recovery de startup com falha apÃ³s a primeira escrita. Demonstrar zero publicaÃ§Ã£o pelo journal, manual, retries, conflitos e filas, inclusive apÃ³s reinÃ­cio. A habilitaÃ§Ã£o depende dessas evidÃªncias e do catÃ¡logo portÃ¡til completo.

## ML10 â€” Continuidade Cinema no player existente

- A navegaÃ§Ã£o leva a intenÃ§Ã£o de idioma e a revisÃ£o de seleÃ§Ã£o do perfil. A lista de episÃ³dios, o prÃ³ximo episÃ³dio, os atalhos de Binge Group e filename e o failover usam `CinemaSelection` para aplicar escopo, identidade, idioma e compatibilidade. O prÃ³ximo episÃ³dio reaproveita a sessÃ£o de busca do repositÃ³rio, vinculada ao perfil, episÃ³dio e configuraÃ§Ã£o das fontes. O lookahead Cinema prepara a lista bruta. A resoluÃ§Ã£o antecipada do vencedor legado, inclusive para miniaturas, fica fora desse caminho.
- A seleÃ§Ã£o automÃ¡tica Ã© invalidada por mudanÃ§a da revisÃ£o, inclusive em uma ida e volta ao mesmo perfil. No failover, as regras existentes de janela, posiÃ§Ã£o, mesmo addon, URLs e arquivos jÃ¡ tentados continuam valendo. A troca revalida episÃ³dio e faixas apÃ³s a resoluÃ§Ã£o. O Ã¡udio, a legenda embutida ou o sidecar sÃ£o aplicados pelo carregamento de faixas existente como preferÃªncia de reproduÃ§Ã£o. Escolher uma fonte manualmente volta Ã s preferÃªncias persistidas.
- A polÃ­tica `AUTOMATIC` admite outro idioma elegÃ­vel apÃ³s a busca sem fonte preferida e mostra um aviso. No fluxo interno, `ASK` e `MANUAL` abrem a lista de fontes existente quando nÃ£o hÃ¡ opÃ§Ã£o preferida. A reproduÃ§Ã£o de uma alternativa passa pela escolha do usuÃ¡rio nesse caso. O modo desligado usa o seletor legado.
- **PASS local** em 145 testes JVM de oito suÃ­tes via Kotlin 2.3.0 e JUnit, com classes e dependÃªncias da base em cache. SuÃ­tes `CinemaSelectionTest`, `StreamAutoPlaySelectorTest`, `FilenameEpisodeMatcherTest`, `NextEpisodeSourceTest`, `SourceFailoverSelectionTest`, `PlayerNextEpisodeRulesTest`, `StreamPrefetchCapTest` e `StreamSearchSessionCacheTest`. Os trÃªs casos ML10 verificam episÃ³dio/arquivo incorreto nas listas reaproveitadas, elegibilidade em Binge Group, fallback e confirmaÃ§Ã£o do Ã¡udio e sidecar, e invalidaÃ§Ã£o da intenÃ§Ã£o na troca de perfil. As primeiras tentativas JVM precisaram de correÃ§Ãµes no classpath local.
- ValidaÃ§Ã£o local inclui compilaÃ§Ã£o direta dos Kotlin alterados do ML10 com dependÃªncias cacheadas, `android.jar` de testes e sÃ­mbolos de recursos em fixture, alÃ©m de leitura dos XML padrÃ£o e PT-BR e `git diff --check`. `ANDROID_HOME` retornou acesso negado. O gate Gradle consolidado, os fluxos completos da UI sob timeout e cancelamento e as faixas reais no Shield/Fire continuam **NÃƒO TESTADOS** neste marco. HEAD permanece `e733b278ba6df427e761e47b345e2de63b0608a5`, sem stage ou commit.
- PrÃ³ximo gate Cinema. Commander executa `:app:testFullReleaseUnitTest --offline` com as flags consolidadas da base 1651. No gate fÃ­sico separado, verificar inÃ­cio e troca de episÃ³dio, Binge inelegÃ­vel, cancelamento durante busca/contagem, troca de perfil, failover e posiÃ§Ã£o, dublado/legendado com sidecar, modo desligado e controles manuais. Os 187 testes do ML09.3 sÃ£o evidÃªncia anterior ao patch cumulativo.

## ML15/ML16 - 3.1.0 (HOLD release)
PID 7336 exit 0; 33 JVM + 3 Node relatados PASS. Leia docs/danplus/CHECKPOINT_ML15_BACKUP_ONLINE_20261129.md e docs/danplus/AUD01_ML15_ML16_ARC4_AUDITORIA_20261129.md. Rollback duravel, paridade catalogo, ML16 e homologacao real pendentes. Preservar branch 2d95c3f e APKs 1652; nao iniciar novo Codex sem autorizacao do complemento, nao publicar.

## 3.1.0 - ML16, economia maxima
46 JVM PASS, 42 Kotlin isolados compilados, 48 XML PASS. Codex encerrado intencionalmente. Leia docs/danplus/CHECKPOINT_ML16_RESIDUAL_3_1_0.md. Gate 1653 LAB candidato, release HOLD. Sem novos agentes pagos.

## 30/11/2026 â€” Configurador Nativo R1 â€” retomada
- HEAD de5e2ae280c981b8f562eb5b69a95d7273640744; branch feat/source-configurator-r1-20261130; branch regressÃ£o feat/nuvio-subtitle-r1-20261130 preservada.
- Commander Hotmail DaN online. OperaÃ§Ã£o antiga 99524cd8-07c9-4522-a29b-89d5191f0854 not_found duas vezes; arquivos ausentes na consulta. Nova escrita exclusiva CreateNew confirmada: PlaybackLanguageChoice.kt e PlaybackLanguageChoiceTest.kt (6 testes novos NÃƒO TESTADOS).
- RegressÃ£o anterior conferida: 1209 XML, 9832 testes, 9820 PASS, 12 skipped, 0 falhas/erros e log BUILD SUCCESSFUL. NÃ£o repetida.
- Auditoria: Regex/Binge bypass, rank nativo nÃ£o usa todos requisitos Direct Debrid, metadados externos nÃ£o comprovam ausÃªncia de legenda embutida; DEFAULT deve preservar comportamento. AvaliaÃ§Ã£o dispÃµe de snapshot por perfil.
- Gradle 8388/9168 identificado em D:/NuvioHTPC-Brasil; nÃ£o interromper. Codex autenticado, workspace-write, raciocÃ­nio alto, exclusivamente patch/revisÃ£o, sem Gradle. Log source-configurator-r1-codex.jsonl em evidÃªncias. Consultar processo/log antes de outro escritor. Build/testes/smoke pendentes; sem OTA.
## 30/11/2026 â€” Configurador R1 â€” retomada sem Codex
- Codex 10488/18300 encerrou EXIT=1 por limite de utilizaÃ§Ã£o; 47 arquivos no patch incompleto. Nenhum crÃ©dito novo.
- Snapshot verificado SHA-256 dos 47 arquivos em D:/APK/Evidencias/DanPlus_1655_1657_NuvioSubtitle/source-configurator-r1-interrupted-snapshot; MANIFEST.json.
- Gate focado 01 PID 10648: FAIL compilaÃ§Ã£o Kotlin (sintaxe Home/Detalhes e inferÃªncia buildSet HDR), nenhum teste executado. Log source-configurator-r1-focused-01.log, exit 1.
- Patch mÃ­nimo confirmado: HomeScreen, MetaDetailsScreen, AssessmentDeviceFacts e DirectDebridStreamFilter (remoÃ§Ã£o de tÃ­tulo sem distinÃ§Ã£o de caixa e padrÃµes duplicados). Adicionados PlaybackLanguageSelectionIntegrationTest (6 testes) e AssessmentSourcePlanTest (5 testes). Junto dos seis originais: 17 testes novos, ainda NÃƒO TESTADOS.
- git diff --check PASS; sem commit, assemble, APK, instalaÃ§Ã£o ou OTA. PrÃ³xima aÃ§Ã£o: consultar gate focado 02 e corrigir apenas falhas reais. Nunca iniciar outro Gradle/escritor concorrente.
## 30/11/2026 â€” R1 gate focado 02 aprovado / propostas R2
- Gate PID 9440, Gradle EXIT=0, BUILD SUCCESSFUL in 10m4s; 21 XML, 200 testes PASS, 0 falhas/erros/skips, incluidos 17 novos (6+6+5). Evidencias XML preservadas em source-configurator-r1-focused-02-xml. Nao equivale a regressao integral nem APK/smoke.
- git diff --check PASS; base HEAD de5e2ae; sem commit/OTA. Propostas abaixo sao planejamento, nao implementadas.
- R2 candidato: selecionar 1+ addons confiaveis por perfil/idioma, pela identidade instalada, opt-in, ordem nativa. Metadados explicitos incompatÃ­veis prevalecem; desconhecido pode usar confianca consentida e confirmar faixas reais. Sem deduzir idioma de bandeira isolada. Preservar regras de grupos/regex e fallback manual.
- AIOStreams release latest v2.38.1 (14/11/2026), docs/main e parser streamExpression.ts confirmam audioTracks/subtitleTracks/mediaInfoQuality/mediaInfoSource, RemuxDB e formatter. Verificar tag fixada e contrato real Nexus antes de patch, sem ler ou registrar tokens/URLs privadas. Usar metadados separados por tipo e origem; PT-BR depois pt; legendas embutidas antes externas; REMUX sem info continua elegivel. Grupos preferencias, nao prova.
- R2 candidato: aproveitar teste nativo imagem/som e evidencias por dispositivo/rota HDMI, passthrough por codec, sem novo motor de teste. Reavaliar diante de mudanca de rota; desconhecido preserva preferencia.
- R2 candidato: validar binge, proximo episodio, troca manual de fonte, sessao/perfil; preservar ordem e fonte nativas quando compativeis.
- R2 candidato: homologacao visual real Shield/Fire, captura D-pad/foco/Voltar; sem aprovar por mockup ou build.
- Proxima decisao: manter R1 como checkpoint aprovado de testes focados, auditar contrato real Nexus e decidir escopo R2 antes do unico gate de APK. Sem nova compra de Codex. Sem implementacao R2 nesta consulta.
## Gate APK R1 â€” escopo congelado
- Propostas R2 adiadas; nao duplicar filtros, ordenacao, maratona ou metadados. Nenhum patch R2.
- Candidato local 3.1.5/1658 escolhido para ultrapassar 1657; APKs preservados 1653 confirmados por hash; ADB sem dispositivos conectados nesta consulta, versao instalada atual nao conferida.
- Gate reutiliza script de assinatura validado, regressao integral da nova base, Shield arm64 e Fire armv7 sequenciais. Sem OTA, sem instalacao automatica. Build e smoke pendentes.---
## Retomada 2026-12-11 â€” SIMKL FINAL ONLY + auditoria global
Worktree: D:/APK/Worktrees/DanPlus_4_0_Fase1_20261202.
Base R16.92 e 41/41 PASS histÃ³ricos preservados. Snapshot SIMKL 85 arquivos; 15/15 hashes do checkpoint final conferem. RevisÃ£o estÃ¡tica PASS e git diff --check PASS conforme relatÃ³rio. PIDs 19200/15096 nÃ£o estavam ativos; nÃ£o foi localizado EXIT independente. Gradle, testes JVM/instrumentados, autenticaÃ§Ã£o real e sync real permanecem NÃƒO TESTADOS/HOLD.
SIMKL_CLIENT_ID: campo BuildConfig pronto, mas local.properties vazio e local.dev.properties sem valor. UsuÃ¡rio deve obter Client ID oficial; serÃ¡ configurado localmente, sem digitar na TV. Um falso positivo de busca multiline foi descartado apÃ³s leitura direta.
MDBLIST_CLIENT_ID ausente (OAuth); TVDB_API_KEY ausente (opcional calendÃ¡rio); PREMIUMIZE_CLIENT_ID ausente (opcional com API Key); REPORTS_SIGNING_KEY ausente (nÃ£o exigida no endpoint oficial D12). Trakt/TMDB/WeTrakr e chaves pÃºblicas Supabase presentes.
D12 e Indications atuais conferem com o projeto staging; nÃ£o copiar valores antigos divergentes.
Shield ADB 192.168.0.3:5555; pacote com.danplus.shield 3.2.1/1660. Oito backups copiados para D:/APK/Evidencias/DanPlus_Backup_Inspection_20261211 com SHA-256 8/8. Melhor candidato runtime: Arc backup 2026-12-01 0942.json (secrets criptografados); 18:04 nÃ£o contÃ©m secrets. Nenhum segredo foi decriptado.
Drive sync atual cobre quatro preferÃªncias; nÃ£o Ã© backup completo. Online backup Nuvio usa api.nuvio.tv e flags sÃ£o OFF por padrÃ£o. Nenhum backup Arc completo foi encontrado na pasta visÃ­vel Meu Drive/Nuvio.
C: mantém cópia do keystore/certificado Shield em Recuperacao_20261209. F: arquivos privados 7z permanecem criptografados e intocados. O backup completo F não teve integridade revalidada nesta auditoria; não há veredito atual.
GitHub Actions secrets e secrets de ambiente Supabase: presenÃ§a nÃ£o verificÃ¡vel pela conexÃ£o atual; valores nÃ£o lidos.
Documentos atualizados: AUDITORIA_ATUAL.md e este checkpoint. Snapshot prÃ©-escrita registrado na pasta de evidÃªncias.
PrÃ³xima aÃ§Ã£o exata: usuÃ¡rio fornece SIMKL Client ID oficial; obter MDBList Client ID somente se quiser OAuth. Em seguida configurar local.properties e executar uma Ãºnica rodada Gradle offline de compilaÃ§Ã£o/testes, sem gerar APK/OTA/publicaÃ§Ã£o/produÃ§Ã£o.


## Cinema por Temas 128 - reconciliacao 2026-12-16T02:08:13.980099-03:00
PASS tecnico de assets. Integracao original DP21 em 2026-12-15T19:09:25.457514-03:00; 37/37 identicas ao ZIP oficial G:\Meu Drive\DanPlus_4.0.2_Cinema_por_Temas_37_20261215.zip SHA256 28B01E700BFC54CBBDCBEDFF315DAAC3F8B1214AEB9E6AF4079456D6505B6B36. 35 novas + DA/DE, 91 originais intactas contra ART_HASHES.json; 128 categorias + 2 atalhos (130 WebP). Backups originais: D:\APK\Evidencias\DanPlus_4_0_2\MEGALOTE_HOMOLOGACAO_1663_20261214\MEGALOTE_SIGNATURE_FINAL\APK_LAB_OC_V8\SHIELD_INSTALL_20261215\DP21_ARTES_FINAL_22\snapshot (language_da.webp e language_de.webp, hashes conferidos). Manifesto, CRC, hashes, WebP 640x360 PASS; decode completo reaproveitado do recibo do mesmo ZIP, TV NAO TESTADA. Nenhuma arte regravada, nenhum Gradle/APK/OTA ou Ordem Certa. Diff, painel, snapshot dos checkpoints e resultado: D:\APK\Evidencias\DanPlus_4_0_2\MEGALOTE_HOMOLOGACAO_1663_20261214\MEGALOTE_SIGNATURE_FINAL\APK_LAB_OC_V8\SHIELD_INSTALL_20261215\CINEMA128_RECONCILIACAO_20261216_020813. Preservar demais gates. Proximo: somente homologacao visual no gate consolidado autorizado.


## Ordem Certa - integracao convencional fonte preparada 2026-12-16T02:31:59.393455-03:00
# Ordem Certa - fechamento de fonte para homologacao
Escopo vigente 16/12/2026: manifesto convencional familiar corrigido, servidor LAB ja ativo, sem reabrir arquitetura anterior. URL exclusiva de leitura: https://ordem-certa-danplus-lab.danilopagotto2013.workers.dev/family/api/oc-compact/v1/manifest.json
Worker 0679102f-7544-4f34-ae89-b64571c677ca, deployment 525e27d4-6183-48f6-bee5-15452d01e6de, conforme handoff. 6/6 Node + 11/11 Workerd historicos, 520 paginas, 116/417/4884, sem nova publicacao. Compatibilidade local adicional PID28560 EXIT0: 4884 posicoes, 4229 navegaveis, 655 referencias, 2042 episodios, zero divergencias nas condicoes de navegacao Kotlin reproduzidas em Python. Nao equivale a teste Kotlin.
Fonte: leitor convencional reaproveita grant, transporte PrivateAdapterHttp TLS validado, parser OcContractConsumer, cache em memoria, catalogo/rotas e cinco layouts existentes. Manifesto com sumarios, paginas apenas da jornada aberta, nextSkip por metas navegaveis, oc.entries por ocorrencia, IDs do manifesto, pin de versao, limite, creditos, cache e validade. Rota antiga de snapshot/anchor/enrollment deixa de ser chamada na integracao convencional, preservada para recuperacao. Registro OAuth original preservado (resource registrado anterior continua apenas para OAuth); nenhum login novo, nenhuma credencial administrativa. Menu exclusivo sem injetar cat?logos na Home. Seletor na mesma pagina, escolha explicita de ambiguidades, contexto, labels PT-BR e ano pelo cache TMDB, still de episodio preciso quando disponivel, fallback neutro, vizinhos acionam paginas normais sem autoplay, historia por perfil existente. ZIP nao e caminho ativo quando remoto homologado; historico e mecanismos de recuperacao preservados.
Precheck: worktree D:\APK\Worktrees\DanPlus_SIGNATURE_FINAL_20261214, branch feat/danplus-signature-final-20261214, HEAD dc891a3f5d7373baa2ab6a2ecad2b2a67a4a9. Protocolos V2 e fechamento lidos, 811 entradas Git sujas preexistentes preservadas. Snapshots por etapa e hashes no RESULTADO_CONSOLIDADO.json. Diff --check PASS. Seletor de patch falhou antes de escrever em uma revisao, corrigido; rg ausente, substituido por PowerShell. Nenhum build/teste Kotlin/Gradle, APK, OTA, deploy ou gasto. Cinema128, Supabase e demais requisitos fora do escopo preservados.
HOLD real: OcCompactRemoteBinding.homologated=false, Combined HOLD, distributionApproved=false. Politica preexistente de entrada OAuth proprietario/perfil 1 e variantes de release mantida; validar acesso familiar multiperfil sem ampliar permissoes implicitamente. Sessao HTTPS real ainda nao homologada, prazo da janela 17/12/2026 00:08:37 BRT. Gate DP24 proibe compilacao intermediaria. Nao declarar pronto para release. Proxima acao: no gate consolidado autorizado, validar variante/callback registrada e grant familiar real, executar os testes focados preparados e regressoes, gerar uma unica candidata e homologar os cinco layouts na TV comparando screenshots. Se houver divergencia, corrigir apenas causa comprovada. Nao criar novo OAuth, ZIP, infraestrutura ou pesquisas editoriais.

Evidencias: D:\APK\Evidencias\DanPlus_4_0_2\MEGALOTE_HOMOLOGACAO_1663_20261214\MEGALOTE_SIGNATURE_FINAL\APK_LAB_OC_V8\SHIELD_INSTALL_20261215\OC_MANIFESTO_CLIENTE_20261216_022535


## Encerramento de Escritor e Handoff — HANDOFF_COMPLETE — COMMANDER_PAGOTTODAN

- **Data/Hora:** 2026-12-19T00:33:27.058Z
- **Status:** **HANDOFF_COMPLETE — COMMANDER_PAGOTTODAN**
- **Worktree / Branch / HEAD:** D:/APK/Worktrees/DanPlus_YT_EXTRAS_01_20261217 | feat/danplus-yt-extras-01-20261217 | dc891a3f5d7373baa2ab6a2ecad2b2a67a4ea4a9
- **Travas e Escritor:** Atuação do assistente como escritor encerrada e trava operacional sob sua responsabilidade liberada; .danplus-mission/WRITER.lock original preservado intacto ({"mission": "YT-EXTRAS-01", "base_manifest_sha256": "E7F18905B1786C670311722350A7A57DACC38A8970643AD4487BB5FA9036AC0A", "branch": "feat/danplus-yt-extras-01-20261217", "source": "D:\\APK\\Worktrees\\DanPlus_SIGNATURE_FINAL_20261214"}); todos os gates e H3 em HOLD preservados; escritor único transferido ao **Commander PagottoDan**.
- **Arquivos e Artefatos Consolidados:** 840 entradas no git status --porcelain; 2 APKs debug em pp/build/outputs/apk/full/debug (pp-full-arm64-v8a-debug.apk sha256 EE5344344D93EDF1BB5CE1A38BB83DCFC80C365676B63A959629F096B9F550FF; pp-full-armeabi-v7a-debug.apk sha256 87AC7EFA54CB3C27D506CD1212DE05A41F2838DF4426E95610ADDF0890703432); manifesto MANIFEST_DANPLUS_LAB_1665.json, HANDOFF.json, FONTES_DanPlus.json, danplus-live-status.json e uild_gradle_shield_fire_run3.log consolidados.
- **Pendências (sem segredos):** NUVIO_SUPABASE_URL, NUVIO_SUPABASE_ANON_KEY, NUVIO_SUPABASE_FALLBACK_URL, TRAKT_CLIENT_ID / DANPLUS_LAB_RECOVERED_TRAKT_CLIENT_ID, WETRAKR_CLIENT_ID / DANPLUS_LAB_RECOVERED_WETRAKR_CLIENT_ID, SIMKL_CLIENT_ID, MDBLIST_CLIENT_ID, TVDB_API_KEY e PREMIUMIZE_CLIENT_ID pendentes de configuração/validação; fluxo de QR Code depende de servidor de conta configurado e YouTube central em .signaturelab depende de perfil principal ativo, sessão de conta e consentimento central; assinatura release/OTA/produção e CLEAN-DP-01 final permanecem pendentes/bloqueados sem execução de Gradle, APK, ADB, OTA ou produção e sem novas funcionalidades.


## PAGOTTODAN ? HOLD_PREFLIGHT_SHIELD_LAB_ARM64
Data: 2026-12-18T22:14:10-03:00
Continuidade oficial desta etapa: D:\APK\Evidencias\DanPlus_4_0_2\MEGALOTE_HOMOLOGACAO_1663_20261214\MEGALOTE_SIGNATURE_FINAL\DP24_HOMOLOGACAO_FISICA_1664_20261216\EXECUCAO_INTEGRAL_R05_1665\SIGNATURE_AUDIT_GUIADO_1665\YT_EXTRAS_01_PRECHECK\CANDIDATA\MEGALOTE_YT_EXTRAS_01\SIGNATURE_FINAL_CLEAN_20261218_20261218101907934\DP_LAB_DELTA\SHIELD_LAB_ARM64_PAGOTTODAN_20261218_215501_169955\CHECKPOINT_CONTINUIDADE_SHIELD_LAB.md
Nao repetir etapas aprovadas, nao iniciar build antes do gate protegido e margem de memoria. Nenhum APK novo, nenhuma instalacao/OTA/producao. WRITER.lock original preservado.

## FINAL FREEZE 2026-12-20T23:07:01.4283571-03:00
Signature Motion HOLD por decisao definitiva do titular. Sem alteracao de codigo/layout. Build unico Multi-ABI condicionado a todos os gates, sem instalacao/OTA. Preservar BUILD12, assinatura, dados, cache e demais HOLDs.

## Production decision 2026-12-20T23:25:30.7295977-03:00
Owner delegates choice of packaging. Selected two original production identities, one Gradle invocation, no installation/OTA, QR and animations HOLD. Preserve original signers and fallback. Operational gates mandatory.
