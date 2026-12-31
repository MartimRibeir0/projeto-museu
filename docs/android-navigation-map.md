# Mapa de Navegação da App Android (T016)

Este documento define o mapa de navegação Jetpack Compose implementado em `app-android/app/src/main/java/pt/ipleiria/museuvirtual/ui/MuseuApp.kt` e `NavigationMapScreens.kt`.

## 1. Fluxo de Navegação

```mermaid
flowchart TD
    subgraph BarraInferior["Barra Inferior (5 Separadores com saveState / restoreState)"]
        HOME["Início (inicio)"]
        COL["Coleção (colecao)"]
        EX["Exposições (exposicoes)"]
        MUS["Museu (museu)"]
        CTRL["Controlo (controlo)"]
    end

    NEW["Nova Fotografia (nova)"]
    CARD["Editar Ficha (ficha/{id})"]
    SET["Definições (definicoes)"]
    UNITY["UnityPlayerGameActivity (:unity)<br/>3D / RV Cardboard"]

    HOME -->|"Importar / Nova foto"| NEW
    HOME -->|"Ver coleção"| COL
    HOME -->|"Ver exposições"| EX
    HOME -->|"Museu 3D"| MUS
    HOME -->|"Controlo IoT"| CTRL
    HOME -->|"Ícone engrenagem / Atalho"| SET
    HOME -->|"Preencher pendente"| CARD

    COL -->|"Botão Nova / EmptyState"| NEW
    COL -->|"Tocar numa fotografia"| CARD

    NEW -->|"Criar ficha(s) (popUpTo nova inclusive)"| CARD
    CARD -->|"Guardar -> próxima sem ficha"| CARD
    CARD -->|"Guardar (última) / Apagar / Voltar"| COL

    EX -->|"Tocar numa exposição"| COL
    EX -->|"Abrir salas no Museu 3D"| MUS

    MUS -->|"Visitar museu 3D / RV"| UNITY
    UNITY -->|"Botão Voltar / Back"| MUS
    SET -->|"Voltar"| HOME
```

## 2. Destinos, Rotas e Estados (`UiState`)

Todos os ecrãs orientados a dados partilham o `PhotosViewModel` de sessão e tratam explicitamente os estados `Loading`, `Error`, `Empty` e `Content`:

| Ecrã | Rota (`AppRoutes`) | Acesso Principal | Estados Suportados (`Loading` / `Error` / `Empty` / `Content`) |
|---|---|---|---|
| **Início** | `inicio` | Barra inferior (arranque) | Loader inicial, cartão de erro com repetição, boas-vindas com CTA de importação quando vazio, contadores e alerta de fichas pendentes |
| **Coleção** | `colecao` | Barra inferior / Início / Exposições | `CircularProgressIndicator`, `EmptyState` de erro, `EmptyState` vazio com botão para adicionar, grelha adaptativa com Coil |
| **Nova Fotografia** | `nova` | Início / Coleção | Seleção `PickMultipleVisualMedia`, loader ao abrir imagens, validação de formato/tamanho com aviso de recusadas e lista vazia inicial |
| **Editar Ficha** | `ficha/{id}` | Coleção / Nova Fotografia / Início | `EmptyState` caso a fotografia não exista/seja apagada, validação de título e revisão de sugestões IA, encadeamento para a próxima sem ficha |
| **Exposições** | `exposicoes` | Barra inferior / Início | Loader, erro com repetição, estado vazio com ação, listagem de exposições e criação rápida sem duplicados |
| **Museu** | `museu` | Barra inferior / Início / Exposições | Seleção de salas/coleções, aviso quando `HAS_UNITY = false` ou sem rede local/Wi-Fi, lançamento 3D/RV e comando remoto |
| **Controlo** | `controlo` | Barra inferior / Início | Loader, erro com atualização, estado vazio sem dispositivos, leitura de temperatura (°C) e switches de luz/ventoinha bloqueados quando offline |
| **Definições** | `definicoes` | Início (topo / atalho) | Informação do servidor API, estado do módulo Unity, versão da app e limpeza da cache local; conta e "Logout" |

Sem sessão iniciada, a app mostra só o **Login** (`ui/LoginScreen.kt`: entrar ou criar conta), fora do `NavHost`; depois de entrar começa em `inicio`.
