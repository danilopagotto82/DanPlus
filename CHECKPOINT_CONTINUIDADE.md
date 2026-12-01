# AUD01 Cinema Inteligente

## ML01 — Inventário concluído

- Worktree `D:/APK/Worktrees/DanPlus_AUD01_CinemaInteligente_20261129`, branch `feat/danplus-aud01-cinema-inteligente-20261129`, inicialmente limpa. HEAD documental `ba20f60463eabb34727086ada027416c0e7952f1`; pai `2a50292d35f5c21e6b2600a55bd6816c83545d0b`, base 3.0.2/1651 do adendo.
- Perfil gerenciado `workspace-write` com raiz de projeto única. Escritas restritas à worktree, inclusive em relação às exceções temporárias da plataforma. Direção Git e índice ficam no repositório compartilhado fora da raiz. Commits não serão executados neste ambiente.
- Lidos integralmente o contrato AUD01, `CONTRIBUTING.md` e as instruções aplicáveis de `D:/APK/AGENTS.md`. A auditoria Nexus já registrada fornece os critérios de evidência de idioma e identidade. Nenhuma nova leitura de fontes privadas foi necessária.

| Base 1651 | Configuração e reuso | Verificação prevista |
| --- | --- | --- |
| `ProfileDataStoreFactory`, `PlayerSettingsDataStore` | Configuração AUD01 no armazenamento local do perfil. Overlay sobre a escolha de fontes, mantendo independentes as chaves legadas. | Estado inicial, desligar e reativar, perfil A→B→A. |
| `PlaybackSettingsScreen`, `EssentialPlaybackSettingsContent`, `LastPlaybackDiagnostics`, `DisplayCapabilities` | Primeira opção nas apresentações de Reprodução. Capacidades da tela/dispositivo e diagnóstico já disponível, com valores conservadores quando desconhecidos. | Primeiro foco e fluxo D-pad em Shield/Fire; capacidades desconhecidas. |
| `MetaDetailsScreen`, `DetailChildHost`, `NuvioNavHost`, `StreamScreenViewModel` | Assistir, retomar e episódios de detalhes convergem em `Screen.Stream`. `manualSelection` já existe e bloqueia seleção automática. Carregar a intenção Cinema Inteligente na saída comum que antecede o player. | Escolha fixa/temporária, cancelar, acesso manual, retomada e modo desativado. |
| `AutoPlaySelection`, `StreamAutoPlaySelector`, `DirectDebridStreamFilter`, `StreamQualityRank` | Reusar escopo e elegibilidade, aplicar evidência de idioma/identidade e requisitos antes do ranking. Rank legado pode aceitar único candidato ou recuperar excluídos. Regex de idioma usa campos de arquivo, sem URL, nome do addon ou hash. | DUAL/PT-PT, idioma de legenda, URL/nome do addon, episódio errado, exclusões, único candidato, regex inválido. |
| `StreamPrefetchCache`, `BingeGroupCacheDataStore`, `StreamLinkCacheDataStore`, `StreamRepositoryImpl` | Reusar coleta concorrente e cache de resultados quando reavaliável. Validar perfil, episódio, escopo e idioma antes de reaproveitar escolha/binge. | Resposta tardia, cache incompatível, falha da fonte, acesso manual e cancelamento. |
| `PlayerRuntimeControllerStreams`, AutoSync e preferências de faixa | A continuação interna pode selecionar ou trocar a fonte dentro do runtime. O contrato permite apenas o ponto de entrega anterior ao player. AutoSync continua sob o controle existente. | Exercitar continuidade que volte à seleção de fontes e registrar a cobertura de continuidade interna e faixas durante o smoke. |

Testes existentes localizados incluem `StreamAutoPlaySelectorTest`, `StreamQualityRankTrashTest`, `DirectDebridStreamFilterTest`, `FilenameEpisodeMatcherTest`, `DirectAutoPlayWatchdogPolicyTest`, `PlaybackSettingsOrganizationTest` e `NextEpisodeSourceTest`. Nenhum teste ou build executado no ML01.

## ML02 — Configurador e persistência

- Adicionados `CinemaPreferences.kt`, `CinemaDevice.kt`, `CinemaSettingsStore.kt` e `CinemaSettingsRow.kt`. A configuração começa desligada e usa armazenamento local próprio por perfil. O dispositivo é consultado localmente, com recepção/áudio e rede apresentados apenas conforme a plataforma os identifica. A capacidade declarada de resolução é limitada por um teto conservador quando desconhecida. REMUX exige autorização específica.
- `PlaybackSettingsSections.kt` e `EssentialPlaybackSettingsContent.kt` mostram a opção primeiro e dão a ela o foco inicial. A edição é aplicada ao salvar. Alteração de perfil descarta o rascunho da tela. Strings padrão e PT-BR adicionadas.
- Nenhum build ou teste executado neste lote. Foco e comportamento do diálogo pendem de teste físico.

## ML03 — Escolha e ranking antes do player

- `StreamScreen`, `StreamScreenViewModel` e `CinemaLanguageDialog` apresentam Dublado/Legendado quando o perfil não tem preferência fixa. A preferência fixa é local e só é salva por escolha explícita. A tela que já recebe Assistir, Retomar e episódios centraliza a entrada.
- `CinemaSelection` aplica identidade, evidência de faixa por campos de arquivo, escopo e requisitos antes de usar o filtro/rank existentes. Metadados genéricos, URLs e nomes de addons não comprovam idioma. O filtro de idioma não aceita regex de usuário. O seletor legado segue usando seu regex e ranking atuais.
- `Screen`, `NuvioNavHost`, `PlayerViewModel` e `TrackPreferenceDataStore` passam uma preferência transitória para a restauração de faixas existente. O runtime e a decodificação não foram editados. O player externo requer seleção manual para esta escolha.
- PRECHECK do gate viu acesso negado em `ANDROID_HOME`. Nenhuma invocação Gradle ou teste Android foi executada.

## ML04 — Continuidade, alternativas e acesso manual

