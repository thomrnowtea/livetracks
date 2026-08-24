# LiveTracks

<p align="center">
  <a href="README.md">English</a> · <a href="README.es.md"><strong>Español</strong></a>
</p>

<p align="center">
  <img src="assets/brand/livetracks-mark.png" alt="LiveTracks" width="160">
</p>

<p align="center">
  <strong>Reproducción multipista profesional para shows en vivo, construida para Android.</strong><br>
  Stems sincronizados, click por canción, timeline, consola y un modo de escenario pensado para operar entre temas.
</p>

<p align="center">
  <a href="https://github.com/thomrnowtea/livetracks/actions/workflows/android-ci.yml"><img alt="Android CI" src="https://github.com/thomrnowtea/livetracks/actions/workflows/android-ci.yml/badge.svg"></a>
  <a href="https://github.com/thomrnowtea/livetracks/releases"><img alt="GitHub Release" src="https://img.shields.io/github/v/release/thomrnowtea/livetracks?include_prereleases&label=release"></a>
  <img alt="Android 8+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Estado Alpha" src="https://img.shields.io/badge/status-alpha-D4AD5A">
</p>

> [!IMPORTANT]
> LiveTracks está en **alpha**. Ya puede probarse, pero todavía no debe considerarse validada para un show crítico sin ensayar previamente el teléfono, los archivos, el adaptador y el ruteo exactos que se usarán en vivo.

## La idea

Una sesión de LiveTracks mantiene una jerarquía simple:

```text
Proyecto / show
├── Master del proyecto: volumen, paneo y defaults de metrónomo
└── Playlist
    ├── Canción A: master y metrónomo propios
    │   ├── Drums.wav
    │   ├── Bass.flac
    │   ├── Click.wav  → referencia de click opcional
    │   └── Cues.wav
    └── Canción B: master, tempo y stems independientes
```

Cada canción es un contenedor sincronizado de stems. Todos parten del mismo reloj de audio; cada stem puede desplazarse con precisión de milisegundos, mezclarse y rutearse sin convertirse en un reproductor independiente que pueda derivar del resto.

## Capturas

<p align="center">
  <img src="docs/images/metronome-landscape.png" alt="Metrónomo por pista de LiveTracks en landscape" width="760">
</p>

<p align="center">
  <img src="docs/images/timeline-landscape.png" alt="Timeline de LiveTracks en landscape" width="760">
</p>

<p align="center">
  <img src="docs/images/mixer-landscape.png" alt="Mixer de stems de LiveTracks en landscape" width="760">
</p>

<p align="center">
  <img src="docs/images/projects-portrait.png" alt="Proyectos de LiveTracks en portrait" width="320">
  &nbsp;&nbsp;
  <img src="docs/images/stage-mode.png" alt="Modo Escenario de LiveTracks" width="320">
</p>

## Funciones principales

| Área | Capacidades |
|---|---|
| **Proyectos y playlist** | Múltiples shows, canciones reordenables, mixers contextuales de proyecto/canción, anterior/siguiente manual seguro y reproducción continua automática. |
| **Timeline** | Ondas reales con caché persistente, zoom hasta 10 ms, playhead arrastrable, snapping, offsets, split no destructivo, extracción a una canción nueva y Undo/Redo de 50 pasos. |
| **Metrónomo y estructura** | BPM y compás editables por canción desde el default del proyecto, TAP tempo, grilla musical activable, stem de referencia de click y marcadores Intro/Verso/Estribillo/Puente/Solo. |
| **Mezcla** | Consolas adaptativas para proyectos, canciones y stems; fader, paneo, mute, solo, MAIN/MONITOR y medidores por stem; salida Single Mix o Stereo Split. |
| **Operación en vivo** | Modo Escenario con playlist limpia, controles grandes, reproducción por doble toque y continuación automática. Pantalla activa y modo exclusivo opcionales. |
| **Archivos** | WAV PCM/float nativo; MP3, AAC/M4A, FLAC y OGG mediante los codecs disponibles en Android; también admite stems vacíos con duración definida. |
| **Distribución** | Releases firmadas, checksum SHA-256 y actualizador integrado con validación de versión, paquete, certificado y archivo. |

La interfaz se adapta a portrait y landscape, está disponible en español e inglés y usa cuatro destinos principales equitativos: Proyectos, Pistas, Stems y Configuración. Metrónomo, Timeline y Mixer conviven dentro de Stems; click nativo, audición en MAIN y ruteo físico están en **Ajustes → Metrónomo**.

## Flujo de trabajo

1. Crea un proyecto para el show.
2. Agrega y ordena las canciones de la playlist.
3. Importa los stems de cada canción o crea regiones vacías.
4. Dentro de Stems, alinea entradas en la Timeline, agrega marcadores y ajusta TAP/BPM/compás desde la vista Metrónomo adyacente.
5. Mezcla niveles, paneo, mute/solo y ruteo MAIN/MONITOR.
6. Valida la salida física con el mismo hardware que usarás en vivo.
7. Entra a Modo Escenario cuando la edición esté terminada.

## Seguridad de audio

El motor C++ usa una única salida Oboe como reloj master. El callback de tiempo real sólo mezcla buffers preasignados y consulta estado atómico: no decodifica, no accede a almacenamiento o red, no llama a JNI/UI y no espera locks.

