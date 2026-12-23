# DanPlus 3.2.1/1660 - hotfix conservador
Base publicada 1659 preservada. APK Shield instalado confirmado por SHA256.
Causa comprovada: D12 indicacoes apontava para DRIVE-LAB sem funcao (HTTP 404); STAGING possui a funcao (HTTP 401 sem sessao esperado). Corrigir apenas Indications com URL/key dedicados; preservar configuracao de backup, PIN e isolamento.
Escopo adicional: F25 parcial (teste Seekr salvo, status compartilhado, ajuste acessivel com miniaturas OFF); F27 parcial (notas da versao instalada offline; renderer existente reutilizado). Demais R4 pendentes.
PRECHECK/PATCH/DIFF/XML PASS; build, testes Android, conta real, OTA e smoke fisico pendentes. Nenhuma alteracao remota, logout, deploy ou instalacao. Usar ChatGPT + Commander, sem Codex. Um build por ABI, lock cooperativo, manifestos e assinatura.