- A escolha de idioma pode valer só para a reprodução, para a série no perfil local ou como preferência fixa. O Binge Group e o nome do próximo arquivo ordenam somente resultados já compatíveis. Pressionamento prolongado continua abrindo a opção manual em Detalhes e em Continuar assistindo, com bypass de autoplay e Binge Group.
- O Cinema Inteligente reavalia todas as fontes recebidas dentro do orçamento de busca existente. Usa a sessão de busca cujo cache inclui o perfil, a identidade do episódio e a configuração vigente das fontes. Resultados de ranking e links legados não são considerados elegíveis por si. A revisão de seleção do perfil invalida a intenção em curso.
- A alternativa de idioma usa apenas outro resultado elegível e depende da política do perfil. A resolução de uma fonte debrid que deixou de estar em cache pode tentar outra fonte elegível no mesmo idioma. Os avisos distinguem falta de confirmação, alternativa de fonte/idioma, resolução selecionada e legenda externa vinculada ao arquivo.
- Arquivos principais: `CinemaSelection.kt`, `CinemaSettingsStore.kt`, `CinemaLanguageDialog.kt`, `StreamScreen.kt`, `StreamScreenViewModel.kt`, `MetaDetailsViewModel.kt` e `HomeViewModel.kt`.
- O handoff Cinema Inteligente mantém a lista de fontes na pilha de navegação. A troca interna de episódios e o failover do runtime continuam sob o controle do player existente. O filtro AUD01 está nas entradas que passam pela tela de fontes. As faixas reais, o AutoSync e os avisos em hardware ainda precisam de verificação.
- `git diff --check` passou na revisão intermediária. Nenhum build ou teste Android executado.

## ML05 — Revisão estática concluída. Gate Android em HOLD

- Adicionados `CinemaSelectionTest.kt` (10 testes JVM de seleção com fixtures sintéticas) e `CinemaSettingsStoreTest.kt` (1 teste instrumentado de isolamento, idempotência e reversão). As suítes Android/JUnit ainda não foram executadas.
- PASS local no Java 17 em 14 verificações sobre os 11 padrões extraídos diretamente de `CinemaSelection.kt`. A verificação cobriu acentos, PT-BR/PT-PT, rótulos separados de áudio e legenda, legenda forçada, episódio múltiplo e resolução que não deve ser interpretada como episódio. O arquivo Java temporário foi removido.
- PASS na leitura XML e na correspondência das 40 chaves de texto com os recursos padrão e PT-BR. PASS em `git diff --check`, whitespace dos arquivos novos e conferência dos caminhos alterados. A revisão confirmou que não há diffs em `PlayerRuntimeController*`, configuração Gradle, credenciais, fontes, assinatura, versão, workflows ou OTA.
- HOLD do gate Android observado em leitura. O acesso ao caminho de `ANDROID_HOME` retornou `PermissionDenied`. A distribuição Gradle 8.13 não foi encontrada no cache padrão da conta gerenciada. A rede está restrita. Nenhuma tarefa Gradle foi iniciada.
- HOLD de homologação física. Shield/Fire, controle remoto, AutoSync, faixas realmente selecionadas, continuidade interna, primeiro frame e taxa de acerto permanecem sem medição. O filtro Cinema Inteligente cobre as entradas da tela de fontes. A transição de episódio que o player executa internamente continua usando as regras legadas. A restauração existente depende das faixas efetivamente declaradas no arquivo.
- HEAD permanece `ba20f60463eabb34727086ada027416c0e7952f1`. O patch e este registro estão na worktree. Nenhum stage ou commit foi feito porque o índice e o ref ficam fora da raiz autorizada.

### Próximo gate

