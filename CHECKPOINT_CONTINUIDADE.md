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
