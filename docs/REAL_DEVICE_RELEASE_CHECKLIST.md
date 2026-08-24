# Checklist de release en dispositivo real

Esta plantilla convierte una prueba informal en evidencia repetible. Completa una copia privada por dispositivo y release. No subas al repositorio el modelo, número de serie, nombres de archivos privados, capturas, videos ni logs con datos personales.

## Encabezado privado de la sesión

- Release/tag:
- Fecha y hora:
- Identificador local del dispositivo:
- Versión de Android:
- ABI reportada:
- Salida usada: parlante / auriculares / DAC USB-C / interfaz USB:
- Energía externa, hub o adaptador:
- Set de prueba y duración total:
- Resultado general: APROBADO / APROBADO CON OBSERVACIONES / FALLÓ:

Para cada caso registra: `PASS/FAIL`, pasos exactos, resultado esperado, resultado observado, orientación, salida de audio, formato/duración/sample rate de los archivos, si se reproduce siempre o de forma intermitente, y el minuto/segundo del fallo. Conserva captura, video y `logcat` sólo en la carpeta privada de QA.

## 1. Instalación y actualización

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Instalación limpia | Instalar `LiveTracks.apk` y abrirla desde el instalador y el launcher. | Aparece una sola app, abre sin pantalla vacía ni crash y muestra la versión correcta. | PASS/FAIL, versión mostrada, tiempo hasta UI usable. |
| Actualización alpha.8 → alpha.9 | Con alpha.8 firmada instalada y un proyecto guardado, buscar actualizaciones, descargar e instalar alpha.9. | Detecta alpha.9, valida el APK, Android confirma la instalación y el proyecto sigue presente. | PASS/FAIL, pasos de permiso de fuente desconocida, tiempo de descarga/instalación, datos preservados. |
| Reinicio posterior | Forzar cierre y abrir dos veces. Reiniciar el teléfono y abrir otra vez. | No vuelve a analizar ondas válidas, no pierde proyectos ni preferencias y no queda un update fantasma. | PASS/FAIL, tiempo de arranque y cualquier regeneración visible. |

## 2. Proyectos, playlist e importación

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| CRUD seguro | Crear un proyecto temporal, renombrarlo, añadir dos pistas master, reordenarlas y borrar sólo el proyecto temporal. | Cada cambio persiste después de relanzar; ningún otro proyecto cambia. | PASS/FAIL y operación que no persistió. |
| Formatos | Importar al menos un WAV y, si están disponibles, MP3, M4A/AAC, FLAC y OGG. | Cada formato compatible obtiene duración, onda y reproducción; un archivo inválido falla de forma explícita. | Formato, codec, canales, sample rate, duración y resultado. |
| Stem vacío | Crear un stem sin archivo con duración manual. | Reserva exactamente esa región sin obligar a seleccionar audio. | Duración configurada/observada. |
| Reemplazo por doble toque | Seleccionar el stem A y hacer doble toque directamente sobre el stem B; elegir otro archivo. | Se reemplaza B, nunca A. El nombre, duración y onda corresponden al archivo nuevo. | Stem seleccionado, stem tocado y stem realmente reemplazado. |
| Caché de ondas | Esperar todas las ondas, cerrar y abrir la app dos veces. | Las ondas aparecen desde caché sin quedar en “Analizando”. | Tiempo de primera carga y de ambos relanzamientos. |

## 3. Timeline y edición

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Cursor | Arrastrar la flecha a inicio, medio y final durante Stop y Play. | Permanece donde se suelta dentro de los límites y el transporte parte desde allí. | Posición solicitada/observada y si volvió a cero. |
| Zoom centrado | Colocar el cursor lejos del inicio y usar Zoom In/Out. | La vista conserva el cursor como ancla; no salta al comienzo. | Zoom y desplazamiento observado. |
| Snap | Probar 250/100/50/10 ms con Snap activo y luego libre. | Con Snap cae en la unidad visible; sin Snap conserva una posición fuera de grilla. | Unidad, offset esperado/real y persistencia tras relanzar. |
| Split y extracción | Dividir un stem y extraer el segundo clip a una pista master independiente. | No destruye el original; la nueva pista posee metrónomo propio y Undo/Redo revierte/reaplica correctamente. | Punto de corte, duraciones y resultado de Undo/Redo. |
| Marcas y voz | Crear Intro/Verso/Estribillo/Puente, moverlas y habilitar voz. | La marca queda en el frame correcto; la voz se oye sólo por MONITOR con el adelanto configurado. | Tipo, posición, lead beats, voz disponible y salida real. |
| Metrónomo | Cambiar BPM decimal, compás no preset, TAP y visibilidad de grilla. | Click y líneas siguen el nuevo tempo/compás; el cambio persiste y puede ocultarse. | BPM/compás configurado, BPM calculado por TAP y deriva observada. |
| Stem de referencia | Elegir un stem de click como referencia y volver al click nativo. | Existe una sola referencia; no se envía a MAIN y el cambio no altera otras pistas. | Stem elegido y ruteo MAIN/MONITOR. |