Executar a partir desta worktree quando houver SDK, NDK, dependências e distribuição Gradle 8.13 acessíveis. Preparar o cache local antes do wrapper. O comando de assemble também requer a configuração de assinatura já autorizada da base. Os comandos abaixo usam a versão da base e não incluem instalação ou publicação.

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
if ($LASTEXITCODE -ne 0) { throw 'Gate de compilação AUD01 interrompido' }
```

Próximo passo verificável após o gate: smoke autorizado em Shield e Fire, incluindo teste instrumentado de persistência, fakes de fontes com atraso/falha e comparação de tempo e correção de áudio, legenda e episódio. Sem esse resultado, AUD01 permanece em HOLD para homologação.

## ML06 — Catálogo portátil preparado. Backup automático integral em HOLD

- PRECHECK 29/11/2026. Sessão 13352 encerrada com `CODEX_EXIT=0` conforme confirmação do proprietário. Worktree inicialmente limpa e única raiz de projeto gravável em `workspace-write`. `HEAD` `951175d2b760af1794bc157159059ab3b90719b9`, patch anterior `be9829e71231c80edb056f5d5e070db7c0824b72`, base publicada 1651 `2a50292d35f5c21e6b2600a55bd6816c83545d0b`. Índice e refs no repositório compartilhado externo. Regras do projeto e adendo lidos integralmente.
- O backup manual existente passa a catalogar intenção de qualidade, idioma e alternativa. A ativação, o limite Full HD e a autorização REMUX ficam no aparelho. A preferência por série associa títulos ao perfil e fica local até existir um caminho protegido com consentimento. O catálogo aplica uma lista explícita, inclusive para futuras chaves locais. O código de seleção e reprodução do AUD01 conserva o caminho existente.

| Cobertura auditada | Situação na base 1651 |
| --- | --- |
| Perfis e avatares locais | `profile_settings.profiles_json` e `profile_local_avatars`. `BackupStores.collect` percorre slots locais. Para Drive, falta provar quais perfis pertencem à autorização e capturar uma lista completa e consistente. |
| Preferências e dados de perfil | Aparência, layout, player portátil, idioma/faixas, plugins, metadados, coleções, Scout e arquivo de gosto estão no catálogo. Preferências autoritativas Nuvio/ARC ou tracker precisam de coordenação com os escritores existentes antes de uma restauração automática. |
| Biblioteca, progresso, assistidos e exclusões | `BackupHistory` inclui os seis stores, inclusive pendências com exclusões. O caminho manual retira cursores, sanitiza links e pula histórico na restauração autenticada. Lacuna de transferência integral e de confirmação de integridade do conjunto. |
| Segredos e sessões | `BackupPart.SECRETS` contém tanto configurações que podem ser portáveis (como chaves de API, links de addons e configuração de servidores) como sessões/tokens de provedores (por exemplo Trakt, Simkl e Real Debrid). Separar por autorização e tipo de credencial antes de exportar para Drive. O catálogo atual lê stores protegidos por slot e pode omitir um valor inacessível. `drive_grant`, `drive_journal_progress`, sessão Nuvio e material do Android Keystore ficam fora do catálogo. |
| Hardware, rede, cache e diagnóstico | A parte `DEVICE` é descartada por `backUp`. A auditoria ainda encontrou `automatic_quality_tier`, `quality_assessment_key` e escala de tela no store `device_ui_preferences_v2`, e `cache_size` em `torrent_settings`, todos classificados como `SETTINGS` no fluxo manual. Também é preciso aprovar o tratamento dos metadados de origem de `BackupHeader` (modelo/fabricante/SDK). A classificação manual existente desses campos foi preservada. |

- **HOLD ML06 — autorização de escopo.** `DriveSyncRuntime.binding()` exige `serverProfileId` do perfil ativo. `DriveGrantVault` guarda a autorização no slot local e o namespace atual usa conta Google, proprietário efetivo Nuvio e perfil estável. A prova do broker vincula ator e proprietário efetivo, e a admissão atual também pode aceitar um ator delegado. A prova serve para renovar OAuth, sem atestar consentimento para coletar todos os perfis ou acesso aos dados globais da caixa. Estender a opção automática atual com esse grant faria a coleta de outros escopos. Falta um contrato verificável de consentimento integral separado, com identidade autorizada, conjunto de perfis e papel do aparelho, que possa ser reaproveitado na instalação limpa.
- **HOLD ML06 — cobertura do exportador para o Drive.** O `BackupManager.backUp(pin)` grava arquivo manual, atualiza o status local e aplica retenção local. A coleta permite omissões e as revisões atuais do journal foram dimensionadas para quatro preferências. Para publicar integralmente, é preciso separar a coleta portátil estrita do efeito em Downloads, comprovar cobertura e classificar os campos acima, autenticar escopo e manifesto e confirmar a leitura remota da revisão imutável antes de marcar sucesso. A automação, a UI, o transporte, o broker e o journal já existentes seguem no caminho atual.
- **PASS** em `node --test supabase/tests/danplus-drive-auth.test.mjs`, 12 testes usando apenas HTTP simulado. O caso novo demonstra a admissão do delegado para o proprietário efetivo e a vinculação da renovação ao ator original. **PASS** em `git diff --check` do patch ML06. `BackupCatalogTest` ganhou fixtures de inclusão/exclusão e do cofre. JVM do app e Android **NÃO TESTADOS** nesta worktree, com acesso a `ANDROID_HOME` negado e gate de build reservado ao ambiente externo. O comando consolidado consta no ML07.

## ML07 — Validação do Cinema no restaurador manual. Restauração pelo Drive em HOLD

- O restaurador manual existente passou a validar as entradas portáteis do Cinema antes da escrita. Rejeita entradas com tipo, valor ou parte inválidos e slots duplicados. Em sessão autenticada, mapeia somente IDs de perfil estáveis presentes no destino, mesmo quando os slots diferem. Sem login, exige a mesma lista de perfis persistida ou o perfil 1 implícito nas duas pontas. A aplicação do Cinema ocorre após a escrita das partes selecionadas e conta uma entrada sem correspondência como falha. A restauração do Cinema sozinha não marca o perfil para publicação de preferências Nuvio. O formato manual permanece na versão existente e arquivos antigos, sem entradas Cinema, seguem o caminho anterior.
- **HOLD ML07 — descoberta e papel do aparelho.** Uma instalação nova sem `serverProfileId` fica sem `DriveSyncRuntime.binding()` e, portanto, sem sessão para descobrir a cópia. O transportador atual lista apenas o namespace de um perfil e o journal pode publicar mesmo em `Sincronizar agora`, com automático desligado. Falta um vínculo verificável da conta, dos perfis e do papel principal/receptor, independente de slots locais restaurados, incluindo uma prova de descoberta com dois clientes autorizados. A leitura incremental requer bloqueio de publicação também em operações manuais, retentativas pendentes e resolução de conflitos. Nenhum modo receptor foi ativado.
- **HOLD ML07 — aplicação integral e rollback.** Com sessão autenticada, o restaurador atual pula histórico e não aplica `profiles_json`. As escritas atravessam DataStores, preferências, arquivos e cofres com commits separados. `saveSafetyCopy()` é a cópia de contingência de logout e omite segredos. Ela não é um rollback do restaurador. `BackupRestoreChecks` protege a escrita de um arquivo e valida entradas selecionadas, mas a decodificação legada tolera omissões. O caminho remoto depende de validação estrita e mapeamento do conjunto completo, cópia recuperável antes de qualquer escrita, rollback recuperável após falha ou reinício, e política explícita para alterações locais e exclusões. A validação acrescentada nesta sessão é restrita ao Cinema no fluxo manual.
- **PASS local.** Reexecução dos 12 testes simulados do broker. Verificação em Node da correspondência entre o catálogo e a persistência das três chaves portáteis do Cinema e da exclusão das chaves técnicas e por série. Esta verificação é de código-fonte. `git diff --check` e revisão dos caminhos confirmaram o escopo do patch. Nenhuma conta, gravação remota, configuração privada ou segredo real foi acessado.
- **NÃO TESTADO.** Os casos JVM focados de restauração de Cinema, preservação de hardware, reaplicação, remoção de preferência antiga e perfis cruzados aguardam execução. SDK/NDK/Gradle 8.13 foram verificados pelo Commander no ambiente autorizado externo conforme informado pelo proprietário. Nenhum Gradle, assemble, assinatura, instalação, upload ou publicação foi iniciado nesta sessão. AUD01 permanece sem cobertura Android. Restore pelo Drive, receptor, rollback, retomada após falha e homologação Shield ↔ Fire permanecem sem teste e fora do patch ativo.

### Comandos do gate externo ML08

Quando o gate for autorizado, executar no ambiente externo já verificado, preservando a base 3.0.2/1651. A bateria inclui os casos focados do Cinema, backup local, envelope e journal. O assemble consolidado já consta no bloco ML05.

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

Após autorização específica para instalação da instrumentação em ambiente de teste, executar o caso de persistência de perfil do AUD01.

```powershell
& .\gradlew.bat :app:connectedFullDebugAndroidTest @aud01Flags `
    '-Pandroid.testInstrumentationRunnerArguments.class=com.nuvio.tv.data.local.CinemaSettingsStoreTest'
```

