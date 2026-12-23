# DanPlus — próximo megalote: Backup e Compartilhamento Familiar

Registro de decisões aprovadas pelo usuário em 01/12/2026. Escopo planejado, NÃO IMPLEMENTADO. Base publicada: 3.2.0/1659. Não alterar APKs publicados, assinaturas, releases, main ou backups reais nesta etapa.

## ML01 — Backup familiar
- Mostrar Backup e Restauração em todos os perfis, com ações limitadas ao próprio perfil nos secundários. Administração familiar e compartilhamento global restritos ao titular autorizado.
- Auditar a regra SettingsCategory.BACKUP -> isPrimaryProfile e todos os pontos de entrada, inclusive busca e backend. Não apenas remover a restrição visual.
- Avaliar uma conexão Google Drive familiar, backup automático de todos os perfis autorizados, indicador individual e restauração seletiva. Preservar isolamento, criptografia, consentimento, revisões e rollback. Não chamar a sincronização Scout atual de backup integral.
- Preservar backup comum da conta e backup técnico por aparelho/perfil; nenhuma configuração Shield deve sobrescrever Fire TV automaticamente.

## ML02 — Chaves globais e Seekr
- Seekr, TMDB e WeTrakr Client ID: verificar armazenamento global local (slot 0), leitura no player, atualização após restauração, troca de perfil, reboot e outro aparelho. Não duplicar chaves globais por perfil.
- Exibir status claro: "Configurada — compartilhada neste aparelho"; campo de substituição permanece vazio/mascarado por segurança.
- Testar chave Seekr já cadastrada sem redigitá-la. Informar válida/inválida/indisponível/limite de requisições; distinguir credencial de modo de miniaturas desligado.
- Permitir inclusão autorizada das chaves no backup criptografado e recuperação em outro aparelho. Não presumir sincronização global entre aparelhos só porque slot 0 é global local.
- Teste físico específico: Dan e Fernanda no Shield, e Fire TV atualizado; nenhuma chave real em logs ou screenshots.

## ML03 — Central de Compartilhamento Familiar
- Local proposto: Ajustes > Perfis > Compartilhar configurações; também reutilizar ações existentes ao segurar perfil.
- Selecionar perfil de origem, um ou vários perfis de destino (ou todos os autorizados) e itens individualmente, sem copiar tudo à força.
- Chaves e serviços: reutilizar PortableKey/shareProfileKeys para APIs suportadas (TorBox, Premiumize, AllDebrid, Real-Debrid somente chave API e não sessão, MDBList, AnimeSkip e provedores de IA). Chaves globais: indicar que já são compartilhadas localmente e tratar recuperação/propagação entre aparelhos separadamente.
- Incluir explicitamente Estilo Fusion: URLs JSON dos selos Fusion, importações/regras e preferências visuais relacionadas, selecionáveis sem copiar outros ajustes.
- Incluir explicitamente URL personalizada de pôsteres (custom_poster_url_pattern) e opções de aplicação visual associadas, com tratamento de URLs como potencialmente secretas.
- Auditar demais preferências compartilháveis, inclusive addons, organização de coleções/vitrines e aparência. Apresentar opções separadas; não executar cópia ampla sem seleção. Reutilizar copiar configurações existente apenas se compatível.
- Modo padrão: preencher faltantes e preservar valores existentes; substituir somente mediante opção explícita, prévia e confirmação. Avaliar modo opcional "Manter sincronizado" com adesão/revogação por item e destino, sem sobrescrita circular. Não ativar automaticamente.
- Não copiar Trakt, OAuth, sessões pessoais, histórico, biblioteca, progresso, PIN, dados privados, controles parentais, identidade de perfis ou configurações técnicas do dispositivo. Validar permissões também no backend e em perfis protegidos. Proteger chaves/URLs, verificar termos/limites de serviços, nunca mostrar valores reais, respeitar cancelamento e rollback.
- Validar Dan -> Fear/Fernanda e outros perfis autorizados, preservar divergências não selecionadas, verificar troca de perfil, reinício e propagação entre dispositivos. Testes com fixtures sem credenciais reais.

