# AutoReply

App de Android (tipo WhatAuto) que responde **automáticamente** a los mensajes
entrantes de cualquier app de mensajería (WhatsApp, Telegram, Messenger, etc.),
usando reglas, horarios, mensaje de ausencia y control anti-spam.

No requiere root. Funciona leyendo las notificaciones y usando la acción de
**respuesta directa** que las apps de mensajería incluyen en sus notificaciones.

---

## ✨ Funciones

- **Interruptor maestro** para activar/desactivar todas las respuestas.
- **Reglas** "palabra clave → respuesta" con 4 tipos de coincidencia:
  *Contiene*, *Exacto*, *Empieza con* y *Cualquier mensaje* (comodín).
- **Mensaje de ausencia**: respuesta por defecto cuando ninguna regla coincide.
- **Horario de actividad**: responde solo en un rango de horas y días elegidos
  (soporta rangos que cruzan la medianoche, p. ej. 22:00 → 06:00).
- **Chats de grupo**: opción para responder o ignorar grupos, y elegir en qué grupos responde cada regla.
- **Frecuencia**: cada respuesta se manda una vez por chat (hasta reactivarla) o cada X horas; nunca a cada mensaje.
- **Varias reglas a la vez**: cada una lleva su propia cuenta en cada chat; salen por turnos o, si lo activas, todas las que tocan con un solo mensaje.
- **Anti-spam**: tiempo mínimo configurable entre respuestas al mismo contacto.
- **Registro** de todas las respuestas enviadas.
- Responde a **todas** las apps de mensajería que admitan respuesta directa.

---

## 🏗️ Arquitectura (MVVM por capas)

```
ui/        -> Jetpack Compose + ViewModels (Inicio, Reglas, Ajustes, Registro)
domain/    -> Modelos + ReplyEngine (lógica pura de coincidencia y horario)
data/      -> Room (reglas y registro) + DataStore (ajustes) + repositorios
service/   -> NotificationListenerService (lee y responde notificaciones)
di/        -> AppContainer (inyección de dependencias manual y ligera)
```

**Stack:** Kotlin · Jetpack Compose (Material 3) · Room · DataStore ·
Coroutines/Flow · Navigation Compose.

---

## 🔧 Compilar e instalar

### Requisitos
- Android Studio (versión reciente, ej. Ladybug o superior).
- Un teléfono Android **8.0 (API 26) o superior**.

### Pasos
1. Abre **Android Studio** → *Open* → selecciona la carpeta `AutoReply`.
2. Espera a que Gradle sincronice. Si te pide instalar el **Android SDK 35**
   o crear el *Gradle wrapper*, acepta.
3. Conecta tu teléfono por USB con la **depuración USB** activada
   (o crea un emulador).
4. Pulsa **Run ▶** para compilar e instalar la app.

> Para generar un APK instalable manualmente:
> `Build > Build Bundle(s) / APK(s) > Build APK(s)`.
> El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.

---

## 📱 Configuración en el teléfono (¡importante!)

1. Abre la app **AutoReply**.
2. En la pantalla **Inicio**, pulsa **Activar** y concede el permiso de
   **"Acceso a las notificaciones"** a AutoReply.
3. Vuelve a la app y enciende el **interruptor maestro**.
4. Ve a **Reglas** y crea tus respuestas (o usa solo el mensaje de ausencia).
5. (Opcional) Ajusta horario, grupos y anti-spam en **Ajustes**.

A partir de ahí, cuando llegue un mensaje, AutoReply responderá según tus reglas.

---

## 🔑 Licencia / activación (para alquilar la app)

AutoReply no funciona hasta que se activa con un **código** generado por vos
(el dueño de la app). No hace falta servidor ni internet: el código lleva su
propia firma y fecha de vencimiento, y queda **atado a ese teléfono**.

### Flujo con el cliente

1. El cliente instala la app y abre la pantalla **Inicio**. Ahí ve la tarjeta
   **Licencia** con el **ID de este teléfono** (un código corto, con botón
   para copiarlo).