O patch cumulativo está disponível no diretório de trabalho, com `HEAD` em `951175d2b760af1794bc157159059ab3b90719b9`. Nenhum stage, commit ou push executado. Para concluir o aceite ML06/ML07, retomar primeiro o contrato de identidade, escopo e consentimento acima. A compilação externa pode validar o patch local sem encerrar esses HOLDs.

## ML06-R1 — Autorização e snapshot com transporte simulado

- PRECHECK 29/11/2026. `HEAD` `76fe645780390143158038091920ba35f581974f`, status inicial limpo, ancestrais `be9829e`, `951175d` e `de9054c` conferidos. `workspace-write` com uma única raiz de projeto gravável. PIDs 13352 e 10592 ausentes. Nenhuma escrita concorrente foi observada nas checagens de status. A inspeção global de linhas de comando via CIM/WMI retornou acesso negado, então a ausência de qualquer outro escritor não pôde ser verificada globalmente. Índice e refs Git fora da raiz.
- `DriveRecoveryAuthorization.kt`, `DriveRecoverySnapshot.kt` e `DriveRecoveryPublisher.kt` implementam o contrato LAB. O recibo específico é resolvido por uma autoridade injetada e conferido contra ator proprietário, conta Google estável, cliente `drive.file`, dispositivo, papel, perfis estáveis e validade. Dois dispositivos compartilham o namespace do mesmo escopo com recibos distintos, sem depender de slots locais. O transporte simulado faz criação imutável, leitura de conferência e avanço condicional da revisão anunciada. Falhas de coleta e leitura não avançam a última cópia válida. A mesma imagem não cria uma nova revisão confirmada.
- `BackupCatalog.kt` e `BackupStores.kt` compartilham a transformação do exportador manual para stores de perfil, inclusive sanitização de histórico. `PortableBackupEnvelope.kt` reutiliza o envelope AES-GCM/PBKDF2 com marcador próprio para a recuperação e autentica a revisão, o escopo e o manifesto junto com os dados. O manifesto exige cobertura de cada store do LAB em cada perfil, inclusive ausência observada. O escopo demonstrado compreende ID estável e nome, intenções portáteis do Cinema e chaves selecionadas dos seis stores de histórico, inclusive exclusões. Coleta de perfis fora do escopo, dados de caixa, segredos, sessões e hardware não fazem parte do formato LAB. A captura usa uma fonte injetada e ainda precisa de consistência comprovada no Android.
- `supabase/lab/drive-recovery-authorization.ts` é uma política local não ligada à função publicada. `danplus-drive-recovery-lab.test.mjs` exercita a política ao lado do broker existente com HTTP simulado e confirma que a renovação legada e a admissão de delegado não concedem recuperação integral. O fluxo legado permanece com a mesma API. `.gitignore` inclui as exceções nominais para a política local e o executor JVM, fora das funções publicadas.
- PASS em 33 testes Kotlin/JUnit via `node scripts/tests/drive-recovery-lab.mjs <cache Gradle modules-2/files-2.1> DriveRecoveryPublisherTest BackupCatalogTest BackupCryptoTest BackupFormatTest BackupHistoryTest PortableBackupEnvelopeTest`, com JDK 17, Kotlin 2.3.0 e kotlinx.serialization 1.9.0 em cache, sem Gradle. O app declara kotlinx.serialization 1.8.0, a verificar pelo Gradle no ML08. A execução usa o catálogo, codec, histórico, envelope e criptografia reais com declarações extraídas de três dependências Android e uma dependência de sync. A tentativa inicial com script PowerShell foi recusada pela política de execução e substituída pelo executor Node.
- PASS em 14 testes via `node --test supabase/tests/danplus-drive-auth.test.mjs supabase/tests/danplus-drive-recovery-lab.test.mjs`. A tentativa adicional com `danplus-drive-admission.test.mjs` falhou na inicialização por exigir o caminho do PGlite como argumento. O teste SQL não cobriu este lote. `git diff --check` do lote passou. Nenhum acesso remoto nem build Android.
- HOLD para integração. O gate requer emitir e revogar consentimento pela autoridade autenticada, resolver perfis pertencentes ao proprietário e verificar `permissionId` e prova do dispositivo. O canal do receptor precisa manter o bearer gravável fora do cliente e autorizar apenas descoberta/leitura. É necessário provar descoberta entre autorizações independentes do mesmo cliente `drive.file` e implementar confirmação atômica do índice de snapshots com detecção de cabeças concorrentes. Validar a cobertura e classificação de todos os dados portáteis restantes antes de chamar o produto de backup integral. O journal existente fica fora desta prova.

## ML07-R1 — Restauração e retomada com destino sintético em disco

