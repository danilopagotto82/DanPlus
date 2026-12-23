# AUDITORIA ATUAL — DANPLUS 4.0
Data: 2026-12-11
Status: AUDITORIA PARCIAL CONCLUÍDA; BUILD EM HOLD ATÉ RESOLVER CREDENCIAIS OBRIGATÓRIAS.
## 1. Estado e preservação
Worktree: D:/APK/Worktrees/DanPlus_4_0_Fase1_20261202
Base: R16.92; 41/41 PASS históricos; snapshot original de 85 arquivos; baseline histórico de 405 modificações rastreadas; 5.527 caminhos comparados.
Delta SIMKL: 15 arquivos; 15/15 hashes atuais conferem com o checkpoint final. Um arquivo já pertencia às modificações preexistentes; delta líquido de 14 modificações rastreadas.
Revisão estática do relatório: PASS. git diff --check: PASS no relatório, com avisos LF/CRLF sem erro de saída.
Gradle, testes JVM/instrumentados, autenticação real e sincronização remota: NÃO TESTADOS / HOLD.
Nenhum patch SIMKL foi repetido. Nenhuma alteração de código, local.properties ou perfil foi feita nesta auditoria.
## 2. SIMKL
BuildConfig.SIMKL_CLIENT_ID já existe e lê a propriedade local.
A leitura direta confirmou SIMKL_CLIENT_ID vazio em local.properties; local.dev.properties não contém a propriedade. Uma busca ampla anterior produziu falso positivo por atravessar quebras de linha; foi descartada.
O Client ID será compilado no APK; não será digitado na TV. A autenticação da conta continua pelo fluxo PIN do Simkl.
Próximo passo: usuário obter o Client ID oficial; inserir somente em local.properties, ignorado pelo Git; validar e só então executar uma única rodada Gradle offline, sem gerar APK.
## 3. Inventário de credenciais
TMDB API Key — RECUPERADA: presente em local.properties. Build privado inclui a chave; publicDistribution é falso por padrão e, quando ativado, a chave é omitida.
Trakt Client ID — RECUPERADA: presente em local.properties. Token OAuth é runtime e não entra no backup.
WeTrakr Client ID — RECUPERADA: presente em local.dev.properties; defaultConfig resolve dev/local. Sessão OAuth não é exportada.
SIMKL Client ID — AUSENTE / BLOQUEADOR SIMKL: campo BuildConfig pronto; local.properties vazio; local.dev.properties sem valor. Obter ID oficial.
MDBList Client ID — AUSENTE / PENDENTE: necessário para fluxo OAuth. MDBList API Key é credencial runtime separada e pode estar no backup criptografado.
TVDB API Key — AUSENTE / OPCIONAL: usada pelo cliente de calendário TVDB; não bloqueia as demais integrações.
Premiumize Client ID — AUSENTE / OPCIONAL: o código oferece modo API Key quando o Client ID não está configurado.
Reports Signing Key — AUSENTE / OPCIONAL: endpoint oficial D12 usa URL + DANPLUS_REPORTS_ANON_KEY. Signing key só é necessária para endpoint customizado. Não gerar chave sem par servidor-cliente confirmado.
YouTube Innertube fallback — AUSENTE / OPCIONAL: fallback; não classificar como dependência obrigatória de compilação.
NUVIO_SUPABASE_URL e NUVIO_SUPABASE_ANON_KEY: presentes em configurações locais; chave pública.
DANPLUS_D12_SUPABASE_URL/KEY: presentes; host e chave da worktree atual correspondem ao projeto DANPLUS-SHIELD-STAGING.
DANPLUS_INDICATIONS_SUPABASE_URL/KEY: presentes; correspondem ao projeto de staging e à função dedicada nuvio-indications. Não copiar endpoints antigos.
DANPLUS_REPORTS_ANON_KEY: presente e corresponde à chave pública ativa.
Configurações antigas em worktrees têm dois valores distintos para D12 URL/KEY. A configuração atual foi cruzada com o projeto ativo; não copiar o valor antigo divergente.
## 4. Supabase, Google Drive e backend
Funções observadas ativas em staging: danplus-drive-auth, danplus-reports, danplus-report-account, nuvio-indications e tv-logins-exchange.
danplus-drive-auth espera GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET, DANPLUS_DRIVE_TICKET_SECRET, DANPLUS_DRIVE_ALLOWED_OWNERS, SUPABASE_URL e SUPABASE_SERVICE_ROLE_KEY. Valores de secrets do Supabase não são legíveis pela conexão disponível; presença efetiva não comprovada. OAuth real NÃO TESTADO.
SUPABASE_SERVICE_ROLE_KEY, Google Client Secret e Drive Ticket Secret são backend-only; não copiar para BuildConfig/APK.
A função LAB danplus-online-backup tem fallback de publishable key diferente do NUVIO_SUPABASE_ANON_KEY local. Pode existir override por secret de ambiente; não há evidência suficiente para afirmar falha em produção ou alterar o fallback. Manter HOLD até confirmação do ambiente.
A API/connector GitHub recusou o endpoint Actions secrets; presença de secrets/variables não verificada. Valores não foram solicitados nem expostos.
## 5. Runtime por perfil e OAuth
Torbox, Real-Debrid, AllDebrid, Premiumize API Key e MDBList API Key são credenciais runtime por perfil; parte da allowlist pode estar no bloco criptografado dos backups. Valores não foram lidos.
Sessões OAuth de Trakt, Simkl, WeTrakr e MDBList, além do store real_debrid_tokens, são excluídas pelo catálogo de backup. Se o perfil for reinstalado sem dados locais, será necessária nova autenticação.
Chaves de IA ficam em scout_ask_keys, store local-only; não são exportadas pelo backup. Nenhum segredo de IA foi lido. Recuperação exige reentrada pelo cofre do app ou fluxo autorizado equivalente.
## 6. Backup da Shield, Google Drive, C: e F:
ADB Shield: 192.168.0.3:5555. Pacote com.danplus.shield, versão 3.2.1, versionCode 1660.
Oito backups foram copiados sem decriptação para D:/APK/Evidencias/DanPlus_Backup_Inspection_20261211. Hashes locais comparados aos originais: 8/8 correspondentes.
Melhor candidato para chaves runtime: Arc backup 2026-12-01 0942.json, com seção secrets criptografada. Arc backup 2026-12-01 1804.json é posterior, mas não contém seção secrets. Arc backup 2026-11-26 1908 (1).json também tem seção secrets. Arquivos de 28/11 e 29/11 são envelopes totalmente criptografados.
A criptografia usa PBKDF2-SHA256/AES-GCM. Nenhum PIN foi solicitado; nenhum segredo foi decriptado ou exibido. A restauração seletiva ainda precisa ser confirmada; não restaurar o backup inteiro sem preservar o estado atual.
O catálogo do backup exclui stores de sessão OAuth, real_debrid_tokens e scout_ask_keys. O backup não recupera Client IDs de compilação ausentes das configurações.
A sincronização Google Drive do código atual cobre quatro preferências. O snapshot DriveRecovery LAB tem whitelist limitada de configurações/histórico; não é backup integral de credenciais.
OnlineBackupClient usa o backend Nuvio (api.nuvio.tv), não Google Drive. DANPLUS_ONLINE_BACKUP e DANPLUS_DEVICE_BACKUP são falsos por padrão, salvo propriedades Gradle explícitas. Flags do APK instalado 3.2.1 não foram inspecionados.
A pasta visível Meu Drive/Nuvio contém imagens; não foi localizado arquivo Arc backup completo no Drive pesquisável.
C: contém cópia de recuperação da assinatura Shield: danplus-shield-release-v2.p12, certificado .cer e debug.keystore em C:/Users/danil/AppData/Local/DanPlus/Recuperacao_20261209. O caminho antigo de assinatura não existe; não substituir nem regenerar a chave.
F: contém arquivos privados criptografados 03_ANDROID_CONFIGURACAO_PRIVADA_20261124_110149.7z, P_247_Nuvio_20261124_115127.7z e DanPlus_Assinaturas_AES256_20261209.7z. Conteúdo não listado sem senha; nenhum arquivo foi extraído.
O backup completo F:/DANPLUS_RECUPERACAO_20261209 não teve integridade revalidada nesta auditoria; não há veredito atual sobre esse conjunto.
A mensagem Conexão interrompida. Aguardando a resposta completa não foi encontrada nos artefatos consultados. A causa permanece desconhecida; não é evidência de corrupção.
## 7. Limites da auditoria
Foi concluído inventário direcionado de 25 arquivos de configuração raiz em worktrees/evidências e cruzamento de 11 configurações locais.
A busca recursiva integral de todos os arquivos de D:/APK foi interrompida por lentidão sem saída; não declarar inventário integral de todos os arquivos/arquivos criptografados.
Nenhum valor de GitHub Actions, secrets backend Supabase, DPAPI ou perfil protegido foi extraído.
## 8. Veredito e próximos passos
Integridade estática do delta SIMKL: PASS. Correspondência das chaves públicas Supabase/D12/Indications: PASS.
SIMKL Client ID: HOLD / AUSENTE. MDBList OAuth Client ID: PENDENTE.
TVDB, Premiumize Client ID e Reports Signing Key: opcionais conforme os fluxos descritos.
Backup runtime: candidato encontrado, não restaurado; restauração seletiva não testada.
Gradle/build/testes funcionais/autenticação/sync real: NÃO TESTADOS.
Próxima ação: obter SIMKL Client ID oficial e, se desejar OAuth MDBList, obter também MDBList Client ID. Configurar somente em local.properties. Depois executar uma única rodada Gradle offline consolidada de compilação/testes, sem assemble APK, OTA, publicação ou produção.
Proibido: gerar IDs/chaves aleatórias para serviços que exigem correspondência; copiar endpoints antigos; expor/decriptar secrets de perfis; alterar secrets backend sem confirmar par servidor-cliente; restaurar backup inteiro sem seleção/rollback; descartar alterações preexistentes.