2. Te pasa ese ID (WhatsApp, lo que sea).
3. Generás el código de activación de alguna de las dos formas:

   - **Desde tu propio celular** (variante *Admin*, ver mas abajo): pestaña
     **Admin** → pegás el ID del cliente → elegís Demo o Alquiler (y los
     meses) → **Generar código**.
   - **Desde tu computadora** (siempre disponible, no requiere instalar nada
     en el teléfono):

     ```bash
     # Demo de 1 día
     python3 tools/generate_license.py --device-id <ID_DEL_CLIENTE> --demo

     # Alquiler (30 días por mes)
     python3 tools/generate_license.py --device-id <ID_DEL_CLIENTE> --rental-months 1
     python3 tools/generate_license.py --device-id <ID_DEL_CLIENTE> --rental-months 3
     ```

4. Le mandás el código que obtuviste (un texto largo separado por guiones).
   Lo pega en el campo **Código de activación** y toca **Activar**.
5. Mientras la licencia esté vigente, la app funciona normalmente. Al vencer,
   el interruptor maestro se bloquea y deja de responder hasta que cargue un
   código nuevo (podés vender una renovación así, sin tocar el teléfono).

### Antes de la primera vez: generar tu par de claves

El código se firma con **ECDSA (P-256)**: hay una clave **privada** (para
firmar/generar códigos, solo la tenés vos) y una clave **pública** (para
verificar, va dentro de la app). Se generan juntas, una única vez:

```bash
pip install cryptography   # una sola vez en tu computadora
python3 tools/generate_keypair.py
```

Esto crea `tools/owner_private_key.pem` (la clave privada — **nunca la subas
a git**, ya está en `.gitignore`) y te imprime dos valores en hexadecimal
para pegar en el código fuente:

- La clave **pública** → `app/src/main/java/com/autoreply/bot/license/LicensePublicKey.kt`
  (constante `HEX`). Esta SI se puede compartir/subir, no sirve para firmar.
  Cambiarla y subirla a `main` es lo que hace que el APK `client` (el que
  compila el CI) quede sincronizado con tu clave.
- La clave **privada** → `app/src/owner/java/com/autoreply/bot/license/LicensePrivateKey.kt`
  (constante `HEX`). Este archivo **no existe** en un clon nuevo del repo:
  copiá `LicensePrivateKey.kt.example` (que sí está en git, como plantilla)
  a `LicensePrivateKey.kt` en la misma carpeta, y pegá ahí el hex. El archivo
  sin `.example` está en `.gitignore` a propósito — así es imposible subirlo
  por accidente con un `git add -A`.

Después de pegarlas, recompilá ambas variantes.

### Cómo funciona por dentro

- El código codifica: un hash corto del ID del teléfono, la fecha de
  vencimiento y el tipo de plan (demo/alquiler), firmados con ECDSA usando
  la clave **privada**.
- La app verifica la firma con la clave **pública** y revisa que el hash del
  teléfono coincida y que no haya vencido — todo local, sin red.
- Un código generado para un teléfono **no sirve en otro** (el hash no
  coincide) y no se puede alargar atrasando la fecha del sistema (la app
  recuerda el último día visto).
- A diferencia de un secreto compartido (HMAC), la clave que viaja dentro
  del APK — de **las dos** variantes, `client` y `owner` — es la **pública**:
  sirve para comprobar un código, no para fabricar uno nuevo. Por eso el
  código de activación quedó bastante más largo que antes (es una firma
  digital completa, no se puede acortar como un HMAC), pero en la práctica
  no importa porque siempre se copia y pega, nunca se tipea a mano.

### Dos variantes de la app: `client` y `owner`

El proyecto genera dos variantes ("product flavors") a partir del mismo
código:

- **`client`**: la que se distribuye (GitHub Releases / buscador de
  actualizaciones). Solo puede **activar** códigos. Es la que compila el CI
  en cada push a `main`.
- **`owner`** ("AutoReply Admin"): para tu propio teléfono. Igual que
  `client`, pero con una pestaña **Admin** extra para **generar** códigos
  sin necesitar la computadora. No se publica en Releases; se instala solo
  en tu celular.

Para instalar la variante Admin en tu telefono (con el cable USB conectado
y depuración USB activada):

```bash
./gradlew installOwnerDebug
```

O desde Android Studio: *Build Variants* (panel lateral) → elegí
`ownerDebug` → **Run ▶**.