- `DriveRecoveryReceiver.kt` descobre pela autorização do proprietário e permite consultar origem, data e perfis após o desbloqueio. A primeira aplicação exige confirmação da revisão atual e destino portátil vazio dentro do escopo. Antes da escrita, valida digest, criptografia, versão, origem autorizada, escopo, manifesto, tipos e conteúdo aceito no LAB. `DriveRecoveryAuthorization.kt`, `DriveRecoverySnapshot.kt` e `PortableBackupEnvelope.kt` reforçam o vínculo ao publicador designado e rejeitam conteúdo fora do contrato. As fixtures incluem biblioteca, progresso, assistidos e pendências de exclusão. Links remanescentes e campos sensíveis dentro do histórico são recusados pelo formato LAB.
- O receptor recebe apenas a interface de leitura. `DriveRecoveryPublisherTest.kt` e `DriveRecoveryReceiverTest.kt` verificam o bloqueio de criação, confirmação e retentativa com recibo de receptor, inclusive se ele chamar a entrada de publicação. Duas candidatas imutáveis concorrentes não podem virar cabeça confirmada ao mesmo tempo no fake. O journal legado e suas entradas de UI não foram ligados ao modo receptor nesta sessão.
- A aplicação escreve só registros portáteis alterados, com imagem anterior persistida antes da primeira escrita e checkpoint confirmado em conjunto com a remoção do registro de recuperação no destino simulado. A recuperação local independe de login. As fixtures preservam hardware e perfis fora do escopo. Reabertura do estado em instância nova após interrupção simulada recupera a revisão anterior. O teste inclui nova falha durante o rollback e repetição bem-sucedida. Aplicação repetida é idempotente. Edição local, confirmação obsoleta e revisão intermediária perdida bloqueiam a atualização automática no LAB.
- PASS em 41 testes Kotlin/JVM via `node scripts/tests/drive-recovery-lab.mjs <cache Gradle modules-2/files-2.1>` e PASS em 14 testes Node via `node --test supabase/tests/danplus-drive-auth.test.mjs supabase/tests/danplus-drive-recovery-lab.test.mjs`. São 12 casos JVM de recuperação, 29 de regressão e 14 casos Node com mocks. Os arquivos temporários do executor foram removidos. O teste de admissão SQL citado em ML06-R1 continua sem resultado. Nenhum Gradle, APK, upload ou restore real, conta real, mudança de produção ou operação de escrita no Git. HEAD `76fe645780390143158038091920ba35f581974f`.
- **HOLD de entrega. Próximo gate ML08**, no Commander autorizado, revisar o patch e executar `:app:testFullReleaseUnitTest --offline --tests 'com.nuvio.tv.core.backup.*'` com as flags consolidadas acima. O gate de integração seguinte precisa provar coleta consistente e cobertura do catálogo no Android, mapeamento estável para slots, exclusão mútua com os demais escritores no startup e journal de reversão protegido no Android. Também precisa provar que o receptor não recebe credencial gravável nem dispara publicação indireta pelo journal, por ações manuais ou por filas de histórico. O broker de consentimento, o canal somente leitura, a descoberta real e a confirmação remota exigem o gate separado descrito em ML06-R1. Shield/Fire, recuperação real do Drive e homologação Android seguem **NÃO TESTADOS**.

## ML08-R1 - Gate Android iniciado
- Gradle PID 6400 encerrou com exit 1: compileFullReleaseKotlin, PortableBackupEnvelope.kt:43, JSONObject.keySet indisponivel na API Android. Nenhum teste executado neste gate.
- Patch minimo: keys().asSequence().toSet(), mantendo a validacao de conjunto exato. Reteste pendente. Commit LAB 2e0b69e preservado. Integracao real Drive permanece HOLD. Nenhum APK, deploy ou conta real.

## ML08-R2 - Compatibilidade dos testes JVM
- PID 18296 exit 1. Kotlin e Java do app compilaram; compileFullReleaseUnitTestKotlin falhou em DriveRecoveryReceiverTest.kt:305 (Files.readString indisponivel). Nenhuma suite executada.
- Patch minimo apenas na fixture: path.toFile().readText(Charsets.UTF_8), mantendo a leitura e a codificacao. Commit fca8520 preservado. Reteste pendente; integracao real ML09 ainda HOLD. Sem APK ou deploy.

## ML08-R2 - PASS
- PID 3772 exit 0, BUILD SUCCESSFUL 4m32s. Verificados 27 XML, 182 testes, 0 falhas, 0 erros, 0 skipped. HEAD 7dae182. Sem APK, instrumentacao ou Drive real. Proximo ML09 conforme docs/danplus/AUD01_ML09_INTEGRACAO_DRIVE_20261129.md.

## ML09 — PRECHECK e patch LAB

- HEAD `af684cc9059a9ff9241169f84ca3d59536c75fc1`, status inicial limpo e `workspace-write` com uma única raiz de projeto gravável. PID 3772 ausente. Nenhum escritor foi observado no status ou na consulta de processos Java/Gradle. A inspeção global de linhas de comando não obteve evidência adicional. Índice e refs externos à worktree.
- Backend em `supabase/lab/drive-recovery-service.ts`, com índice e rollback SQL fora das migrations publicáveis. O serviço usa autorização específica, assinatura de dispositivo, `permissionId` obtido no servidor, verificação do escopo de perfis e leitura por índice transacional. O índice só avança após conferir o arquivo imutável. Credenciais Drive ficam dentro da fronteira do backend.
- Android em `AndroidDriveRecoveryLocal.kt`, `DriveRecoveryLocalState.kt`, `AndroidDriveRecoveryDeviceProof.kt` e `DriveRecoveryHttp.kt`. Adaptadores para o formato LAB existente usam IDs estáveis, DataStore, Keystore e envelope já aprovado. A aplicação exige perfis preprovisionados e uma janela exclusiva de manutenção. O app permanece sem conexão desses adaptadores ao fluxo ativo.

### ML09 — Evidências e cobertura

