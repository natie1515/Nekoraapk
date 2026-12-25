# Nekora

Aplicaciones de Nekora Social para Android y Windows. Abren Inicio en https://nekora.optishield.uk/#home y conservan la navegación y el diseño web original.

- Android: WebView nativa, sesiones persistentes, selector de archivos, micrófono y cámara con permisos del sistema.
- Windows x64: Electron sin barra de navegación adicional, con controles nativos de ventana, aislamiento de contenido web y fondo acrílico cuando Windows lo admite. Atajos: Alt + flecha izquierda (Atrás), F5 o Ctrl + R (recargar).

## Instalación

1. Abre [Actions](https://github.com/natie1515/Nekoraapk/actions).
2. Selecciona **Compilar Nekora Android y Windows**, ejecuta **Run workflow** si no hay una compilación automática.
3. Descarga los artefactos **Nekora-Android** (Nekora.apk) o **Nekora-Windows** (Nekora-Setup.exe) de una ejecución exitosa.
4. Extrae el ZIP del artefacto e instala.

La APK está firmada en modo debug. Para actualizar instalaciones distribuidas a largo plazo, configura una clave de firma permanente. El instalador Windows no tiene certificado de firma; SmartScreen puede mostrar un aviso. El efecto acrílico del sistema depende de Windows; el contenido conserva los estilos propios de Nekora Social. La aplicación requiere conexión al servidor de Nekora; el rendimiento de mensajes y multimedia depende también de ese servidor.

## Compilación local

Android: JDK 17, Android SDK 35 y Gradle 8.9; ejecuta `gradle -p android :app:assembleDebug`.

Windows: Node.js 22; dentro de `desktop`, ejecuta `npm install` y `npm run build:win`.