## ML04 — Entrega e aceite
- Incluir página permanente Ajustes > Sobre > Novidades desta versão em PT-BR, offline, conforme D:\APK\PROTOCOLO_RELEASE_DANPLUS.md.
- PRECHECK: verificar estado atual, instruções, manifesto e evidências 1659; preservar trabalho existente e isolar próxima versão. Auditar código antes do patch. Sem duplicar mecanismos.
- Ferramenta: ChatGPT normal para arquitetura/revisão; Codex para implementação crítica de perfis/credenciais/backup; Commander/Gradle para testes e builds. Consolidar compilação apenas no gate final.
- Testes de escopo/permissões, isolamento, restore, conflitos, validação de chaves e URLs, foco TV, smoke físico, diff, APKs assinados e OTA após gate aprovado; notas completas PT-BR.
- Estado: planejamento registrado. Nenhuma alteração de código, credencial, banco, backup ou APK neste registro. Número da próxima versão ainda não definido.

## ML05 - Preferir fontes Debrid em cache
- Aprovado pelo usuario em 01/12/2026 para a proxima versao. Preferencia, NAO filtro exclusivo. Opcao proposta em Ajustes > Reproducao > Fontes: Preferir fontes Debrid em cache (ON recomendado).
- Priorizar cache confirmado antes da qualidade, mantendo idioma escolhido, compatibilidade do aparelho e provedores elegiveis. Fazer downgrade progressivo conforme preferencias locais (Shield REMUX, Fire TV WEB-DL), inclusive entre addons permitidos. Uma fonte 1080p/720p em cache precede 4K sem cache.
- Estado desconhecido: tentar confirmar sem iniciar download; nao equiparar desconhecido a cache confirmado. Sem fonte em cache, manter alternativas visiveis no seletor manual e exigir escolha explicita antes de iniciar download. Preservar fontes HTTP independentes de Debrid e modo manual.
- Auditar Primeira fonte, Melhor qualidade, Regex, Cinema Inteligente, pre-resolve e continuidade/reutilizacao de grupo; respeitar restricoes explicitas do modo Regex e evitar bypass da preferencia por cache. Preservar ordenacao existente dentro de cada classe de disponibilidade. Nao criar nova engine.
- Aceite: testes com 4K sem cache vs 1080p/720p em cache, cache desconhecido, todos sem cache, addons alternativos, dublado/legendado, HTTP e continuidade; smoke Shield/Fire TV. Sem alteracao de codigo ou APK neste registro. Estado: APROVADO / PENDENTE DE IMPLEMENTACAO.

## ADENDO R4 - Matriz consolidada ARC e novidades
Registro 01/12/2026. Base de referencia 3.2.1/1660, confirmar manifesto e estado atual antes do patch. Decisoes recuperadas das conversas ARC.4/Atmosphere e R3/R4. Todos os itens aprovados entram no planejamento da proxima versao, condicionados a auditoria de duplicidade, compatibilidade, testes e gate. Nao afirmar que todos estao implementados ou que artefatos estao disponiveis. Preservar os IDs originais; nao confundir com fases antigas de outubro. Sem alteracao de codigo, APK, producao ou Ordem Certa neste registro.