- **PASS JVM local** em 46 testes JUnit pelo executor abaixo, incluindo 5 casos novos. Requisições Android foram verificadas em interceptor OkHttp, com assinatura RSA em JDK, troca de sessão, regras de papel e detecção de digest incorreto. A prova de restauração usa destino sintético em disco e cobre reabertura após interrupção, segunda falha durante rollback, idempotência, dados locais e mudança da cabeça durante a aplicação. O codec do estado protegido valida o mapa estável de slots e a imagem anterior. O executor usa OkHttp JVM 5.3.2 e kotlinx.serialization 1.9.0 em cache. O gate do app com SDK continua necessário para compilar os adaptadores de plataforma e validar Android Keystore e DataStore em execução.
- **PASS backend local** em 17 testes Node, com 1 teste SQL ignorado por falta de PGlite local. O contrato usa HTTP em loopback e Google simulado. Duas autorizações distintas descobrem a mesma cabeça pela API. O mock exige o token do publicador para acessar conteúdo pelo ID indexado. A aprovação explícita é vinculada à instalação, ao proprietário, ao `permissionId`, à finalidade, ao papel e aos perfis e consumida uma vez. Casos negativos incluem delegado, chave de dispositivo errada, replay, escopo removido, troca de recibo, envelope em plaintext e revogação inclusive sem grant Google. Duas confirmações concorrentes produziram um sucesso e um conflito. Falha de leitura de conferência preservou a cabeça anterior.
- O formato LAB cobre ID estável, nome, três intenções portáteis do Cinema e chaves enumeradas dos seis stores de biblioteca, progresso, assistidos e pendências, inclusive exclusões. Locks e slots preservam o isolamento do conjunto. A validação de histórico usa campos permitidos e rejeita links restantes e estruturas desconhecidas. Avatares, demais preferências e addons constam do inventário ML06 e continuam fora deste snapshot. Segredos potencialmente portáteis exigem classificação e consentimento próprios. Sessões, tokens de provedores, cache, hardware, grants e chaves Keystore ficam fora da cópia.
- Revisão de `git diff --check` e arquivos novos concluída. HEAD `af684cc9059a9ff9241169f84ca3d59536c75fc1`. Acesso ao SDK negado neste ambiente. O resultado ML08-R2 de 182/182 é a evidência da base. Nenhuma operação de escrita no Git, tarefa Gradle, APK, chamada externa, credencial real ou operação de produção nesta sessão.

### ML09 — HOLD e gate de dois dispositivos

1. No Commander, rodar apenas o gate JVM focado abaixo. Validar a migration, privilégios e rollback no PGlite descartável usando um runtime local já disponível. O índice usa lock transacional por proprietário e descobre por ID registrado. A corrida observada foi no mock e a compatibilidade real do `drive.file` com acesso por ID usando o grant do publicador continua pendente.
2. No LAB, ligar `authenticate` à sessão e ao proprietário efetivo verificados pelo broker. Ligar `ownedProfiles` ao cadastro autoritativo e parear a chave pública do Android com o proprietário durante a confirmação explícita. A troca e renovação Google da finalidade LAB precisam de armazenamento no servidor e prova com dois grants independentes. O portal chama `recordDriveRecoveryApproval` somente após a interação autenticada do proprietário. Usar a API de descoberta/leitura para o receptor, inclusive antes de existir perfil local, e verificar que nenhuma resposta entrega credencial Google.
3. Integrar a janela exclusiva de manutenção aos escritores de perfil, preferências, backup manual, `StartupSyncService`, journal e serviços de histórico. Chamar `recoverInterruptedDriveRestore` antes de habilitá-los. O modo receptor precisa bloquear publicação automática, manual, retry, resolução de conflito e drenagem de filas mesmo após reinício. O adaptador atual exige esse contrato e permanece desligado até que a integração demonstre o bloqueio.
4. Em A, preparar dois perfis e dados sintéticos, incluindo exclusões e uma preferência técnica local. Em B limpo, usar autorização distinta, descobrir e visualizar a mesma revisão, provisionar os mesmos IDs estáveis em slots diferentes e confirmar a cópia atual antes da escrita. Repetir com PIN incorreto, revisão vencida, edição local, grant revogado e interrupção após a primeira escrita. Após reinício, verificar reversão antes de qualquer escritor, reaplicação idempotente, preservação dos dados fora do escopo e contadores de publicação e drenagem zerados no receptor. Liberação integral depende de cobrir o inventário restante e de homologação autorizada em Shield e Fire.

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

### AUD01 Cinema — gate dedicado

- `PlayerRuntimeControllerStreams.kt` usa `selectEpisodeAutoPlayStream` para a lista de episódios e três caminhos distintos na pré-busca do próximo episódio, incluindo Binge Group e filename. `PlayerRuntimeControllerErrorRecovery.kt` usa `nextFailoverSource` com heurísticas legadas. O handoff de `PlayerViewModel.kt` recebe idioma/faixa e o seletor pré-player também exige identidade de episódio, política do perfil e escopo das fontes. Uma troca isolada de seletor deixaria caminhos internos ativos com critérios diferentes. O runtime segue sem patch.
- O gate dedicado deve propagar a intenção Cinema e a revisão do perfil para os ramos internos, aplicar o mesmo filtro de elegibilidade antes de qualquer ranking ou failover e testar, no mesmo player, episódio errado, Binge Group inelegível, timeout, fonte que falha, troca de perfil e caminhos manual e desativado. Continuidade interna AUD01 e smoke físico seguem **NÃO TESTADOS**.

## ML09.3 - PASS
- PID 276 exit 0, BUILD SUCCESSFUL 3m32s, 29 XML, 187 testes, 0 falhas, 0 erros, 0 skipped. HEAD 97e5ac1. Adaptadores compilados, ativacao Drive e smoke fisico NAO TESTADOS. SQL PGlite pendente. Proxima missao ML09.4 e ML10 conforme docs/danplus/AUD01_ML094_ML10_MEGALOTE_20261129.md.

## ML09.4 — HOLD de ativação Drive

