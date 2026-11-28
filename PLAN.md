# Lynox Engine — Plan maestro

## Objetivo

Construir una biblioteca Kotlin Multiplatform propia para Android, iOS y PC/JVM, integrada directamente en cada aplicación. El motor no debe requerir un backend de Lynox, Google Cloud, una clave de YouTube Data API ni tokens de IA.

La meta es disponer de un core neutral y adaptadores independientes por fuente. No se declarará una fuente compatible hasta que su adaptador, sus pruebas y la integración de reproducción estén verificados.

## Principios

1. Biblioteca in-process, sin servidor obligatorio.
2. Core neutral respecto a proveedores y transporte.
3. Kotlin Multiplatform: Android, iOS y JVM.
4. URLs temporales de streams fuera de la caché de metadatos.
5. Cancelación de coroutines propagada sin convertirla en errores ordinarios.
6. Pruebas automatizadas y validación de reproducción antes de declarar compatibilidad.
7. Cumplir los métodos de acceso permitidos por cada fuente; no evadir DRM, autenticación, paywalls ni controles de acceso.
8. No retirar NewPipe de LynoxMusic hasta que exista una alternativa propia legalmente utilizable, funcional y con paridad comprobada.

## Arquitectura

- **Core común:** modelos, validación, resultados tipados, caché y contratos.
- **Providers:** implementaciones inyectables para búsqueda, metadatos y catálogo.
- **MediaResolver:** contrato de resolución de URL a ResolvedMedia y variantes MediaStream.
- **Source adapters:** lógica específica de cada fuente, aislada del core.
- **Transporte de plataforma:** clientes HTTP nativos inyectados, sin imponer Ktor ni otro stack al core.
- **Playback:** integración específica con Media3/Android, AVFoundation/iOS y un reproductor JVM.

## Estado comprobado del repositorio

### Implementado

- Proyecto KMP con targets Android, iOS (arm64, simulator arm64 y x64) y JVM.
- Contratos inyectables SearchProvider, MetadataProvider y CatalogProvider.
- Modelos neutrales para media, canales, playlists y paginación con tokens opacos.
- EngineResult y errores tipados.
- Caché LRU con TTL, protegida para acceso concurrente; solo se cachean resultados exitosos.
- MediaResolver, ResolvedMedia, MediaStream y LynoxEngine.resolveMedia().
- DirectUrlMediaResolver: clasifica URLs directas HTTP(S) de archivos multimedia reconocidos; no extrae páginas de servicios ni realiza requests.
- Selector de streams con criterios de calidad, bitrate, resolución, MIME, codec, idioma, AUTOSELECT y capacidades.
- Descubrimiento de capacidades de codecs en Android mediante MediaCodecList y MIME/formats en iOS mediante AVFoundation. La integración específica con renderers de Media3 y un reproductor desktop siguen pendientes.
- Parser HLS master en commonMain, incluyendo variantes, audio renditions, idioma, etiquetas, DEFAULT/AUTOSELECT y subtítulos referenciados.
- HlsManifestResolver con transporte inyectable, validación de respuestas y propagación de cancelación.
- Clientes HTTP nativos para Android, JVM e iOS con timeout y límites de respuesta; JVM tiene pruebas de integración HTTP local.
- Pruebas comunes de parser, selector, resolver, caché y contratos; pruebas JVM del cliente HTTP.
- Documentación de API, arquitectura, networking, HLS, integración, seguridad y migración.

### Validación CI más reciente

Commit `aef9495a172d81b7683a753737f7f8b90bfd4b9f` — GitHub Actions run [46168648874](https://github.com/anonymous-01-ghost/Lynox-Engine/actions/runs/46168648874): **SUCCESS**.

- JVM tests: success.
- Android library assembly: success.
- Desktop JVM compilation: success.
- Maven publications validation: success.
- iOS device/simulator XCFramework build: success.

El workflow se corrigió para usar el Gradle Wrapper 9.9.2, marcarlo ejecutable en ambos jobs y ejecutar `:lynox-engine:assemble` para el target Android KMP. La actualización posterior de documentación está en validación en el run [46169288448](https://github.com/anonymous-01-ghost/Lynox-Engine/actions/runs/46169288448).

Esta validación confirma los jobs de CI, no la reproducción en dispositivos físicos ni la sustitución del proveedor YouTube de LynoxMusic.

## Pendiente para llegar al producto

### 1. Adaptador real de fuente

- Elegir una fuente y un método de acceso permitido.
- Documentar los tipos de URL y formatos admitidos.
- Implementar el adaptador en módulo separado, sin contaminar el core.
- Añadir fixtures anonimizados, parser tests, casos negativos y pruebas de red.
- Definir expiración y renovación de resultados temporales.
- No confundir una API de búsqueda/metadatos con un extractor de streams.

La YouTube Data API oficial entrega datos y metadatos, no URLs directas de audio/video. El core actual no implementa extracción de YouTube. No se debe afirmar que reemplaza NewPipe ni que resuelve URLs de YouTube.

### 2. Reproducción e integración

- Android: integrar capacidades reales de Media3 y validar reproducción.
- iOS: wrapper Swift, AVPlayer y validación en dispositivo.
- PC/JVM: seleccionar reproductor y validar capacidades.
- Crear samples consumidores que integren la biblioteca como dependencia.

### 3. Calidad y distribución

- Ampliar pruebas con fixtures reales anonimizados.
- Validar expiración, errores transitorios, redirects y cancelación por plataforma.
- Versionar la API pública y documentar compatibilidad.
- Decidir licencia antes de distribución externa.
- Publicar artefactos AAR, XCFramework y JAR con instrucciones reproducibles.

## Criterio de finalización

Lynox Engine solo se considerará extractor de una fuente cuando un adaptador real pueda resolver esa fuente mediante acceso permitido, devuelva variantes válidas, maneje errores y expiración, pase pruebas automatizadas y reproduzca correctamente en cada plataforma declarada compatible.

LynoxMusic conservará su integración actual hasta que el reemplazo supere pruebas de paridad y reproducción.