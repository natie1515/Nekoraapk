# Nekora Social
Aplicaciones Android y Windows conectadas a https://nekora.optishield.uk/.

## Firma permanente de Android (configuración única)
Genera o conserva una clave PKCS12 privada: alias `nekora`, contraseña del almacén igual a la de la clave. Nunca la subas al repositorio ni la publiques.

En Settings → Secrets and variables → Actions, crea dos secretos del repositorio:
- `NEKORA_KEYSTORE_B64`: contenido base64 del archivo PKCS12.
- `NEKORA_KEYSTORE_PASSWORD`: contraseña de ese almacén.

Ejecuta el workflow **Compilar Nekora Android y Windows** (Run workflow). Si los secretos existen, compila `assembleRelease`, valida la firma con apksigner, y publica `Nekora.apk` en una versión de GitHub y en la descarga permanente:
https://github.com/natie1515/Nekoraapk/releases/download/android-latest/Nekora.apk

Si faltan secretos, el workflow crea un artefacto release sin firmar junto a apksigner para una firma local, que no se publica como oficial. El código de versión aumenta con cada ejecución. Guarda la misma clave y contraseña en una ubicación privada de respaldo; no generes otra para futuras versiones.

**Una sola migración:** una APK debug anterior de GitHub tenía otra firma. Android no permite actualizarla con una llave diferente, por lo que esa instalación anterior puede requerir desinstalar una vez. Las siguientes APK firmadas con esta misma clave se instalan encima.

## Notificaciones Android
Al abrir la APK, autoriza las notificaciones. Una conexión nativa visible permanece activa en segundo plano mientras hay sesión, y muestra los nuevos mensajes de los chats. Al tocar un aviso se abre su conversación. Se puede pausar desde el aviso persistente; abrir Nekora lo reanuda. El servidor debe tener la ruta autenticada `/api/android/notifications` y el flujo `/api/chat/inbox-live`.

No hay dependencias de Firebase ni claves externas. Samsung/Xiaomi pueden suspender la conexión por ahorro de batería; permite actividad en segundo plano para Nekora si deseas disponibilidad prolongada. La conexión no garantiza avisos tras forzar detención, reiniciar el dispositivo o cuando Android mata el servicio. Para ello se necesita un servicio push como FCM.

## Windows
La compilación Windows se mantiene en el mismo workflow y entrega Nekora-Setup.exe como artefacto.