- PRECHECK em `e733b278ba6df427e761e47b345e2de63b0608a5`, status limpo e `workspace-write` na raiz solicitada. PID 276 ausente e nenhum processo Java/Git observado na checagem inicial. Esta sessão é o único escritor autorizado. CIM retornou acesso negado para a inspeção global de linhas de comando.
- No LAB, um aparelho receptor deve ser distinto do publicador designado. A transação do proprietário recusa papéis simultâneos na mesma instalação, inclusive em escopos diferentes. A revogação pelo proprietário invalida recibos e aprovações ainda pendentes na mesma transação. O cliente Kotlin também recusa um recibo receptor para o próprio publicador. O LAB reutiliza a autoridade, o índice e o transporte existentes.
- **PASS local** em 18 testes Node de broker, política e serviço com HTTP simulado. Cobrem descoberta, leitura, comprovante de dispositivo, retry, concorrência, revogação e recusa de criação/confirmação por receptor. `git diff --check` passou no marco. SQL/rollback **NÃO TESTADOS**. PGlite não foi resolvido nos caminhos locais consultados.
- **PASS local** em 15 testes JVM nas suítes `DriveRecoveryPublisherTest`, `DriveRecoveryReceiverTest` e `DriveRecoveryHttpTest`, pelo executor Node/Kotlin do repositório usando o cache local. A primeira rodada falhou porque a fixture HTTP usava a identidade receptora como publicadora. A fixture corrigida passou na reexecução.
- **HOLD autoridade Android.** O endpoint LAB depende de autenticação do proprietário efetivo, cadastro da chave de instalação e OAuth retido no servidor. O broker legado e `DriveSyncRuntime.binding()` continuam vinculados a grant/slot de perfil e admitem outro contrato de ator. Falta conectar a autoridade de pareamento com fonte de perfis estáveis, emissão/revogação e API de leitura do receptor. Segue pendente provar o acesso Drive com autorizações independentes.
- **HOLD restauração integral e receptor no app.** O destino Android ainda recebe uma janela de manutenção sem provedor comum. `StartupSyncService` instala um observador no construtor, o journal expõe `syncNow` e resolução de conflito, e perfis, backup manual, preferências e filas de histórico têm entradas próprias. Um mutex só no restaurador deixaria escritores e drenagens ativos durante restore/rollback. A ativação segue fechada, sem expor o papel receptor. O formato LAB segue restrito a nomes/IDs estáveis, intenções Cinema e histórico selecionado, inclusive exclusões. Avatares, preferências e addons restantes, consentimento separado para segredos portáteis, provisionamento dos slots e recuperação de todos os stores antes dos escritores continuam sem cobertura integral.
- Próximo gate Drive. Primeiro validar SQL e rollback no PGlite local quando disponível. No LAB de dois clientes, substituir os provedores sintéticos de autoridade e validar a janela compartilhada e o recovery de startup com falha após a primeira escrita. Demonstrar zero publicação pelo journal, manual, retries, conflitos e filas, inclusive após reinício. A habilitação depende dessas evidências e do catálogo portátil completo.

## ML10 — Continuidade Cinema no player existente

- A navegação leva a intenção de idioma e a revisão de seleção do perfil. A lista de episódios, o próximo episódio, os atalhos de Binge Group e filename e o failover usam `CinemaSelection` para aplicar escopo, identidade, idioma e compatibilidade. O próximo episódio reaproveita a sessão de busca do repositório, vinculada ao perfil, episódio e configuração das fontes. O lookahead Cinema prepara a lista bruta. A resolução antecipada do vencedor legado, inclusive para miniaturas, fica fora desse caminho.
- A seleção automática é invalidada por mudança da revisão, inclusive em uma ida e volta ao mesmo perfil. No failover, as regras existentes de janela, posição, mesmo addon, URLs e arquivos já tentados continuam valendo. A troca revalida episódio e faixas após a resolução. O áudio, a legenda embutida ou o sidecar são aplicados pelo carregamento de faixas existente como preferência de reprodução. Escolher uma fonte manualmente volta às preferências persistidas.
- A política `AUTOMATIC` admite outro idioma elegível após a busca sem fonte preferida e mostra um aviso. No fluxo interno, `ASK` e `MANUAL` abrem a lista de fontes existente quando não há opção preferida. A reprodução de uma alternativa passa pela escolha do usuário nesse caso. O modo desligado usa o seletor legado.
- **PASS local** em 145 testes JVM de oito suítes via Kotlin 2.3.0 e JUnit, com classes e dependências da base em cache. Suítes `CinemaSelectionTest`, `StreamAutoPlaySelectorTest`, `FilenameEpisodeMatcherTest`, `NextEpisodeSourceTest`, `SourceFailoverSelectionTest`, `PlayerNextEpisodeRulesTest`, `StreamPrefetchCapTest` e `StreamSearchSessionCacheTest`. Os três casos ML10 verificam episódio/arquivo incorreto nas listas reaproveitadas, elegibilidade em Binge Group, fallback e confirmação do áudio e sidecar, e invalidação da intenção na troca de perfil. As primeiras tentativas JVM precisaram de correções no classpath local.
- Validação local inclui compilação direta dos Kotlin alterados do ML10 com dependências cacheadas, `android.jar` de testes e símbolos de recursos em fixture, além de leitura dos XML padrão e PT-BR e `git diff --check`. `ANDROID_HOME` retornou acesso negado. O gate Gradle consolidado, os fluxos completos da UI sob timeout e cancelamento e as faixas reais no Shield/Fire continuam **NÃO TESTADOS** neste marco. HEAD permanece `e733b278ba6df427e761e47b345e2de63b0608a5`, sem stage ou commit.
- Próximo gate Cinema. Commander executa `:app:testFullReleaseUnitTest --offline` com as flags consolidadas da base 1651. No gate físico separado, verificar início e troca de episódio, Binge inelegível, cancelamento durante busca/contagem, troca de perfil, failover e posição, dublado/legendado com sidecar, modo desligado e controles manuais. Os 187 testes do ML09.3 são evidência anterior ao patch cumulativo.

