# app-android

App Kotlin/Jetpack Compose (DDM).

## Versões

AGP 9.4 (Kotlin 2.4.21 embutido) · Gradle 9.6 · Compose BOM 2025.08.01 · Material 3 · compileSdk/targetSdk 37 · minSdk 28 (Android 9, por causa do `ImageDecoder`).

## Abrir e compilar

Abrir a pasta `app-android/` no Android Studio (cria o `local.properties` com o caminho do SDK). Na linha de comandos:

```sh
# Windows (Git Bash): usar o JDK do Android Studio
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"
./gradlew assembleDebug testDebugUnitTest
```
APK: `app/build/outputs/apk/debug/app-debug.apk`.

## O que existe

- Mapa de navegação completo (`docs/android-navigation-map.md`):
  - Barra inferior (5 separadores com `saveState`/`restoreState`): **Início** (`inicio`), **Coleção** (`colecao`), **Exposições** (`exposicoes`), **Museu** (`museu`) e **Controlo** (`controlo`).
  - Destinos de detalhe/ação: **Nova fotografia** (`nova`), **Editar ficha** (`ficha/{id}`) e **Definições** (`definicoes`).
- Nova fotografia: Photo Picker (`PickVisualMedia`), sem permissão de acesso à galeria. A imagem é reduzida ao abrir (lado maior ≤ 1600 px) para não carregar o original inteiro em memória.

## Limites do Uri do Photo Picker

O Uri dá leitura **temporária** só a esta app: não se pode guardar para mais tarde nem passar ao Unity. Para enviar à API, ler o conteúdo logo a seguir à escolha (ou copiar para `cacheDir`) e fazer upload desse ficheiro.

## Sessão na API

Sem sessão, a app mostra o login (`ui/LoginScreen.kt`): entrar, criar conta ou, só em debug, "Entrar com a conta de demonstração". A sessão fica guardada entre reinícios e termina em Definições → "Logout", sem apagar os dados locais. Se a API recusar o token (401), a app volta ao login. Os dados locais só se apagam se entrar outra conta.

`data/SessionManager.kt` junta o token aos pedidos à API; o Unity recebe-o no `Intent`. O botão de demonstração usa `DEMO_EMAIL`/`DEMO_PASSWORD` do `.env` da raiz (ou `-Pmuseu.demoEmail`/`-Pmuseu.demoPassword`) lidos ao compilar; em release não existe.

No Android 17, com o servidor na rede local, a app pede a permissão de rede local ao entrar; sem ela o login dá erro de ligação.
