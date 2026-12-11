<div align="center">
  <img src="app/src/main/res/drawable-nodpi/danplus_brand_mark.png" width="120" alt="DanPlus" />

  <h1>DanPlus</h1>
  <p><strong>Seu cinema, do seu jeito.</strong></p>
  <p>Um projeto familiar de código aberto para Android TV, inspirado no Nuvio e no Nuvio Arc.</p>

  <a href="https://github.com/danilopagotto82/DanPlus/releases"><img alt="Versões disponíveis" src="https://img.shields.io/github/v/release/danilopagotto82/DanPlus?include_prereleases&label=vers%C3%A3o&color=D4AF37"></a>
  <a href="https://github.com/danilopagotto82/DanPlus/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/danilopagotto82/DanPlus/total?label=downloads"></a>
  <a href="LICENSE"><img alt="GPL-3.0" src="https://img.shields.io/badge/licen%C3%A7a-GPL--3.0-blue"></a>
  <p><a href="#instalar-ou-atualizar"><b>Instalar</b></a> · <a href="#o-projeto"><b>Conhecer o projeto</b></a> · <a href="https://github.com/danilopagotto82/DanPlus/releases"><b>Novidades</b></a> · <a href="#créditos-e-licença"><b>Créditos</b></a></p>
</div>

## O projeto