- Los stems `CLICK` y `CUE` nacen sin envío a MAIN.
- Convertir un stem en referencia de click lo fuerza a MONITOR, silencia su MAIN y suspende el click sintetizado.
- Un cambio de dispositivo durante la reproducción detiene la salida y exige revalidar la ruta.
- Los cues de voz se sintetizan al editar y se reproducen desde audio prerenderizado.
- Bluetooth se considera únicamente una opción de preescucha por su latencia y variabilidad.

Consulta [Audio engine](docs/AUDIO_ENGINE.md) y [Hardware compatibility](docs/HARDWARE_COMPATIBILITY.md) antes de depender de la app en escenario.

## Descargar e instalar

La distribución oficial se realiza mediante [GitHub Releases](https://github.com/thomrnowtea/livetracks/releases):

1. Descarga `LiveTracks.apk` desde la release elegida.
2. Opcionalmente compara el archivo con `LiveTracks.apk.sha256`.
3. Autoriza a Android a instalar desde esa fuente cuando lo solicite.
4. Para futuras versiones usa **Ajustes → Acerca de → Buscar actualizaciones**.

El actualizador no instala silenciosamente. Evalúa todas las releases elegibles de GitHub, ignora individualmente las entradas inválidas y ofrece el mayor código de versión Android válido sin depender del orden de la API. Antes de abrir el instalador de Android valida HTTPS, metadata, versión, package id, SHA-256 y el mismo certificado de firma de la app instalada.

## Estado actual y límites

Los APK oficiales incluyen código nativo para ARM de 32 bits (`armeabi-v7a`), ARM de 64 bits (`arm64-v8a`) y emulador (`x86_64`). El soporte de empaquetado permite instalar en esas familias de CPU, pero no certifica el hardware de audio de un dispositivo físico.

La versión alpha todavía precarga cada fuente completa en lugar de reproducirla por streaming. Los datos decodificados se conservan como PCM16 detrás de un límite agregado del motor de 192 MiB en procesos de 32 bits y 384 MiB en procesos de 64 bits; por eso los assets largos o numerosos pueden rechazarse antes de Play. El streaming por ring buffers, el servicio de reproducción foreground, la validación física de Stereo Split/USB, la validación de Modo Exclusivo en distintos OEM y el Live Mode ampliado siguen pendientes.

La fuente de verdad sobre lo implementado es [Implementation status](docs/STATUS.md). Las afirmaciones de compatibilidad física viven en [Hardware compatibility](docs/HARDWARE_COMPATIBILITY.md); una prueba en emulador no se presenta como validación de escenario.

## Desarrollo

Requisitos:

- Android Studio y JDK 17
- Android SDK 35
- Android NDK `27.0.12077973`
- CMake `3.22.1`

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
./gradlew testDebugUnitTest lintDebug verifyDebugApkAbis
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

En un AVD de trabajo con datos, ejecuta la instrumentación Compose mediante `./scripts/instrumentation-smoke.ps1`: actualiza los APK sin desinstalar el paquete debug y restaura la biblioteca y las preferencias al terminar. Lee [Testing](docs/TESTING.md) antes de usar cualquier tarea Gradle `connected*`.

El proyecto separa `ui`, `domain`, `data`, `audio` y `cpp`; las dependencias apuntan hacia el dominio y el motor nativo nunca depende de UI o persistencia. Los builds verifican `armeabi-v7a`, `arm64-v8a` y `x86_64`.

## Documentación

| Documento | Contenido |
|---|---|
| [Status](docs/STATUS.md) | Funciones terminadas, parciales, pendientes y bloqueadas por hardware. |
| [Architecture](docs/ARCHITECTURE.md) | Capas, flujo de datos y límites entre Kotlin/JNI/C++. |
| [Audio engine](docs/AUDIO_ENGINE.md) | Reloj, mezcla, ruteo y restricciones de tiempo real. |
| [Testing](docs/TESTING.md) | Gates locales, matriz de emulador y secuencia física. |
| [Checklist de release en dispositivo real](docs/REAL_DEVICE_RELEASE_CHECKLIST.md) | Casos físicos repetibles y evidencia que debe registrarse en privado. |
| [Releases](docs/RELEASES.md) | Versionado, firma, assets y contrato del actualizador. |
| [Changelog](CHANGELOG.md) | Cambios por versión. |

## Contribuir y reportar problemas

Las contribuciones y el feedback son bienvenidos. Antes de abrir un PR, lee [CONTRIBUTING.md](CONTRIBUTING.md) y ejecuta los gates locales. Para bugs, usa el [formulario de reporte](https://github.com/thomrnowtea/livetracks/issues/new?template=bug_report.yml); para propuestas, usa el [formulario de feature](https://github.com/thomrnowtea/livetracks/issues/new?template=feature_request.yml).

No publiques vulnerabilidades, credenciales, archivos de audio privados ni datos de dispositivos en un issue. Sigue [SECURITY.md](SECURITY.md) para reportes sensibles.

## Créditos y licencia

Creado y mantenido por [thomrnowtea](https://github.com/thomrnowtea). Las atribuciones de dependencias y tipografías están en [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

El repositorio es público para permitir su inspección y colaboración, pero actualmente **no concede una licencia general sobre el código fuente**. Hasta que exista un archivo `LICENSE`, se reservan los derechos aplicables; público no significa automáticamente open source.