## ML15/ML16 - 3.1.0 (HOLD release)
PID 7336 exit 0; 33 JVM + 3 Node relatados PASS. Leia docs/danplus/CHECKPOINT_ML15_BACKUP_ONLINE_20261129.md e docs/danplus/AUD01_ML15_ML16_ARC4_AUDITORIA_20261129.md. Rollback duravel, paridade catalogo, ML16 e homologacao real pendentes. Preservar branch 2d95c3f e APKs 1652; nao iniciar novo Codex sem autorizacao do complemento, nao publicar.

## 3.1.0 - ML16, economia maxima
46 JVM PASS, 42 Kotlin isolados compilados, 48 XML PASS. Codex encerrado intencionalmente. Leia docs/danplus/CHECKPOINT_ML16_RESIDUAL_3_1_0.md. Gate 1653 LAB candidato, release HOLD. Sem novos agentes pagos.

## 30/11/2026 — Configurador Nativo R1 — retomada
- HEAD de5e2ae280c981b8f562eb5b69a95d7273640744; branch feat/source-configurator-r1-20261130; branch regressão feat/nuvio-subtitle-r1-20261130 preservada.
- Commander Hotmail DaN online. Operação antiga 99524cd8-07c9-4522-a29b-89d5191f0854 not_found duas vezes; arquivos ausentes na consulta. Nova escrita exclusiva CreateNew confirmada: PlaybackLanguageChoice.kt e PlaybackLanguageChoiceTest.kt (6 testes novos NÃO TESTADOS).
- Regressão anterior conferida: 1209 XML, 9832 testes, 9820 PASS, 12 skipped, 0 falhas/erros e log BUILD SUCCESSFUL. Não repetida.
- Auditoria: Regex/Binge bypass, rank nativo não usa todos requisitos Direct Debrid, metadados externos não comprovam ausência de legenda embutida; DEFAULT deve preservar comportamento. Avaliação dispõe de snapshot por perfil.
- Gradle 8388/9168 identificado em D:/NuvioHTPC-Brasil; não interromper. Codex autenticado, workspace-write, raciocínio alto, exclusivamente patch/revisão, sem Gradle. Log source-configurator-r1-codex.jsonl em evidências. Consultar processo/log antes de outro escritor. Build/testes/smoke pendentes; sem OTA.
## 30/11/2026 — Configurador R1 — retomada sem Codex
- Codex 10488/18300 encerrou EXIT=1 por limite de utilização; 47 arquivos no patch incompleto. Nenhum crédito novo.
- Snapshot verificado SHA-256 dos 47 arquivos em D:/APK/Evidencias/DanPlus_1655_1657_NuvioSubtitle/source-configurator-r1-interrupted-snapshot; MANIFEST.json.
- Gate focado 01 PID 10648: FAIL compilação Kotlin (sintaxe Home/Detalhes e inferência buildSet HDR), nenhum teste executado. Log source-configurator-r1-focused-01.log, exit 1.
- Patch mínimo confirmado: HomeScreen, MetaDetailsScreen, AssessmentDeviceFacts e DirectDebridStreamFilter (remoção de título sem distinção de caixa e padrões duplicados). Adicionados PlaybackLanguageSelectionIntegrationTest (6 testes) e AssessmentSourcePlanTest (5 testes). Junto dos seis originais: 17 testes novos, ainda NÃO TESTADOS.
- git diff --check PASS; sem commit, assemble, APK, instalação ou OTA. Próxima ação: consultar gate focado 02 e corrigir apenas falhas reais. Nunca iniciar outro Gradle/escritor concorrente.
## 30/11/2026 — R1 gate focado 02 aprovado / propostas R2
- Gate PID 9440, Gradle EXIT=0, BUILD SUCCESSFUL in 10m4s; 21 XML, 200 testes PASS, 0 falhas/erros/skips, incluidos 17 novos (6+6+5). Evidencias XML preservadas em source-configurator-r1-focused-02-xml. Nao equivale a regressao integral nem APK/smoke.
- git diff --check PASS; base HEAD de5e2ae; sem commit/OTA. Propostas abaixo sao planejamento, nao implementadas.
- R2 candidato: selecionar 1+ addons confiaveis por perfil/idioma, pela identidade instalada, opt-in, ordem nativa. Metadados explicitos incompatíveis prevalecem; desconhecido pode usar confianca consentida e confirmar faixas reais. Sem deduzir idioma de bandeira isolada. Preservar regras de grupos/regex e fallback manual.
- AIOStreams release latest v2.38.1 (14/11/2026), docs/main e parser streamExpression.ts confirmam audioTracks/subtitleTracks/mediaInfoQuality/mediaInfoSource, RemuxDB e formatter. Verificar tag fixada e contrato real Nexus antes de patch, sem ler ou registrar tokens/URLs privadas. Usar metadados separados por tipo e origem; PT-BR depois pt; legendas embutidas antes externas; REMUX sem info continua elegivel. Grupos preferencias, nao prova.
- R2 candidato: aproveitar teste nativo imagem/som e evidencias por dispositivo/rota HDMI, passthrough por codec, sem novo motor de teste. Reavaliar diante de mudanca de rota; desconhecido preserva preferencia.
- R2 candidato: validar binge, proximo episodio, troca manual de fonte, sessao/perfil; preservar ordem e fonte nativas quando compativeis.
- R2 candidato: homologacao visual real Shield/Fire, captura D-pad/foco/Voltar; sem aprovar por mockup ou build.
- Proxima decisao: manter R1 como checkpoint aprovado de testes focados, auditar contrato real Nexus e decidir escopo R2 antes do unico gate de APK. Sem nova compra de Codex. Sem implementacao R2 nesta consulta.
## Gate APK R1 — escopo congelado
- Propostas R2 adiadas; nao duplicar filtros, ordenacao, maratona ou metadados. Nenhum patch R2.
- Candidato local 3.1.5/1658 escolhido para ultrapassar 1657; APKs preservados 1653 confirmados por hash; ADB sem dispositivos conectados nesta consulta, versao instalada atual nao conferida.
- Gate reutiliza script de assinatura validado, regressao integral da nova base, Shield arm64 e Fire armv7 sequenciais. Sem OTA, sem instalacao automatica. Build e smoke pendentes.