## 4. Transporte, playlist y modo espectáculo

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Modo editable | Hacer doble toque sobre una pista de la playlist. | Abre su Timeline sin empezar a reproducir. | Pista abierta y estado del transporte. |
| Modo espectáculo | Un toque sobre una pista y luego doble toque sobre otra. | Un toque arma; doble toque selecciona y reproduce inmediatamente. | Estado ARMED/LIVE y latencia percibida. |
| Continuidad | Reproducir dos pistas consecutivas hasta el final. | La segunda comienza automáticamente; la última se detiene sin volver a la primera. | Pausa medida entre pistas, salto o corte audible. |
| Controles | Probar Previous, Play/Pause, Stop y Next en los límites de la lista. | Todos actúan sobre la pista visible; Stop vuelve a cero y Previous/Next no reproducen solos. | Acción y resultado. |
| Portrait/landscape | Repetir playlist y modo espectáculo en ambas orientaciones. | Controles completos, márgenes legibles, scroll operativo y progreso visible. | Elemento cortado, inaccesible o demasiado pequeño. |

## 5. Audio, mixer y calidad

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Inicio sincronizado | Reproducir 2, 4 y 8 stems con ataques alineados y offsets distintos. | Entran en el frame configurado sin corrimientos progresivos. | Cantidad de stems, offset, deriva y minuto de aparición. |
| Ganancia y paneo | Recorrer faders, PAN, Mute, Solo y sends MAIN/MONITOR. | Cambio suave, sin clicks digitales; centro y extremos corresponden a la salida. | Canal, control, valor y anomalía. |
| Calidad | Escuchar cada stem solo y luego la mezcla a nivel conservador. | Sin audio roto, distorsión inesperada, repetición, dropout ni cambio de velocidad. | Archivo, posición exacta y salida donde ocurrió. |
| Click seguro | Probar click nativo y referencia con MAIN audition apagado/encendido. | Por defecto el click no llega a MAIN; MONITOR sí lo recibe. | Salida física donde se oyó cada señal. |

## 6. Modo exclusivo e interrupciones

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Activación | Con audio sonando, habilitar Modo Exclusivo y bloqueo de pantalla desactivado. | Las notificaciones se silencian, LiveTracks sigue audible y la pantalla permanece encendida. | Estado DND, volumen antes/después y cualquier mute. |
| Stop/Pause/Panic | Salir mediante Pause, Stop y Panic en corridas separadas. | Restaura la política previa y nunca deja el stream multimedia muteado. | Política/volumen previo y posterior. |
| Interrupción | Recibir llamada, alarma o pérdida de foco simulada/real. | El transporte se detiene de forma segura y no reanuda solo al recuperar foco. | Tipo de interrupción y estado final. |
| Proceso interrumpido | Con el modo activo, cerrar el proceso y volver a abrir. | Recupera la política previa sin pisar un cambio posterior hecho por el usuario. | Política antes, durante y después. |

## 7. Rutas físicas y seguridad

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Parlante/auriculares | Probar una mezcla corta en cada salida. | Abre la salida correcta y mantiene reproducción estable. | Ruta reportada/real, sample rate y canales. |
| Stereo Split | En un DAC estéreo identificar MAIN y MONITOR, luego invertir. | L/R corresponden al modo elegido y el cambio detiene/revalida la salida. | Cableado, canal MAIN y canal MONITOR. |
| USB | Conectar interfaz y comparar canales reportados con los realmente audibles. | La app no afirma más canales que los abiertos y no cambia rutas durante Play sin detenerse. | Canales reportados, abiertos y audibles. |
| Desconexión | Desconectar USB durante reproducción. | Se detiene, muestra UNSAFE y el click no salta al parlante del teléfono. | Tiempo de reacción y cualquier audio residual. |

## 8. Estabilidad y límites

| Caso | Procedimiento | Debe ocurrir | Anotar |
|---|---|---|---|
| Soak | Ejecutar sesiones de 5, 30 y 60 minutos con 2/4/8 stems. | Transporte continuo, UI operable y sin crecimiento sostenido de memoria. | Duración, stems, RAM inicial/final, temperatura, batería, xruns/dropouts/crash. |
| Segundo plano/pantalla | Alternar pantalla, otra app y regreso según el flujo permitido. | La app comunica cualquier detención; nunca queda “LIVE” sin audio real. | Acción del sistema y estado UI/audio. |
| ARM 32 bits | Si el equipo reporta `armeabi-v7a`, empezar con un WAV corto y aumentar gradualmente. | Instala/abre; rechaza de forma segura el presupuesto PCM superior a 192 MiB sin crash. | ABI, memoria, tamaño agregado y mensaje mostrado. |

## Cierre privado

- Bugs bloqueantes encontrados:
- Bugs no bloqueantes:
- Logs/capturas guardados en:
- Repetición mínima del fallo:
- ¿Apta para ensayo?: SÍ / NO
- ¿Apta para show en vivo?: SÍ / NO
- Próxima acción y responsable:
