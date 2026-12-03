# Verificación — 3 de diciembre de 2026

- `assembleDebug assembleDebugAndroidTest lintDebug`: BUILD SUCCESSFUL, JDK 17 / SDK 35.
- Lint: 0 errores y 8 advertencias (orientación, Canvas, textos y accesibilidad). No equivale a una auditoría completa de seguridad o accesibilidad.
- Receptor Windows: 21 pruebas correctas; autenticación, PIN inválido, cliente ocupado, Unicode, modificadores, botones mantenidos, liberación y cierre. Se simula la inyección: no se opera el escritorio real.
- APK original 1.2 ejecutado en emulador Android API 34: PASS en PIN incorrecto, conexión TCP, doble toque, arrastre/cancelación, scroll lento, órbita/desplazamiento/arrastre derecho, botón con segundo dedo, revisión/confirmación/cancelación de dictado, fragmentación Unicode, cuatro reconexiones y desconexión inactiva.
- El SHA-256 del APK recompilado coincide con el APK original publicado. Firma de APK v2 verificada con `apksigner`.
- Código y paquete del receptor revisados para excluir runtime, configuración local, IP/SSID personales, registros y claves. El configurador publicado no cambia automáticamente la categoría de ninguna red.

## Pendiente de prueba real

El reconocedor de voz se simula en instrumentación; falta comprobar el micrófono real, los gestos en la configuración de Blender del usuario y la experiencia completa en su teléfono. La versión 1.1 tenía una prueba previa en el teléfono; eso no certifica todos los flujos de 1.2.

El PIN no cifra la conexión. Esta entrega es una prueba para LAN privada de confianza; no está diseñada para exposición a Internet. No se incluye el antiguo ZIP completo porque contenía `local.properties`, registros y un runtime de Python empaquetado.