> Nota de seguridad: la variante `client` (la que reciben los inquilinos)
> solo lleva la clave **pública** — ni con el APK decompilado en la mano se
> pueden fabricar códigos nuevos, solo verificarlos. La clave **privada**
> (la que sí firma) vive únicamente en `tools/owner_private_key.pem` (tu
> computadora) y dentro de la variante `owner` (tu propio teléfono, nunca
> distribuida). Si perdés o te roban el celular con la variante `owner`
> instalada, rotá el par de claves (volvé a correr `generate_keypair.py`,
> actualizá `LicensePublicKey.kt` y `LicensePrivateKey.kt`, y recompilá) para
> invalidar la clave vieja.
>
> Lo que esto **no** evita: alguien con habilidad real de ingeniería inversa
> siempre puede parchear su propia copia del APK para saltarse el chequeo de
> licencia por completo (no la firma en sí, sino el "if no es válido,
> bloquear" del código). Cerrar eso del todo requeriría verificación contra
> un servidor tuyo + atestación (Play Integrity), que es un cambio de
> arquitectura mucho más grande que esta app no tiene hoy.

---

## ⚠️ Notas y limitaciones

- Solo puede responder en apps cuya notificación incluye **respuesta directa**
  (la mayoría: WhatsApp, Telegram, Messenger, Signal, etc.). Si una app no la
  ofrece, no se puede responder desde la notificación.
- Algunos fabricantes (Xiaomi, Huawei, Oppo…) son agresivos cerrando servicios
  en segundo plano. Si deja de responder, **desactiva la optimización de batería**
  para AutoReply y permite su ejecución en segundo plano.
- El servicio puede tardar unos segundos en reconectarse tras reiniciar el
  teléfono; abre la app una vez para asegurarte de que está activo.
- Esta app es para uso personal. Úsala de forma responsable: avisa a tus
  contactos de que reciben respuestas automáticas.

---

## 🔄 Todo desde GitHub (sin compilar en la PC)

Este repo tiene **GitHub Actions** configurado
(`.github/workflows/build-release.yml`):

1. **Cada cambio que llega a `main`** (directo o uniendo un pull request) corre
   las pruebas automáticas, compila el APK en la nube y lo publica en
   **Releases** con la **versión siguiente puesta sola** (2.2 → 2.3 → 2.4…).
   Ya **no hace falta** subir `versionCode`/`versionName` a mano. Las notas de
   la versión son el título del cambio.
2. **Cada pull request** compila una **versión de PRUEBA** y la deja en Releases
   como *pre-release* (los clientes **no** la ven). Sirve para instalarla en tu
   teléfono y probar antes de unir.

En la app, pantalla **Inicio → Actualizaciones → "Buscar actualizaciones"**:
consulta GitHub, y si hay versión nueva ofrece **descargar e instalar** con un
toque. (También revisa sola al abrir la app.)

**Versiones de prueba por el mismo botón (solo el dueño):** en el teléfono con el
código de dueño (10 años) aparece el interruptor **"Recibir versiones de prueba"**.
Encendido, "Buscar actualizaciones" también ofrece las versiones de prueba, sin
descargarlas a mano desde GitHub. Los clientes (alquileres de hasta 12 meses) no ven
ese interruptor y solo reciben lo publicado.

> La primera vez, en el teléfono debes permitir a AutoReply
> "instalar apps desconocidas" (la app te llevará a ese ajuste).

### Generar códigos de activación desde GitHub

La llave privada y el generador de códigos están en el repositorio **privado**
`dloren-ops/autoreply-licencias` (este repo es público, la llave no puede ir aquí).
Ahí: **Actions → "Generar codigo de activacion" → Run workflow** → pegás el ID del
teléfono y elegís el plan (incluye **Dueño (10 años)** para tu propio teléfono).
El código aparece en el resumen de la ejecución.

## 💬 Frecuencia de respuestas (grupos)

Ya **no existe "Siempre"** (responder a cada mensaje): en los grupos mandaba una
respuesta por cada mensaje. Las reglas y el **mensaje de ausencia** responden:

- **Una vez (hasta reactivar)**: una sola vez por chat/grupo. Para que vuelva a
  enviar, apagá y prendé la regla (o el mensaje de ausencia).
- **Cada ciertas horas**: como mucho una vez cada X horas por chat/grupo.

Las reglas viejas que tenían "Siempre" pasan solas a "Cada ciertas horas".

La espera sigue donde iba aunque el teléfono reinicie la app o WhatsApp cambie el
número interno del chat (por ejemplo, al reinstalarlo). Solo empieza de cero si
apagas y prendes la regla.

### Varias reglas activas en el mismo chat

Cada regla lleva **su propia cuenta de horas en cada chat**: que salga una no
gasta el turno de las demás.

- **Por turnos (como viene)**: cada mensaje que llega hace salir **una** regla. Si
  varias se activan con lo mismo (p. ej. cinco de "Cualquier mensaje"), sale la
  que lleva más tiempo sin enviarse, así ninguna se queda sin salir.
- **Enviar todas las reglas activas** (Ajustes → *Varias reglas activas*): un solo
  mensaje hace salir **todas** las que ya tocan en ese chat, una por una y con la
  pausa de *Anti-spam* (mínimo 10 s). La app las sigue enviando aunque WhatsApp
  cierre la notificación tras la primera; si WhatsApp no acepta alguna, sale con el
  próximo mensaje de ese chat.

WhatsApp puede bloquear un número que manda muchos mensajes automáticos: usa
"Enviar todas" solo en chats que esperan esos mensajes.

## ⏱️ Mensajes que llegaron antes de prender la regla

Al **prender una regla** (o crearla ya prendida), la app revisa los mensajes que
siguen en la barra de notificaciones y les contesta **una vez** con esa regla,
aunque hayan llegado mientras estaba apagada. Lo mismo al prender la app, el
mensaje de ausencia o "Responder en grupos".

- Solo funciona con los mensajes cuya **notificación sigue visible**: si ya
  abriste el chat o borraste la notificación, WhatsApp no deja responder desde
  fuera.
- Nunca manda dos veces la misma regla al mismo mensaje, aunque la apagues y
  prendas de nuevo; sí contesta al siguiente mensaje nuevo.

## 🔋 Que no se pierdan mensajes

- **Batería:** en Inicio aparece "La batería puede pausar la app" si el teléfono
  puede congelarla para ahorrar batería (mientras está congelada no ve los
  mensajes). Toca **Permitir** y elige "sin restricciones". En algunos teléfonos
  (Oppo, Realme, Xiaomi…) también hay que activar **Inicio automático** para
  AutoReply en los ajustes de la app.
- **Ponerse al día:** si la app estuvo congelada o cerrada, al volver revisa los
  mensajes que llegaron en ese tiempo y siguen en la barra de notificaciones.
- **Grupos siempre reconocidos:** cada grupo se identifica con el id permanente
  del chat de WhatsApp, así el grupo marcado en una regla no se "pierde".
- **Límite de Android:** si un grupo recibe muchísimos mensajes por segundo,
  Android puede descartar algunas actualizaciones de la notificación; esos
  mensajes no llegan a ninguna app.

## 🗂️ Organizar grupos (pestaña Grupos)

Cada grupo detectado se puede marcar como **Clientes finales**, **Mayoristas** o
**No enviar**. En cada regla elegís a qué categorías responde (sin elegir nada =
todos los grupos, como antes). A los grupos **No enviar** nunca se les manda nada:
ni reglas ni mensaje de ausencia.

**Grupos que no aparecen:** un grupo se detecta cuando llega un mensaje suyo con
notificación visible. Los grupos **silenciados** en WhatsApp no muestran
notificación, así que la app no los puede ver ni responder.

**¿Por qué no respondió en un grupo?** Debajo de cada grupo aparece qué pasó con
su último mensaje: "Respondido con la regla …" o el motivo por el que no se
respondió (la regla ya respondió y está en espera por su frecuencia, el grupo no
está marcado en la regla, el mensaje no tiene la palabra clave, el grupo no
permite responder desde la notificación, etc.). Si un grupo no cambia su "Último
mensaje" cuando llega un mensaje, la app no recibió esa notificación.

## 🗺️ Ideas para el futuro

- Variables en las respuestas (ej. nombre del contacto).
- Reglas por app (responder distinto en WhatsApp vs Telegram).
- Respuestas con retraso aleatorio para parecer más natural.
- Exportar/importar reglas.
- Integración opcional con IA para respuestas inteligentes.
