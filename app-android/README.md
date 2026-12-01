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

- Navegação (Navigation Compose): Coleção, Nova fotografia, Museu 3D e a ficha de cada fotografia.
- Coleção, fichas e exposições vêm do backend (`data/ApiPhotoRepository.kt`, OkHttp). Os ecrãs só conhecem a interface `PhotoRepository`; `FakePhotoRepository` (em memória) serve para os testes.
- Nova fotografia: escolher até 20 de uma vez (Photo Picker, sem permissão de galeria). Antes do upload cada uma é reduzida a ≤ 2560 px e convertida para JPEG (também HEIC; sem EXIF/GPS).
- Museu 3D: as exposições com fotografias aparecem como salas, ao lado das coleções que vêm no APK; o Unity recebe só os ids e o `apiBaseUrl` e pede o resto à API.

## Ligar ao backend

1. Arrancar o backend no PC (ver `README.md` na raiz: Docker ou `uvicorn` com SQLite).
2. Dizer à app onde ele está (separador **Museu 3D → Servidor**, ou o ecrã de erro da Coleção):
   - emulador ou telemóvel por cabo: `adb reverse tcp:8000 tcp:8000` e deixar `127.0.0.1:8000` (é o valor por omissão);
   - telemóvel por Wi-Fi: o IP do PC na mesma rede, p. ex. `192.168.1.20:8000` (o firewall do Windows tem de deixar entrar a porta 8000).
3. "Ligar" testa `GET /api/v1/health`.

HTTP sem TLS só é permitido na build de debug (`usesCleartextTraffic` por build type); a release exige HTTPS (T075).

## Limites do Uri do Photo Picker

O Uri dá leitura **temporária** só a esta app: não se pode guardar para mais tarde nem passar ao Unity. Por isso a app lê-o logo a seguir à escolha (miniatura) e envia o conteúdo à API; o Unity recebe só ids e descarrega as imagens do backend.
