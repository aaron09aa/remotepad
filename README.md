# RemotePad 1.2

Control de Windows desde Android: trackpad, teclado, dictado con revisión y gestos para Blender. Proyecto de **Aaron Alvarado**. Incluye la app Android y el receptor de Windows escrito en Python, sin dependencias externas de Python.

**Estado: compilación de prueba para una red local de confianza.** [Descargas de prueba](https://github.com/aaron09aa/remotepad/releases). Android 8+; Windows con Python 3.10+ (64 bits recomendado).

## Qué hace

- Trackpad, doble toque, arrastre y scroll con dos dedos; botones izquierdo, central y derecho mantenidos.
- Teclado Unicode, modificadores y teclas físicas para atajos.
- Dictado mediante el reconocedor de Android: permite revisar, editar o cancelar antes de enviar texto a Windows.
- Panel Blender: órbita, desplazamiento, zoom, vistas y accesos G/R/S, Tab, Esc y deshacer.
- PIN aleatorio por inicio, un cliente autenticado y liberación de entradas al desconectar o cancelar.

El teléfono envía eventos por TCP; el receptor los convierte en entradas de Windows. El audio del dictado no se envía al receptor. El servicio de reconocimiento de Android puede usar Internet según su proveedor y configuración.

## Probar

1. Descarga el APK marcado **prueba** y el ZIP **Windows-receiver-source** desde Releases. El ZIP del receptor contiene código y lanzadores, sin Python incluido. Instala Python desde [python.org](https://www.python.org/downloads/windows/).
2. Extrae el receptor y ejecuta `windows/INICIAR_REMOTE_PAD.bat`. Consulta la dirección IPv4 de tu equipo con `ipconfig` y el PIN que muestra el receptor.
3. Conecta Android y Windows a la misma red privada de confianza. Introduce la IPv4, el puerto `48765` y el PIN en la app.
4. Si el firewall bloquea la conexión, revisa que Windows clasifique tu red de confianza como **Privada**. Opcionalmente ejecuta `windows/CONFIGURAR_RED.bat` como administrador; limita la regla a redes privadas y a la subred local.
5. Cierra el receptor con **Ctrl+C** para liberar entradas.

El dictado escribe en la ventana que tenga el foco. En Blender, sitúa primero el cursor sobre la vista 3D; los gestos usan sus atajos predeterminados. Cierra el panel Blender para volver a la escritura Unicode normal.

## Límites de seguridad y uso

- **El PIN autentica, pero el tráfico no está cifrado.** Úsalo únicamente en una LAN de confianza; no abras el puerto en el router ni lo expongas a Internet.
- El acceso permite escribir y mover el cursor de Windows. No compartas el PIN ni uses Wi-Fi público.
- No controla el escritorio seguro de UAC ni ventanas con privilegios superiores. No requiere instalar un controlador.
- Si se corta una transmisión de dictado, revisa el campo antes de reenviarla para evitar texto duplicado. Límite: 4096 unidades UTF-16 por envío, conservando pares Unicode.
- Los APK usan firma de depuración. Una recompilación con otra clave puede impedir actualizar una instalación existente; respalda tus datos antes de desinstalar. No se distribuyen claves de firma.

## Compilar y verificar

Requisitos: JDK 17, SDK Android 35 y Gradle 8.9 mediante el wrapper incluido. Define `ANDROID_HOME` o configura `android/local.properties` en tu equipo; ese archivo no se publica.

```powershell
cd android
.\gradlew.bat assembleDebug assembleDebugAndroidTest lintDebug
```

En Linux/macOS: `bash gradlew assembleDebug assembleDebugAndroidTest lintDebug` desde `android/`.

Pruebas del receptor, con eventos de entrada simulados:

```powershell
cd windows
python -m unittest -v test_receiver
```

Instrumentación en un emulador Android de desarrollo:

```text
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.remotepad.app.test/com.remotepad.app.SmokeInstrumentation
```

Consulta [VALIDATION.md](VALIDATION.md) para distinguir las comprobaciones automáticas de las pruebas pendientes en dispositivos y Blender.

## Licencias

Código original de RemotePad: [aviso de derechos reservados](LICENSE). Esta publicación no asigna una licencia de código abierto al código original. El wrapper de Gradle conserva su licencia Apache 2.0; consulta [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). No es un producto oficial de Blender, Google ni Microsoft.
