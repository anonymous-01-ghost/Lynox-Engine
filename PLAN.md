# Lynox Engine — Plan maestro

## Objetivo

Construir y mantener una biblioteca Kotlin Multiplatform propia para Android, iOS y PC/JVM, integrada directamente en cada aplicación. El motor no requiere un backend de Lynox, Google Cloud, una clave de YouTube Data API ni tokens de IA.

El core es neutral y los adaptadores son independientes por fuente. La compatibilidad se declara por separado para extracción, compilación de plataforma e integración de reproducción.

## Principios

1. Biblioteca in-process, sin servidor obligatorio.
2. Core neutral respecto a proveedores y transporte.
3. Kotlin Multiplatform: Android, iOS y JVM.
4. URLs temporales de streams fuera de la caché de metadatos.
5. Cancelación de coroutines propagada sin convertirla en errores ordinarios.
6. Pruebas automatizadas y validación de reproducción antes de declarar compatibilidad.
7. Cumplir los métodos de acceso permitidos por cada fuente; no evadir DRM, autenticación, paywalls ni controles de acceso.
8. Lynox Engine mantiene implementación 100 % propia: no usa ni incorpora dependencias, submódulos, binarios ni código de extractores de terceros. La lógica de extracción, el parser del player y el puente de ejecución JavaScript pertenecen al proyecto.

## Arquitectura

- **Core común:** modelos, validación, resultados tipados, caché y contratos.
- **Providers:** implementaciones inyectables para búsqueda, metadatos y catálogo.
- **MediaResolver:** contrato de resolución de URL a ResolvedMedia y variantes MediaStream.
- **Source adapters:** lógica específica de cada fuente, aislada del core.
- **Transporte de plataforma:** clientes HTTP nativos inyectados.
- **Playback:** integración específica con Media3/Android, AVFoundation/iOS y un reproductor JVM.

## Estado comprobado del repositorio

### Implementado

- Proyecto KMP con targets Android, iOS (arm64, simulator arm64 y x64) y JVM.
- Contratos inyectables SearchProvider, MetadataProvider y CatalogProvider.
- Modelos neutrales para media, canales, playlists y paginación con tokens opacos.
- EngineResult y errores tipados.
- Caché LRU con TTL, protegida para acceso concurrente; solo se cachean resultados exitosos.
- MediaResolver, ResolvedMedia, MediaStream y LynoxEngine.resolveMedia(). Las URLs de reproducción no se guardan en la caché del motor.
- DirectUrlMediaResolver para URLs directas HTTP(S) de archivos multimedia reconocidos.
- Selector de streams por calidad, bitrate, resolución, MIME, codec, idioma, AUTOSELECT y capacidades.
- Descubrimiento de capacidades de codecs en Android mediante MediaCodecList y en iOS mediante AVFoundation.
- Parser HLS master en commonMain, incluyendo variantes, audio renditions, idioma, etiquetas, DEFAULT/AUTOSELECT y subtítulos.
- HlsManifestResolver con transporte inyectable, validación de respuestas y propagación de cancelación.
- Clientes HTTP nativos para Android, JVM e iOS con timeout y límites de respuesta.
- Adaptador propio de YouTube: YouTubeSearchProvider, YouTubeMetadataProvider y YouTubeMediaResolver.
- Resolución YouTube mediante InnerTube, visitorData, cliente VISIONOS y extracción de formatos; la carga de base.js y las transformaciones de firma/parámetro n se realizan bajo demanda cuando son necesarias.
- El cliente VISIONOS es un perfil de cliente de YouTube InnerTube; es configuración propia del motor y no implica compatibilidad con Apple Vision Pro.
- Pruebas comunes del parser y extractor YouTube, incluyendo formatos, cipher, transformaciones, fallback del player script, cliente InnerTube y visitorData. Se agregaron casos para expiración del stream y respuesta HTTP rechazada.
- Pruebas comunes de parser HLS, selector, resolver, caché y contratos; pruebas JVM del cliente HTTP.

### Integración funcional confirmada

- LynoxMusic consume Lynox Engine como biblioteca externa Maven/JitPack.
- La aplicación usa AndroidYouTubeMediaResolver y LynoxEngine.resolveMedia() para resolver la reproducción.
- El usuario confirmó búsqueda y reproducción real desde la APK compilada.
- Esta confirmación corresponde a la integración Android probada por el usuario; no demuestra todavía reproducción en iOS ni JVM.

### CI y compilación

El workflow de GitHub Actions valida JVM tests, ensamblado de Android, compilación JVM, publicaciones Maven y construcción de XCFramework para iOS. La ejecución exitosa más reciente debe consultarse en Actions para el SHA vigente; una compilación de framework no equivale a una prueba de reproducción en dispositivo.

## Pendientes para completar la biblioteca

### 1. Robustez del adaptador YouTube

- Ampliar pruebas de errores transitorios, respuestas incompletas, límites HTTP y cancelación.
- LynoxMusic ahora conserva la expiración del stream seleccionado y, ante HTTP 410 o HTTP 403 únicamente cuando la expiración registrada ya pasó, vuelve a preparar una vez el elemento de reproducción para solicitar una URL nueva. No repite indefinidamente ni trata cualquier HTTP 403 como expiración.
- Pendiente: validar ese ciclo completo en dispositivo Android con una URL expirada y comprobar que la posición de reproducción se conserva.
- Ampliar pruebas de errores transitorios, respuestas incompletas, límites HTTP y cancelación.
- Mantener las pruebas de player script desacopladas de la red y actualizar fixtures cuando cambie el reproductor de YouTube.
- Verificar la política de acceso y los requisitos aplicables de la fuente antes de distribuir el adaptador.

### 2. Reproducción e integración por plataforma

- **Android:** reproducción de YouTube en LynoxMusic confirmada por el usuario. Completar pruebas automatizadas de integración y regresión.
- **iOS:** queda expresamente pendiente. Todavía no existe una aplicación iOS de LynoxMusic para integrar o probar el motor; no invertir trabajo de integración ni declarar compatibilidad hasta que exista esa aplicación.
- **JVM/PC:** queda expresamente pendiente. Todavía no existe una aplicación de escritorio para integrar o probar el motor; no invertir trabajo de integración ni declarar compatibilidad hasta que exista esa aplicación.
- Prioridad actual: mantener estable y probar la integración Android existente. Retomar iOS y PC cuando existan sus aplicaciones.

### 3. Calidad y distribución

- Ampliar fixtures anonimizados y pruebas negativas/de red.
- Validar redirects, expiración, errores transitorios y cancelación por plataforma.
- Versionar la API pública y documentar compatibilidad.
- Decidir licencia antes de distribución externa.
- Publicar y probar AAR, XCFramework y JAR con instrucciones reproducibles.

## Criterio de finalización

Lynox Engine se considera extractor de una fuente cuando su adaptador propio resuelve esa fuente, devuelve variantes válidas, maneja errores y expiración, pasa pruebas automatizadas y reproduce correctamente en cada plataforma declarada compatible.

LynoxMusic conserva su integración actual con Lynox Engine. La compatibilidad Android confirmada no se extrapola automáticamente a iOS o JVM.
