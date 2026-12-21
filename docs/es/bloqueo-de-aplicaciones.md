---
layout: doc
title: "Bloqueo de aplicaciones por horario en Android (Device Owner)"
description: "Pausa apps seleccionadas de Android con un horario recurrente mediante el modo Device Owner opcional de Acutis Firewall. Funciona independientemente de la VPN y necesita un teléfono recién restablecido y un PIN."
lang: es
ref: app-blocking
date: 2026-12-20
---

# Bloqueo de aplicaciones por horario en Android

Acutis Firewall puede pausar apps seleccionadas durante franjas horarias recurrentes. La
API de suspensión de apps de Android mantiene el icono de la app visible como en pausa,
impide abrirla durante la franja y la libera cuando la franja termina. No necesita root,
ni `AccessibilityService`, ni superposiciones en pantalla, y funciona independientemente de
la VPN: el cortafuegos puede estar apagado y el horario se aplica igual.

El bloqueo de aplicaciones por horario usa el **modo Device Owner** opcional de Acutis
Firewall. No está disponible con un administrador del dispositivo normal.

## Qué necesitas

- **Un modo Device Owner recién provisionado.** El modo Device Owner solo se puede
  configurar en un teléfono recién restablecido de fábrica y **sin cuentas añadidas**, con
  el comando `adb` de [Protección contra desinstalación](proteccion-desinstalacion.md). Es
  opcional y no se puede activar desde Ajustes ni desde Play Store. Lee esa página primero:
  olvidar el PIN puede obligar a un restablecimiento de fábrica desde el modo recovery.
- **Un PIN configurado en Acutis Firewall.** La pantalla **Bloqueo de aplicaciones** exige
  el modo Device Owner y un PIN; si no hay PIN configurado, te pide crear uno primero.
  Añadir una regla o activar una no pide el PIN. Editar, desactivar o borrar una regla
  existente sí pide el PIN cuando la protección con PIN está activada.
- **Acceso opcional a alarmas exactas.** Que una franja empiece y termine a tiempo usa el
  acceso especial **Alarmas y recordatorios** de Android (`SCHEDULE_EXACT_ALARM`). Es
  opcional; la pantalla **Bloqueo de aplicaciones** avisa si está denegado y enlaza a ese
  ajuste del sistema.

Las reglas siguen guardadas aunque el modo Device Owner no esté activo, pero no se aplican.

## Añadir un horario

1. Abre **Ajustes → Seguridad → Bloqueo de aplicaciones**.
2. Toca **+** y elige una app que se pueda abrir. Acutis Firewall no aparece. Una regla se
   aplica a una app; puedes añadir más de una regla para la misma app.
3. Elige las horas de inicio y fin en pasos de 30 minutos y marca al menos un día, de
   lunes a domingo. El inicio y el fin no pueden ser iguales. Toca **Guardar**.
4. Acutis aplica la regla de inmediato. Si la hora local actual cae dentro de la franja,
   Android pausa la app hasta que termine la franja.

Toca una regla existente para editarla, usa su interruptor para activarla o desactivarla o
bórrala. Editar, desactivar y borrar piden el PIN cuando la protección con PIN está
activada. Añadir o activar una regla solo refuerza el bloqueo, así que no pide el PIN.

## Cómo funcionan los horarios

- **Pasos de media hora, inicio incluido y fin excluido.** Una franja es `[inicio, fin)`
  en hora local: la app se pausa exactamente a la hora de inicio y se libera exactamente a
  la hora de fin. Por ejemplo, `08:00`–`08:30` bloquea a las `08:00` y a las `08:29`, y a
  las `08:30` ya ha terminado.
- **Las franjas nocturnas usan el día de inicio.** Los días marcados describen el día en
  que empieza una franja. Una regla del viernes de `22:00` a `06:00` bloquea el sábado a
  las `01:00` porque el viernes está marcado; se libera el sábado a las `06:00`. No
  bloquea el viernes a las `21:59`.
- **Las reglas solapadas se combinan.** Si una app tiene varias reglas activas y coincide
  cualquiera de ellas, la app sigue en pausa. Quitar o desactivar una regla libera la app
  solo cuando ninguna otra franja activa la sigue cubriendo. Las reglas desactivadas se
  ignoran.
- **Una app por regla.** Para bloquear horarios distintos de la misma app, añade reglas
  separadas.

## Quitar el bloqueo y reintentar fallos

Desactivar una regla, borrarla o editar sus horas hace que Acutis lo compruebe de
inmediato y libera la app si ninguna regla restante la necesita. Si Android falla al
liberar un paquete, Acutis lo mantiene registrado, avisa del paquete que falló y reintenta
en la siguiente comprobación.

Cuando desactivas **Protección contra desinstalación** en la app con el PIN, Acutis
primero libera todas las apps que haya suspendido en modo Device Owner. Solo llama a
`clearDeviceOwnerApp` después de haber liberado todas las suspensiones registradas. Si la
limpieza falla, el modo Device Owner sigue activo y Ajustes muestra el error para que
puedas reintentar, en lugar de dejar una app atascada en pausa. Cuando la limpieza termina
bien, la pantalla **Bloqueo de aplicaciones** vuelve a exigir el modo Device Owner y sus
controles dejan de aplicarse.

## Limitaciones

- **Reloj y zona horaria.** Las franjas siguen el reloj y la zona horaria locales del
  teléfono. Cambiar la hora o la zona horaria las desplaza; Acutis reprograma cuando Android
  avisa de un cambio de hora o de zona horaria, pero una transición cercana al cambio puede
  llegar tarde.
- **Desinstalar y reinstalar.** Desinstalar una app con horario elimina la suspensión de
  Android. La regla se conserva, así que reinstalar la app restaura el horario solo en la
  siguiente comprobación, no necesariamente de inmediato.
- **Paquetes exentos en Android.** Android se niega a suspender paquetes protegidos del
  sistema, como lanzadores, marcadores y otros componentes críticos. El selector excluye
  Acutis Firewall, y cualquier paquete que Android siga rechazando se notifica como fallo
  en lugar de darlo por bloqueado.
- **Franjas perdidas si se deniegan las alarmas exactas.** En Android 14 y posteriores, el
  acceso a alarmas exactas se deniega de forma predeterminada en instalaciones nuevas. Sin
  el acceso **Alarmas y recordatorios**, Acutis recurre a alarmas no exactas y a una
  comprobación periódica aproximadamente cada 15 minutos, así que una franja puede empezar
  o terminar tarde y una franja corta puede perderse por completo. Concede el acceso
  especial desde el aviso de la pantalla **Bloqueo de aplicaciones** o desde los ajustes de
  acceso especial de Android para que las transiciones sean exactas.

## Instálala

- [Acutis Firewall en Google Play](https://play.google.com/store/apps/details?id=com.acutis.firewall)
- [Acutis Firewall en F-Droid](https://f-droid.org/packages/com.acutis.firewall/)