- F01 APROVADO: aberturas comemorativas DanPlus (Natal, Pascoa etc.), preservar abertura original; evitar importar Atmosphere inteiro.
- F02 APROVADO: calendario inteligente de celebracoes, Natal, Carnaval, Pascoa, Oscar, Emmy, Cannes, Festa Junina e demais datas pertinentes.
- F03 APROVADO: central de celebracoes, previa, automatico, original, desativado e controle de som.
- F04 APROVADO: inteligencia aprimorada de Descubra-me, joias escondidas, recomendacoes, aprendizado e cache.
- F05 APROVADO: inteligencia familiar, perfis, convidados, protecao infantil, exclusoes, avaliacoes e justificativas.
- F06 APROVADO: recomendacoes comemorativas de filmes/series.
- F07 APROVADO: preservar as 93 artes cinematograficas exclusivas aprovadas; localizar inventario e arquivos reais antes de uso, nao regenerar nem perder as artes.
- F08 ADIADO: novas categorias e artes brasileiras.
- F09 APROVADO: galeria online com CDN, atualizacao sem APK, cache, versoes e fallback offline.
- F10 APROVADO: Art Studio automatizado; auditar pipeline e acervo existente antes de automatizar.
- F11 APROVADO: backup integral/seletivo; unificar com ML01/ML02/ML03, preservar HOLD Drive integral ate prova real, rollback e isolamento.
- F12 APROVADO CONDICIONAL: atualizacao MPV 0.2.2 auditada; validar ABI, compatibilidade e regressao; sem substituir player inteiro.
- F13 APROVADO: desempenho/estabilidade; auditar memoria, pacing 4K, teardown, startup de streams, Home, DiskFull; portar apenas deltas comprovadamente ausentes e seguros.
- F14 APROVADO: miniaturas adaptativas; reaproveitar Seekr e caminhos locais, proteger reproducao e auditar regressao.
- F15 APROVADO: audio cinematografico; preservar configuracao por rota/dispositivo, passthrough e player; validar formatos fisicamente.
- F16 APROVADO: qualidade de video; auditar AFR/HDR e pacing; Blu-ray HTTP apenas piloto se seguro; manter limites homologados por aparelho.
- F17 APROVADO: trailers no protetor de tela, com volume controlado, preservar alternativa de imagens.
- F18 APROVADO: trailers inteligentes PT-BR; TMDB primeiro e fallback YouTube dublado/legendado, idioma original quando necessario, cache e cotas; nao duplicar motores.
- F19 APROVADO: logos oficiais PT-BR em Descobrir, Biblioteca e listas; preservar fallback quando indisponiveis.
- F20 APROVADO: formato independente por colecao, preferencia por perfil, seletor em Ajustes > Conteudo > Colecoes, acesso por pressao longa conforme auditoria UX.
- F21 e F22 RETIRADOS: nao reintroduzir sem nova aprovacao; descricao original nao recuperada nesta consulta.
- F23 APROVADO: Art Selector (backdrop, logo, poster), previa combinada, filtros por idioma, independente por perfil, restaurar original e incluir no backup.
- F24 APROVADO: backup familiar (ML01).
- F25 APROVADO/PARCIAL 1660: central de chaves globais e diagnostico Seekr (ML02); auditar o que ja existe antes de complementar.
- F26 APROVADO: compartilhamento familiar seletivo (ML03), incluindo Fusion e poster, preservar contas pessoais e configuracao tecnica.
- F27 APROVADO/PARCIAL 1660: novidades offline e protocolo permanente de release (ML04); consolidar sem duplicar.
- Adendo aprovado apos R4: ML05 preferir Debrid em cache e downgrade de qualidade, sem filtro exclusivo; preservar idioma e fallback.
- Adendos de auditoria de fontes ainda candidatos, nao aprovados como patch automatico: limite de tamanho ignorado, exclusoes relaxadas, failover de reproducao, preferencias/addons por idioma, refinamento de legendas. Homologar antes de decidir; nao reintroduzir engine complexa.
- ARC.4: reaproveitar apenas correcoes comprovadas, comparar base 1660 e eliminar duplicidade; nao importar Usenet inicialmente, Simkl, torrents RAM, novos layouts Home, Scout/backup/player integrais ou DV FEL AM9. AutoSync e Blu-ray somente piloto quando houver evidencia e gate; sem sincronizacao automatica de backup nao autorizada.
- Organizacao proposta: lotes visual/celebracoes e arte; inteligencia e descoberta; player/desempenho e fontes; backup/chaves/familia; gate unico de release. Sem numero de versao oficial definido. Nao integrar Ordem Certa antes da entrega/homologacao separada.
- Proximo passo: inventario real F01-F27 vs base 1660 e artefatos das 93 artes; marcar existente/parcial/ausente, dependencias e riscos, preparar patch isolado por lote. Gate tecnico, screenshots reais, smoke Shield/Fire, assinatura e OTA somente quando aprovado. Registro documental, implementacao e testes NAO EXECUTADOS.



