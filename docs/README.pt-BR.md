# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · Português (Brasil) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Um módulo Vector que estende o aplicativo Configurações da Samsung.

## Recursos

- **Reprodução de áudio por aplicativo**: adiciona em **Sons e vibração** uma tela para permitir ou silenciar áudio por app usando a lista nativa, com troca entre perfil Pessoal/Trabalho e a ação **Ativar todos os apps**.
- **Detalhes de saúde da bateria**: exibe saúde da bateria (%), capacidade máxima (ASOC), saúde real da bateria (`FullCapRep` ÷ pico inicial `CAP_MAX` e fator interno `batt_capacity_max`), capacidade real de carga total (`FullCapRep` e faixa do dia), capacidade nominal de carga total (`FullCapNom`), contagem de ciclos, data de fabricação e data do primeiro uso em **Sobre o telefone → Informações da bateria**.
- **Correção de memória e rolagem em Serviços em execução**: reconcilia os totais de Sistema, Apps/Cache e Livre em **Opções do desenvolvedor → Serviços em execução** com `/proc/meminfo` e o total da lista, corrige o corte inferior da rolagem e oferece atalho direto no app do módulo.
- **Escalas de animação do desenvolvedor**: ajusta as três escalas de animação em incrementos de `0,01`.
- **Otimização da lista nativa de Aplicativos**: elimina trabalho redundante ao aplicar filtros e otimiza o cálculo de armazenamento no Android 17+.
- **Otimizações de navegação, tema e inicialização**: acelera a troca entre gestos e botões (reutilizando notificações com System UI ativo), agrupa layouts ocultos da central e reutiliza a alça do painel Edge na troca claro/escuro, além de reduzir o tempo de abertura das Configurações.
- **Proteção contra falhas (CrashGuard)**: pausa automaticamente hooks de hosts que travam repetidamente ao iniciar (ignorando ANRs em segundo plano) e é redefinida em atualizações. Toque em **Redefinir proteção contra falhas** para reativar hooks imediatamente.
- **Material 3**: alterna instantaneamente entre Dynamic Color (**Material You**) baseado no papel de parede e o tema azul padrão.
- **Visualizador de licenças em tela cheia**: lista o app e suas bibliotecas open source com busca por nome, licença ou ID e cópia do texto completo.

## Requisitos

Requer um Samsung Galaxy `arm64-v8a` com Android 15 (API 35) ou superior e Vector (ou outro gerenciador libxposed API 102); `targetSdk 37`.

- **Android 15 / One UI 7 e Android 16 / One UI 8 (incluindo 8.5)**: editor de escala de animação, filtro otimizado da lista de apps, detalhes da bateria, correções de Serviços em execução e troca manual de tema em segundo plano.
- **Android 17 / One UI 9 ou superior**: também oferece cálculo de armazenamento, áudio por app, troca rápida de navegação, otimizações de transição de tema no System UI e One UI Home e inicialização mais rápida das Configurações.

O módulo utiliza DexKit para resolver alvos dinamicamente e armazenar os resultados em cache persistente, ativando cada recurso somente após verificar classes, assinaturas de métodos e campos.

## Idiomas suportados

A interface oferece suporte a **10 idiomas**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`) e Español (`es`).

Por padrão segue o idioma do dispositivo. No Android 13 ou superior, é possível definir o idioma individual em **Configurações → Aplicativos → Galaxy Settings Tools → Idioma**.

## Configuração

Instale ou atualize a versão estável pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest).

1. Ative o módulo para **Configurações** no Vector e recarregue o app Configurações.
2. Para reutilização de notificações na troca de navegação, ative também **System UI** e recarregue-o uma vez.
3. Para otimização de transição de tema do painel Edge, ative também **One UI Home** e recarregue a tela inicial.

Ao migrar do One UI Home Tweaks, atualize-o para 0.21.279+ (ou 0.21.288+ para a otimização do painel Edge). Os estados de áudio por app são armazenados pelo próprio Android.

## Compilação e licença

Aponte `GALAXY_SETTINGS_SIGNING_PROPERTIES` para um arquivo de assinatura fora do repositório (ou ignorado pelo Git) e execute `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`.

Os APKs de lançamento aplicam redução de código e recursos com R8, incluem apenas `arm64-v8a` e os 10 idiomas suportados.

Distribuído sob a [MIT License](../LICENSE).

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
