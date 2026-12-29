# Estante · proyecto Android

Contenedor nativo mínimo (Java, sin AndroidX, sin Gradle) que carga la app web de `../app` en un WebView. La guía completa está en el [README principal](../README.md).

## Compilar

```bash
# Requisitos: JDK 17+ y Android SDK con platforms;android-34 y build-tools;36.0.0
export ANDROID_HOME="$HOME/android-sdk"
./build.sh            # copia ../app a assets/www, compila, firma y verifica
./build.sh --no-sync  # usa el assets/www que ya haya
```

Salida: `../Estante.apk` y `../apk/Estante-2.0.apk` (y una copia en `build/Estante.apk`). Las versiones anteriores se conservan en `../apk/` (`Estante-1.0.apk` … `Estante-1.8.apk`).

Pasos que hace el script:

1. `aapt2 compile` + `aapt2 link` (recursos, `AndroidManifest.xml`, assets de `assets/www`).
2. `javac` de `src/` + `R.java` generado.
3. `d8` → `classes.dex`.
4. `zipalign -p 4`.
5. `apksigner sign` con `keystore/estante-release.jks` (se genera solo la primera vez).

## Archivos

- `src/com/alefthau/estante/MainActivity.java`: WebView, origen virtual `https://appassets.androidplatform.net/` (interceptado en `shouldInterceptRequest`), selector de archivos múltiple (`onShowFileChooser`), **selector de carpeta con subcarpetas** y puente `EstanteAndroid`, **guardado de la copia de seguridad** (`saveBackup`), **puente de red para Drive y Box y para los catálogos OPDS** (`netOpen`, `netRead`, `netClose`), **almacén seguro de la clave de OpenRouter** (`secretSave`, `secretGet`, `secretDelete`, con Android Keystore), **carpeta de copias y descargas** (`pickDownloadFolder`, `writeDownloadFile`, `listDownloadFiles`, `deleteDownloadFile`…), **widget** (`updateWidget`) y apertura por `estante://…`, botón atrás (`estante:back`), apertura de enlaces externos en el navegador.
- `src/com/alefthau/estante/WidgetProvider.java`: widget nativo de la pantalla de inicio «Estante · Lecturas y notas» (4×3, redimensionable): lee la instantánea JSON, guarda las portadas en `filesDir/widget/` y pinta `res/layout/widget_estante.xml` con `RemoteViews` según el tamaño que le comunica Android.
- `src/com/alefthau/estante/AssetMap.java`: mapeo de rutas y tipos MIME, sin imports de Android (se puede probar en un JVM).
- `AndroidManifest.xml`: `com.alefthau.estante`, versión 2.0 (versionCode 10), minSdk 24, targetSdk 34, permiso INTERNET, pantalla en vertical, receptor del widget `.WidgetProvider` (`APPWIDGET_UPDATE`). Declara `android:fullBackupContent="@xml/backup_rules"` y `android:dataExtractionRules="@xml/data_extraction_rules"`, que excluyen las preferencias `estante_secrets` (la clave de OpenRouter no sale del móvil en el backup de Android).
- `res/`: iconos mipmap `ic_launcher.png` (48, 72, 96, 144 y 192 px) generados desde el icono oficial `../icono/Estante-icono-1024.png`; icono adaptativo (`mipmap-anydpi-v26/ic_launcher.xml`): fondo `drawable-nodpi/ic_launcher_fondo.png` (papel crema liso, sin el libro), primer plano `mipmap-*/ic_launcher_foreground.png` (108 dp, el libro con transparencia al 82 % para caber en los 66 dp de zona segura) y el mismo primer plano como `<monochrome>` para el icono monotema de Android 13+. Tema claro con el color del papel (#F4EBDD) y pantalla de arranque a juego en Android 12+. Del widget: `layout/widget_estante.xml` (4 libros + 2 notas, con todo el contenido en un solo layout que se oculta por partes), `xml/widget_estante_info.xml` (4×3, `resizeMode` horizontal y vertical, sin actualización periódica), `drawable/widget_bg.xml` (fondo crema redondeado) y `drawable/widget_cover.xml` (marco de portada). `values/values.xml` añade `widget_name` y `widget_desc`. Desde la 2.0: `xml/backup_rules.xml` (Android 11 y anteriores) y `xml/data_extraction_rules.xml` (Android 12+), que excluyen `sharedpref` → `estante_secrets.xml`.
- `assets/www/`: copia de `app/`. `build.sh` la regenera en cada compilación; está en el repositorio para que el proyecto se pueda compilar tal cual.

## Importar una carpeta (puente `EstanteAndroid`)

El WebView de Android no admite `<input type="file" webkitdirectory>`, así que la app web (`app/js/folders.js`) usa este puente cuando existe `window.EstanteAndroid`:

| Llamada | Qué hace |
| --- | --- |
| `EstanteAndroid.pickFolder()` | Abre el selector de carpetas del sistema (`ACTION_OPEN_DOCUMENT_TREE`, código de petición `REQ_DIR = 1002`). No devuelve nada: el resultado llega por `window.__estanteFolderPicked(...)`. |
| `window.__estanteFolderPicked(res)` | La llama la app nativa al terminar. `res` es `{ok:true, folder:"Libros", files:[{name:"Libro.epub", path:"Subcarpeta/Libro.epub", size:123456, uri:"content://…"}]}`, o `{ok:false, canceled:true}` si se cierra el selector, o `{ok:false, error:"…"}` si falla. |
| `EstanteAndroid.readUriChunk(uri, posicion, longitud)` | **(1.4, importación perezosa)** Devuelve un trozo del archivo `uri` (el `content://` de la lista) en base64, sin saltos de línea; `""` al llegar al final; `"error:<motivo>"` si no se puede abrir o leer (archivo borrado, permiso retirado…). La página pide 256 KB por trozo. |
| `EstanteAndroid.closeUri(uri)` | Cierra el descriptor abierto de ese `uri`. |
| `EstanteAndroid.readChunk(indice, posicion, longitud)` | Puente antiguo (1.1–1.3), se mantiene: trozo del archivo `indice` de la lista anterior en base64. La página lo usa en «Elegir archivos» (copia completa) y en la importación por carpeta del navegador. |
| `EstanteAndroid.closeFolder()` | Cierra los archivos abiertos con `readChunk` y olvida la lista. |

Con la **importación perezosa (1.4)**, al elegir la carpeta la página (`app/js/folders.js` + `app/js/files.js`) no se trae los archivos enteros: por cada libro pide sólo unos pocos trozos con `readUriChunk` hasta que el lector de cada formato tiene los metadatos y la portada (EPUB: `container.xml`, `.opf` y la imagen de portada; PDF: primeras páginas y diccionario; CBZ: primeras entradas; MOBI: cabecera; DOCX: `document.xml`), y guarda el libro con esos datos, la portada y `ref = {kind:"local", uri, name, size, path}` (sin `fileBlob` ni `content`). Al abrir el libro se vuelven a pedir los trozos, esta vez todos, para pasarlo por el lector. El avance en pantalla es «Indexando X de N · “libro”…».

Cómo funciona por dentro:

1. Al elegir carpeta se pide permiso persistente de lectura (`takePersistableUriPermission`) y se recorre el árbol en un hilo aparte (`EstanteCarpeta`), para no congelar la interfaz.
2. El recorrido es recursivo con `DocumentsContract.buildChildDocumentsUriUsingTree` / `buildDocumentUriUsingTree`: entra en todas las subcarpetas hasta 12 niveles y recoge hasta 3.000 archivos. Sólo se queda con `.epub .pdf .cbz .cbr .docx .doc .mobi .fb2 .txt .md .markdown .rtf .azw3` (mayúsculas o minúsculas); ignora ocultos (`.` y `._…`), imágenes, HTML suelto y los Kindle `.azw/.kfx`. Los `.azw3` entran desde la 2.0 (la app lee los de doble formato sin DRM y rechaza los de sólo KF8 o con DRM).
3. El resultado se manda a la página con `webView.evaluateJavascript` en el hilo principal, con JSON construido con `org.json`.
4. Cada archivo se abre con `ContentResolver.openFileDescriptor` la primera vez que la página pide un trozo y se guarda abierto hasta `closeFolder()`; se lee con `FileChannel.position(posicion)` + `Base64.NO_WRAP`. Los accesos van sincronizados porque `readChunk` se llama desde el hilo del puente JavaScript.
5. `onDestroy` y cada nuevo `pickFolder()` cierran los archivos que quedaran abiertos.

Los nombres de los archivos que llegan a la página son los que se muestran en la estantería; `path` es la ruta relativa dentro de la carpeta elegida (`Cuentos del norte/Parte II/Las aventuras de Tinta.cbz`) y se usa sólo para los avisos.

## Almacén seguro de la clave de OpenRouter (puente `EstanteAndroid.secretSave / secretGet / secretDelete`)

La app web (`app/js/openrouter.js`) guarda la clave de OpenRouter en el **Android Keystore** cuando corre dentro del APK (`window.EstanteAndroid.secretSave` existe); en un navegador usa Web Crypto.

| Llamada | Qué hace |
| --- | --- |
| `EstanteAndroid.secretSave(nombre, valor)` | Cifra `valor` con AES-256-GCM usando una clave del Android Keystore (alias `estante_secret_v1`, creada al primer uso con `KeyGenParameterSpec`, sin salir del Keystore) y un IV aleatorio de 12 bytes; guarda en `SharedPreferences("estante_secrets")` la entrada `s_<nombre>` como `base64(iv):base64(cifrado)` con `commit()`. Devuelve `true` si se guardó o `false` si falló. |
| `EstanteAndroid.secretGet(nombre)` | Descifra y devuelve el valor (`""` si no hay o si falla). |
| `EstanteAndroid.secretDelete(nombre)` | Borra la entrada. Devuelve `true`/`false`. |

La página sólo guarda el nombre `openrouter`. El valor no se registra en el log (en los errores se escribe el nombre de la clase de la excepción) y las preferencias `estante_secrets` están excluidas del backup de Android (`res/xml/backup_rules.xml` y `res/xml/data_extraction_rules.xml`). En el perfil, la app muestra «Clave guardada · Cifrada con el Android Keystore del móvil.» y nunca vuelve a enseñar la clave (sólo Reemplazar y Eliminar). **Verificado en compilación y con un puente simulado (`_work/t30.js`), no en un móvil real.**

## Copia de seguridad (puente `EstanteAndroid.saveBackup`)

El WebView de Android no descarga archivos `blob:` (el `<a download>` de la web no hace nada), así que la copia de seguridad la escribe la parte nativa:

| Llamada | Qué hace |
| --- | --- |
| `EstanteAndroid.saveBackup(nombre, base64)` | Recibe el nombre del archivo (por ejemplo `Estante-copia-2026-12-25.estante`) y el contenido JSON codificado en base64 y lo guarda. Devuelve `"ok:Descargas/Estante/<nombre>"` o `"error:<motivo>"`. |

Cómo funciona por dentro (`MainActivity.FolderBridge.saveBackup`):

0. Antes de llegar aquí, si hay **carpeta de copias y descargas** elegida y el interruptor «Guardar las copias en esta carpeta» está activado, la página (`app/js/backup.js` → `E.Folder.saveBytes`) guarda la copia con `EstanteAndroid.writeDownloadFile(nombre, base64)` y no llama a `saveBackup`. `saveBackup` es el camino de siempre (Descargas), el que se usa cuando no hay carpeta o está desactivada.
1. Limpia el nombre (sólo letras, números, punto, guion y guion bajo) y decodifica el base64.
2. **Android 10 o superior (API 29+)**: inserta el archivo en `MediaStore.Downloads` con `RELATIVE_PATH = Download/Estante`, escribe los bytes y quita la marca `IS_PENDING`. Así aparece en la app Archivos dentro de **Descargas/Estante**, sin pedir permisos de almacenamiento.
3. **Android 7–9 (API 24–28)**: lo escribe en la carpeta de descargas propia de la app (`getExternalFilesDir(DIRECTORY_DOWNLOADS)/Estante`) y avisa al escáner de medios; no necesita permisos. Hay que copiarlo fuera de la carpeta de la app antes de desinstalarla, pues Android borra dicha carpeta.
4. Para **importar** no hace falta puente: el selector de archivos del WebView (`onShowFileChooser`, tipo `*/*`) ya permite elegir el `.estante`, y la página lo lee con `FileReader`.

La app web (`app/js/backup.js`) usa el puente sólo si existe `window.EstanteAndroid.saveBackup`; en un navegador normal descarga el archivo con `<a download>`.

## Cabecera de la app y barras del sistema (v1.3)

La app web ya no dibuja barra de estado ni barra de inicio falsas. En el APK:

- La ventana no es transparente ni va a pantalla completa: la barra de estado del sistema (color del papel, iconos oscuros, `windowLightStatusBar`) y la barra de navegación (también color del papel) quedan fuera del WebView, que se coloca justo debajo. Por eso `env(safe-area-inset-top)` y `env(safe-area-inset-bottom)` valen 0 dentro del WebView, y la cabecera de la app (título · hora real centrada · botón) queda a 10 px de la barra de estado real, sin solaparla ni duplicarla.
- El WebView añade ` EstanteAndroid/2.0` al user-agent; la página lo detecta, pone `body.standalone` y no registra el service worker (los archivos van dentro del APK).
- **La 2.0 añade código nativo**: (1) el **almacén seguro de la clave** (`secretSave`/`secretGet`/`secretDelete`, ver abajo), (2) las extensiones nuevas de libro (`BOOK_EXT` y `mimeOf`: `.txt`, `.md`, `.markdown`, `.rtf`, `.azw3`) y (3) el user-agent `EstanteAndroid/2.0` / `Estante/2.0` (`versionName` 2.0, `versionCode` 10). El puente de red de la 1.6 sirve también para los catálogos OPDS (la página lo usa si existe `EstanteAndroid.netOpen`). El resto de la 2.0 es web (`assets/www`): lector ampliado, anotaciones, biblioteca, formatos nuevos, OPDS y OpenRouter. Diario y Notas no cambian.
- **La 1.8 no cambia código nativo**: el APK 1.8 es el mismo contenedor que el 1.7 con `assets/www` de la app 1.8, los iconos nuevos y el user-agent `EstanteAndroid/1.8` (`versionName` 1.8, `versionCode` 9). Cambian los recursos de icono: `mipmap-*/ic_launcher.png` en las cinco densidades, `mipmap-*/ic_launcher_foreground.png` (nuevo), `drawable-nodpi/ic_launcher_fondo.png` (nuevo, antes era el icono maskable entero) y `mipmap-anydpi-v26/ic_launcher.xml`, que ahora lleva fondo + primer plano + `monochrome`. La app 1.8 cambia sólo la parte web: el logo de la cabecera pasa a ser el icono oficial (`icons/mark-96.png`) y el service worker sube a `estante-v11`.
- **La 1.7 no cambia código nativo**: el APK 1.7 es el mismo contenedor que el 1.6 con `assets/www` de la app 1.7 y el user-agent `EstanteAndroid/1.7` (`versionName` 1.7, `versionCode` 8). La app 1.7 cambia sólo la parte web: el logo de la app (cuadradito terracota con el libro abierto) vuelve a la cabecera, a la izquierda del título, en todas las pantallas con título (librería, carpetas, diario, notas, editor y ficha; el lector no lo lleva), y la librería pasa a tener la cabecera apilada: fecha de hoy con solo día y mes + hora arriba a la izquierda, «Tu estantería» con el logo y el avatar debajo, y debajo el saludo con el nombre del perfil («Buenas noches, Clara.»). En el APK se ve igual, porque todo eso es HTML/CSS/JS dentro de `assets/www`.
- **La 1.6 añade código nativo: el puente de red** (`netOpen`, `netRead`, `netClose`). El APK 1.6 es el contenedor 1.6 (`versionName` 1.6, `versionCode` 7, `EstanteAndroid/1.6`) con `assets/www` de la app 1.6, que reconoce enlaces compartidos de Google Drive y Box en `js/folders.js` y los guarda en `js/files.js` con su descarga directa. Los listados y las descargas de Drive y Box los hace Java (`HttpURLConnection`), no el WebView: Google responde **403** a la descarga directa pedida desde otro sitio (`Sec-Fetch-Site: cross-site`, que manda el WebView) y ni Drive ni Box dan CORS; la petición nativa no lleva esas cabeceras y funciona. En la web (sin puente) quedan los puentes CORS gratuitos (`api.allorigins.win`, `api.codetabs.com`, `proxy.corsfix.com`, `cors.eu.org`), que el 25-dic-2026 estaban caídos, saturados o exigían registrar el dominio. Necesita internet para los listados y las descargas; el APK sigue sin admitir `http://`.
- **La 1.5 no cambia código nativo**: el APK 1.5 es el mismo contenedor con `assets/www` de la app 1.5 (los 7 EPUB de ejemplo completos en `assets/www/js/demo/*.js`, el lector con botones de página, salir y marcapáginas, y la carpeta web por índice HTML en `assets/www/js/folders.js`). `assets/www` va dentro del APK, así que las novelas y los botones funcionan sin conexión. La carpeta web la lee el WebView con `fetch` (mismas reglas CORS que en el navegador) y los libros que añade se descargan al abrirlos, como cualquier libro en la nube; el APK sigue sin admitir `http://`.
- La barra de estado falsa (`MainActivity` no dibuja nada de eso; era HTML/CSS de la página) y el indicador de inicio han desaparecido también del código web (`app/css/estante.css`, `app/js/util.js`).

## Enlaces de Google Drive y Box (puente de red `EstanteAndroid.netOpen / netRead / netClose`)

La app web (`app/js/folders.js` → `readViaProxy`, `app/js/files.js` → `E.netGet`) usa este puente cuando existe `window.EstanteAndroid.netOpen`. Si no existe (navegador), pide el listado a puentes CORS gratuitos y descarga con `fetch`.

| Llamada | Qué hace |
| --- | --- |
| `EstanteAndroid.netOpen(url)` | Abre la dirección con `HttpURLConnection` (timeouts 20 s de conexión y 60 s de lectura, `Accept-Encoding: identity`, `User-Agent: Mozilla/5.0 (Linux; Android 14) Estante/2.0`, sigue las redirecciones de Box), descarga el cuerpo a `getCacheDir()/net_<n>.tmp` (tope 400 MB) y devuelve un JSON: `{ok:true, id, len, type, status}` o `{ok:false, status, error}`. |
| `EstanteAndroid.netRead(id, posicion, longitud)` | Devuelve el trozo pedido del temporal (máximo 256 KB) en base64 sin saltos de línea; `error:<motivo>` si falla. La página pide 256 KB por trozo. |
| `EstanteAndroid.netClose(id)` | Borra el temporal y lo olvida. `onDestroy` cierra los que queden. |

Por qué existe: `drive.google.com` y `app.box.com` no mandan `Access-Control-Allow-Origin`, y además Google responde **403 «Error 403 (Forbidden)»** a `drive.usercontent.google.com/download`, `drive.google.com/uc` y `docs.google.com/uc` cuando la petición lleva `Sec-Fetch-Site: cross-site` (lo manda cualquier navegador y también el WebView, que sirve la app desde `https://appassets.androidplatform.net`); sin esa cabecera, Drive responde 200 con el archivo. Box contesta con una redirección 302 sin `Access-Control-Allow-Origin` a `public.boxcloud.com` (que sí manda CORS), y el navegador exige CORS también en la redirección: `fetch` directo → «Failed to fetch» (comprobado en Chromium). Desde Java no hay CORS ni `Sec-Fetch-Site`, así que los listados (HTML de `embeddedfolderview` en Drive, HTML con el JSON de la carpeta en Box), las descargas y el 403 real de Box (archivo con la descarga desactivada) llegan tal cual.

## Carpeta de copias y descargas (puente `EstanteAndroid`)

En **Tu perfil → Carpeta de copias y descargas** se elige una carpeta del móvil (`ACTION_OPEN_DOCUMENT_TREE`, código `REQ_DL_DIR = 1003`, con permiso persistente de **lectura y escritura**) donde la app guarda las copias de seguridad y los libros de la nube que se descargan al abrirlos. La carpeta (`dl_uri`, `dl_name`) y el interruptor (`dl_enabled`, activado por defecto al elegirla) se guardan en `SharedPreferences("estante")`, así que se recuerdan al cerrar la app.

| Llamada | Qué hace |
| --- | --- |
| `EstanteAndroid.pickDownloadFolder()` | Abre el selector de carpetas. Al volver, la app nativa avisa a la página con `window.__estanteDlFolderPicked({ok, canceled, uri, name, enabled})`. |
| `EstanteAndroid.getDownloadFolder()` | Devuelve JSON `{uri, name, enabled}` con la carpeta elegida (o `{uri:"", name:"", enabled:false}` si no hay). |
| `EstanteAndroid.setDownloadFolderEnabled(bool)` | Activa o desactiva «Guardar las copias en esta carpeta». Devuelve `"ok"`. |
| `EstanteAndroid.writeDownloadFile(nombre, base64)` | Escribe un archivo en la carpeta elegida (o en Descargas si no hay carpeta o está desactivada). Si ya existe uno con ese nombre, lo reemplaza. Devuelve `ok:{uri, name, size, modified}` (JSON) o `error:<motivo>`. |
| `EstanteAndroid.listDownloadFiles()` | Devuelve JSON con la lista de archivos de la carpeta: `[{uri, name, size, modified}]` (fecha en milisegundos). |
| `EstanteAndroid.deleteDownloadFile(uri)` | Borra ese archivo de la carpeta. Devuelve `"ok"` o `"error:<motivo>"`. |

La página (`app/js/files.js`, objeto `E.Folder`) usa estas llamadas: la lista «Archivos creados» se lee siempre de la carpeta real; «Abrir/Activar» en una copia la importa (con la confirmación de combinar/reemplazar de siempre) y en un libro lo abre en el lector; «Eliminar» pide confirmación y borra el archivo de la carpeta. En el navegador no existe este puente y la sección sólo explica que está disponible en la app Android.

## Widget (puente `EstanteAndroid.updateWidget`)

| Llamada | Qué hace |
| --- | --- |
| `EstanteAndroid.updateWidget(json)` | Recibe la instantánea que envía la página (`{v:1, updatedAt, books:[{id, title, author, rating, percent, page, total, cover:"data:image/jpeg;base64,…"}], notes:[{id, title, text, date}]}`). `WidgetProvider.saveSnapshot` guarda `snapshot.json` y las portadas como archivos en `filesDir/widget/`, borra las portadas que ya no se usan y repinta todos los widgets colocados. |
| `window.__estanteOpen(kind, id)` | La llama `MainActivity` cuando el widget lanza un intent `estante://open`, `estante://book/<id>` o `estante://notes`: la página abre la librería, ese libro o Notas. Si la app no estaba abierta, el intent se guarda y se entrega cuando la página termina de cargar (`onPageFinished`). |

El widget (`WidgetProvider`) es un `AppWidgetProvider` declarado en el manifiesto con `android.appwidget.provider` → `res/xml/widget_estante_info.xml` (4×3, redimensionable, sin `updatePeriodMillis`). En `updateWidget(context, mgr, id)` lee `OPTION_APPWIDGET_MIN/MAX_WIDTH/HEIGHT` y decide cuántos libros (1–4) y notas (0–2) pinta; si el alto es menor de 150 dp entra en modo compacto (1 libro, sin rótulo, autor ni porcentaje). Los toques son `PendingIntent` inmutables con las URIs `estante://…`. La instantánea la genera `app/js/widget.js` (con un retardo de 900 ms para agrupar cambios) y se envía también al abrir la app y al cambiar de visibilidad.

## Clave de firma

`keystore/` se crea al compilar y está en `.gitignore`. Si no existe, `build.sh` genera `keystore/estante-release.jks` (PKCS12, alias `estante`, RSA 2048, 10.000 días) y escribe la contraseña en `keystore/keystore.properties`. Guarda esa carpeta: sin la misma clave no se pueden instalar actualizaciones encima de la app ya instalada. Si falta, `build.sh` crea una nueva automáticamente (habrá que desinstalar la versión anterior del móvil antes de instalar la nueva).

## Compilación automática (GitHub Actions)

Cada push a `main` del repositorio privado `Alefthau/Alefthau-estante-lector` (o lanzar a mano el workflow **APK Estante** desde Actions → Run workflow) compila y firma el APK sin Gradle y lo publica con una URL fija, sin necesidad de sesión de GitHub:

**https://github.com/Alefthau/estante-lector/releases/latest/download/Estante.apk**

- **Dónde está la clave**: `android/keystore/estante-release.jks` y `keystore.properties` están guardados **solo en el repositorio privado** (en `.gitignore`, pero versionados a propósito en él). El repositorio público `Alefthau/estante-lector` no contiene la clave ni puede firmar; solo recibe APKs ya firmados.
- **Cómo se publica en el repo público**: el workflow privado (`.github/workflows/apk.yml`) compila, comprueba la huella del certificado, crea una release espejo `apk-latest` en el repo privado y empuja el APK a la rama `apk-build` del repo público (y el código a su `main`) usando una clave de despliegue con escritura que también vive solo en el repo privado (`.github/estante-deploy-key`; su pública está en los Deploy keys del repo público, id 174909794). Esa rama `apk-build` lleva también una copia de `.github/workflows/publicar-apk.yml` (el workflow privado la copia desde `.github/publicar-apk.yml`), porque GitHub lee los workflows de la rama que recibe el push. El workflow público (`.github/workflows/publicar-apk.yml`) recibe esa rama, vuelve a comprobar que el certificado es el de Estante (SHA-256 `8ef31f3fa50…b54f2b`) y el SHA-256 del APK, y crea o actualiza la release `apk-latest` con el asset `Estante.apk`.
- **versionCode**: sube en cada compilación (`10 + número de ejecución`, y si no, el último publicado + 1); `versionName` sigue en `2.0`. `build.sh` escribe esos valores en una copia del manifiesto dentro de `build/` (aapt2 no pisa los del `AndroidManifest.xml`), así que el manifiesto del repositorio no cambia. Al subir el versionCode y firmar con la misma clave, el APK se instala encima del instalado sin desinstalar ni perder datos.
- **Variables de entorno de `build.sh`** (opcionales): `APP_DIR` (carpeta de la app web; en el repo privado `estante-lector-main`), `VERSION_CODE`, `VERSION_NAME`, `KEYSTORE_FILE`, `STORE_PASSWORD`, `KEY_ALIAS`.
- **Límites**: el repositorio privado necesita GitHub Actions activo; el enlace público depende de que la release `apk-latest` sea la marcada como «latest» (cada ejecución lo vuelve a marcar); la clave de despliegue da escritura sobre el repo público, pero el workflow público rechaza cualquier APK que no esté firmado con la clave de Estante; la descarga fija no exige sesión, pero el repo privado (release espejo y Actions) sí.