O **DanPlus** nasceu para tornar as sessões de cinema em casa mais simples e pessoais. É um fork independente da família [NuvioTV](https://github.com/NuvioMedia/NuvioTV), com base e referências do [Nuvio Arc](https://github.com/ysosrs123/NuvioTV-Fork). A proposta é reunir a experiência de reprodução do Nuvio, a personalização do Arc e uma identidade própria em português do Brasil, pensada para diferentes pessoas da mesma família.

Não é um substituto oficial do Nuvio, nem um serviço de streaming. O aplicativo organiza e reproduz fontes que o usuário configura e tem autorização para utilizar. Não fornece filmes, séries, assinaturas ou acesso a catálogos pagos.

### O que orienta o DanPlus

| Área | Proposta |
|---|---|
| 🎬 Cinema Inteligente | Escolher a fonte de acordo com idioma, qualidade, preferências e capacidade do aparelho, sem perder a escolha manual. |
| 🔎 Descubra-me Signature | Organizar descobertas e recomendações em temas, com curadoria explicável e identidade visual própria. |
| 👥 Biblioteca familiar | Respeitar os gostos, as listas, a privacidade e as preferências de cada perfil. |
| 🎨 Experiência visual | Oferecer uma interface cinematográfica, textos legíveis e controle remoto como foco principal. |
| 🧭 Ordem Certa | Ajudar a acompanhar histórias, universos e franquias em sequência editorial. |
| 🌙 Cinema Ambiente | Transformar os momentos de descanso da TV em uma experiência visual configurável. |
| 🔐 Continuidade e backup | Preservar configurações e dados do usuário, com recuperação e atualização cuidadosas. |

Esses são os objetivos do projeto, não uma promessa de disponibilidade integral em cada versão. Consulte as notas de lançamento para saber o que está disponível, em desenvolvimento ou aguardando homologação.

## Instalar ou atualizar

**[Todas as versões e APKs do DanPlus](https://github.com/danilopagotto82/DanPlus/releases)**

| Variante | APK |
|---|---|
| NVIDIA Shield e aparelhos Android TV compatíveis com ARM64 | `app-full-arm64-v8a-release.apk` |
| Fire TV e aparelhos compatíveis com ARMv7 | APK identificado como `DanPlus-FireTV` e `armeabi-v7a` |

A versão mais recente publicada na consulta de 11/12/2026 é a [3.2.1 (1660)](https://github.com/danilopagotto82/DanPlus/releases/tag/3.2.1), marcada como pré-release. A disponibilidade de uma versão não equivale a homologação em todos os aparelhos.

- Escolha a variante correspondente ao seu aparelho e ao pacote instalado.
- Para atualizar pelo aplicativo, utilize **Ajustes → Sobre → Verificar atualizações**, quando disponível.
- Não desinstale o aplicativo nem apague seus dados para forçar uma atualização. Se houver incompatibilidade de assinatura, pacote ou versão, interrompa a instalação.
- Confira os hashes SHA-256 publicados junto dos APKs.

## Conheça o projeto e acompanhe as novidades

As notas de cada versão explicam as adições, melhorias, correções, limitações, referências upstream e instruções de atualização. A seção **[Releases](https://github.com/danilopagotto82/DanPlus/releases)** é o canal oficial. O DanPlus 4.0 está em desenvolvimento; seus recursos e compatibilidade serão descritos conforme as evidências da versão final.

## Desenvolvimento e histórico

O DanPlus utiliza Kotlin e a arquitetura Android TV herdada de suas bases. A compilação exige Android SDK, JDK e Gradle, além das configurações locais necessárias. O código público e o binário distribuído devem ser relacionados por versão, commit e evidências de build; não presuma que a branch principal reproduz qualquer APK anterior.

- [Planejamento histórico DanPlus 2.1.0](docs/danplus/PLANO_DANPLUS_2_1_0.md)
- [Migração para o repositório oficial](docs/danplus/MIGRACAO_GITHUB_FONTE_SEGURA_20261119.md)
- [Referência da versão-ponte 2.0.2](https://github.com/danilopagotto82/DANPLUS-Shield-Arc31-Private/tree/danplus/mlc1-202-release-only-20261119)

O snapshot inicial foi importado a partir de `c92187031a204a4a01530f0b8662205c598b1e81`, com sanitização para publicação; não corresponde, por si só, a uma recompilação homologada. O fallback fixo do YouTube foi retirado da fonte pública e depende de configuração local opcional quando a descoberta dinâmica não funciona. Os sete workflows herdados permanecem documentados e desativados até revisão.

### Compatibilidade OTA e segurança

O [canal legado](https://github.com/danilopagotto82/DANPLUS-Shield-Arc31-Private/releases) continua necessário para instalações antigas até validação da migração OTA. Não deve ser desativado precipitadamente.

Os alertas históricos de Secret Scanning do legado permanecem sujeitos à revisão de titularidade e restrições; não foram importados como histórico nem declarados resolvidos. Nunca publique credenciais, chaves privadas de assinatura, arquivos de configuração local, dados pessoais ou backups. Consulte [CONTRIBUTING.md](CONTRIBUTING.md).

## Suporte e contribuições

Sugestões e problemas específicos do DanPlus devem ser registrados nas [Issues deste repositório](https://github.com/danilopagotto82/DanPlus/issues), indicando versão, aparelho e descrição, sem expor dados privados. O projeto familiar é mantido de forma independente e sem compromisso de suporte oficial do Nuvio.

## Créditos e licença

- [Nuvio Original — NuvioMedia/NuvioTV](https://github.com/NuvioMedia/NuvioTV): projeto upstream e seus colaboradores.
- [Nuvio Arc — ysosrs123/NuvioTV-Fork](https://github.com/ysosrs123/NuvioTV-Fork): base e referências de personalização, descoberta e reprodução.
- Demais projetos, bibliotecas e colaboradores: atribuições nas notas de versão e avisos de licença correspondentes.

O DanPlus é licenciado sob [GNU GPL-3.0](LICENSE), preservando os avisos e as licenças aplicáveis dos componentes herdados. A licença principal não substitui as obrigações específicas das dependências nativas. O DanPlus não é afiliado nem endossado pelo Nuvio ou Nuvio Arc. Se gosta do trabalho original, conheça e [apoie o Nuvio](https://nuvio.tv/support).

<div align="center"><strong>DanPlus · Seu cinema, sua família, suas escolhas.</strong></div>