## ADENDO R5 - DanPlus 4.0: disponibilidade real e inteligencia de fontes (02/12/2026)
APROVADO pelo usuario para planejamento; implementacao pendente. Ampliar ML05 existente e F13/F15/F16, preservar F01-F27, sem duplicar menus/engine. Enhanced e referencia seletiva, nao merge.
- Prioridade critica: Melhor qualidade, Cinema Inteligente, primeira fonte, Regex, pre-resolve, link reutilizado, continuidade e fallback devem respeitar idioma, exclusoes/limites explicitos e addons autorizados. Com preferencia de cache ON, disponibilidade real precede qualidade. Cache confirmado ou HTTP independente elegivel; desconhecido nao equivale a confirmado; sem cache, nao iniciar download automaticamente. Manter seletor manual e escolha explicita. Respeitar regras Regex e preferencia de release dentro dos candidatos elegiveis; nao relaxar restricoes silenciosamente.
- Cache Debrid (disponibilidade remota) distinto de cache de metadados/links/buffer. Reutilizar estados e consultas existentes, escopar por provedor/conta/arquivo, invalidar informacao vencida ou falha, nao inferir disponibilidade por nome/badge isolado. Evitar consultas repetidas, usar verificacao limitada, cancelavel, sem download automatico. Cache positivo nao garante URL valida nem inicio de reproducao.
- Confirmar inicio real da reproducao, detectar falha/timeout e avancar para proxima fonte elegivel sem repetir fonte falha ou reiniciar busca desnecessariamente. Preservar posicao, idioma, cancelamento/manual e limite de tentativas; auditar MAX_NOT_CACHED_FALLBACKS=3 e timeout global de 60s, sem aumentar cegamente nem criar espera adicional. Se esgotar, informar e abrir seletor.
- Reutilizar StreamQualityRank, StreamAutoPlaySelector, DirectDebridStreamFilter (LRU 4096), AssessmentDeviceFacts/AssessmentSourcePlan. Investigar bypass por retorno de candidato unico, pool vazio que relaxa exclusoes e binge group que ignora escopo. Testar antes de corrigir, sem regressao manual.
- Incorporar do Enhanced apenas bitrate estimado com duracao real, capacidade/rede medida ja existente, decisao antecipada quando requisitos satisfeitos e justificativa breve. Preservar preferencia por REMUX no Shield, WEB-DL/bitrate moderado no Fire, PT-BR e legenda embutida preferencial com fallback existente. Nao impor limites por RAM de celular, nao fundir formatos de audio, nao substituir player, parser, cache ou motor. Respeitar licenca GPL-3.0 se reutilizar codigo.
- F13: investigar startup/Home cache por perfil, troca de abas de addons e rolagem; aplicar so ganhos medidos. F19/F23: avaliar enquadramento inteligente de backdrop sem alterar artes aprovadas. Comparar renderizacao ASS fora da thread principal e indicador de velocidade antes de adotar; nao duplicar Seekr, modo noturno, sincronizacao de legendas, delay trailers ou infos do player. Rejeitar Glass blur, Anime4K, IPTV (DanTV separado), gestos e tracking redundante. MeuStreamMux fica estudo independente, fora deste lote.
- Gate: shadow mode sem mudar reproducao, comparar baseline com candidato usando fixtures de midias autorizadas, cache confirmado/desconhecido/ausente, 4K indisponivel versus 1080p/720p disponivel, HTTP, URL vencida, timeout, falha real, repeticao, idioma, grupo, limites, troca de perfil/dispositivo, modo manual e opt-out. Medir tempo ate primeiro frame, falhas, qualidade e tentativas; nao aprovar regressao. Testes focados, smoke Shield/Fire, build unico por ABI no gate final. Nenhuma alteracao de codigo/APK/OTA nesta etapa documental.
