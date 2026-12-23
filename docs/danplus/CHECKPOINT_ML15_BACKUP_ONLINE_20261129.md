# ML15 · Backup manual online

O patch está na branch `feat/danplus-online-backup-manual-20261129`, sobre `d75b60e50398a022ca99bf129dda1a1f40f20ab2`. A referência anterior permanece em `2d95c3f01332d829aff16c2ce528e94e9427ae32`. O checkpoint externo ML14 R1 contém os 317 testes Gradle, a fixture HTTPS, o SQL anterior e a conferência dos APKs 1652. Essas evidências pertencem ao ML14.

## Contrato

- A flag `-PdanplusOnlineBackup=true` habilita os dois botões. O alvo fixo é `https://thqbxidirbqvbtbfaudc.supabase.co/functions/v1/danplus-online-backup`. A data exibida vem do banco. A tela oferece a revisão atual e a anterior para restauração.
- O app usa a sessão DanPlus/Nuvio. A função consulta `auth/v1/user` e `get_sync_owner` no host oficial a cada operação. Só o ator autenticado, não anônimo e igual ao proprietário efetivo, passa. A configuração `verify_jwt = false` fica no diretório dedicado da função LAB.
- As duas revisões por dono têm até **2 MiB cifrados cada**. Esse é o limite da aplicação para manter as requisições com tamanho finito. O SQL guarda o SHA-256 e a data de gravação, confirma o conteúdo sob a trava transacional e faz a troca por CAS. O esquema privado e as permissões restringem leitura e escrita à Edge Function via `service_role`. O projeto de produção e os diretórios comuns de migração e funções ficam fora do deploy.
- O JSON é montado em memória. O PIN de 12 a 16 dígitos fica no aparelho. A seleção explícita inclui Seekr, Scout Ask, TMDB, MDBList API, TorBox, Premiumize, AllDebrid, Real-Debrid API privada, AniSkip, o Client ID manual do WeTrakr e URLs de addons. Os cofres Android recifram e conferem a chave no destino. Seekr, TMDB e o Client ID manual usam o slot global do app. Scout Ask usa o perfil. As sessões OAuth, incluindo o valor `rd-device|` no próprio campo de Real-Debrid, ficam de fora. A restauração protege uma sessão Real-Debrid já presente quando esse campo entraria em conflito.
- A restauração exige perfis já recebidos pelo login normal e correspondência inequívoca dos identificadores remotos. Aplica somente os campos presentes. A lista dos perfis e o histórico elegível estão no envelope. A lista continua sob autoridade do Nuvio e a restauração online deixa histórico, biblioteca e filas de envio sob o fluxo já existente. Preferências e credenciais que já pertencem à sincronização do Nuvio continuam sujeitas às regras desse fluxo após reabrir o app.
- O rollback local guarda os valores anteriores em memória e os repõe em ordem inversa em caso de falha, sem apagar valores ausentes do backup. A confirmação de sucesso exige todas as escritas. Uma falha no próprio rollback tem mensagem específica. A compensação em memória depende do processo continuar vivo.

## Verificação local

```powershell
$env:DANPLUS_PGLITE_ENTRY = 'D:/APK/Evidencias/DanPlus_AUD01_ML13_20261129/pglite-0.3.14/package/dist/index.js'
node --test supabase/tests/danplus-online-backup.test.mjs
node scripts/tests/drive-recovery-lab.mjs 'C:/Users/DaN/.gradle/caches/modules-2/files-2.1' OnlineBackupDocumentTest BackupCatalogTest BackupFormatTest PortableBackupEnvelopeTest
git diff --check
```

- **3 testes Node passaram**, incluindo o PGlite 0.3.14 descartável com SQL, permissões, reversão, isolamento, concorrência por CAS e leitura da revisão anterior. O teste concorrente usa duas requisições de fixture contra o mesmo banco local.
- **20 testes JVM passaram** no executor acima. Cobrem envelope, PIN, corrupção, opt-in, exclusões, mapeamento, catálogo e leitura de arquivo manual legado.
- **33 testes JVM passaram** na execução final, incluindo os mesmos 20 e mais 13 de `BackupRestoreChecksTest`. Foram usados `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler @.ml15-kotlin.args` e `java @.ml15-test.args` com `JUnitCore` 4.13.2, cache Android e Compose, classes da base e símbolos de recursos de fixture. Os arquivos de argumentos temporários foram removidos. A mesma compilação conferiu o Kotlin Android alterado do backup, perfil, serviços e UI. Os XML padrão e PT-BR têm os mesmos nomes e passaram na leitura. Hilt e a instrumentação Android seguem para o gate.
- A função hospedada, a recuperação real em instalação limpa e a recifragem com Android Keystore no aparelho seguem pendentes. Nenhum deploy, build de APK ou execução da suíte consolidada ocorreu neste patch.

## Gate único do LAB · pendente

1. Commander revisa o patch e confirma o alvo **DANPLUS-DRIVE-LAB `thqbxidirbqvbtbfaudc`** na CLI e no painel. Aplica `supabase/lab/online-backup.sql` no SQL Editor desse projeto. Configura `DANPLUS_NUVIO_PUBLISHABLE_KEY` com a chave pública do Nuvio oficial somente no ambiente servidor. A função usa a `SUPABASE_SERVICE_ROLE_KEY` fornecida pelo LAB.
2. Com o projeto confirmado e a autorização de deploy, usa o diretório isolado abaixo. Consulta o `--help` da CLI instalada antes de aplicar os comandos.

   ```powershell
   supabase --workdir supabase/lab/online-backup functions deploy danplus-online-backup --project-ref thqbxidirbqvbtbfaudc
   ```

3. Depois da revisão, usa a variante Android de gate com `-PdanplusOnlineBackup=true`. Com contas de teste existentes, confirma o gateway, os direitos de acesso ao RPC e duas cópias feitas pelo dono A. Confirma isolamento de B, rejeição de delegado e servidor personalizado, SHA e data reais, gravações concorrentes, falha no envio, PIN errado e seleção da revisão anterior. Confirma a capacidade no limite do envelope e o comportamento quando a resposta se perde depois da gravação.
4. Em um DanPlus limpo, entra na mesma conta, aguarda a lista de perfis, usa o PIN e recupera sem arquivo. Confere Seekr e TMDB globais, Scout no perfil certo, as chaves de provedores e addons após reabrir, sessões locais excluídas, histórico e Cinema. Injeta uma falha de escrita após a primeira alteração e verifica a compensação. O teste `ProtectedProfilePreferencesTest.portableKeyIsReencryptedForTheDestinationProfile` fica disponível para instrumentação no aparelho.
5. Se houver falha, mantém a flag desligada e retira a função no mesmo LAB. A reversão `supabase/lab/online-backup.rollback.sql` apaga as cópias desse LAB. Usa a reversão apenas quando essas cópias puderem ser descartadas.
