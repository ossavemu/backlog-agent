# Decisiones técnicas

Este documento recoge las decisiones de arquitectura vigentes del proyecto y las
alternativas descartadas o aplazadas. Si una decisión cambia, se actualiza aquí y
se enlaza el cambio desde el `README.md`.

- **Estado:** vigente
- **Fecha de medición del código:** 11 de diciembre de 2026
- **Alcance:** estructura general — `core`, `shared`, `androidApp`, `iosApp` y `macServer`

## Contexto

La aplicación es un proyecto Kotlin Multiplatform (KMP) con Compose Multiplatform:

| Módulo | Papel | Líneas aprox. de producción* |
|---|---|---:|
| `core/src/commonMain/` | Modelos, clientes Jira/hub/correo, SQLDelight, auditoría, rutinas y alarmas | 3.167 |
| `shared/src/commonMain/` | UI Compose compartida Android + iOS y cableado de la app | 4.836 |
| `shared/src/iosMain/` | Adaptadores iOS mínimos de plataforma | 144 |
| `core/src/iosMain/` | Motor HTTP iOS (Darwin) | 7 |
| `androidApp/` | Host Android: `AlarmManager`, receptores, servicio del hub, notificaciones | 541 |
| `macServer/` | Hub JVM que comparte `core` | 1.474 |
| `iosApp/` (Swift) | Host iOS: `@main` de SwiftUI y contenedor del `UIViewController` de Compose | 28 |

\* Excluidos `build/` y tests. Total medido: 10.462 líneas de Kotlin de producción
(8.003 en `commonMain`) frente a 28 líneas de Swift en 2 archivos.

El Swift actual es solo el shell:

```swift
// iosApp/iosApp/ContentView.swift
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }
}
```

`MainViewController()` (en `shared/src/iosMain/.../MainViewController.kt`) crea el
`ComposeUIViewController`, el contenedor compartido y su driver SQLite nativo.

## Decisiones vigentes

### 1. Una sola UI compartida: Compose Multiplatform para Android e iOS

La UI vive en `shared/src/commonMain/` y se escribe una vez para ambas plataformas.
SwiftUI no se usa como UI principal. El proyecto Xcode (`iosApp`) es un host que
embebe la vista de Compose generada desde el framework estático `Shared`
(ver `shared/build.gradle.kts`: targets `iosArm64`/`iosSimulatorArm64`).

**Por qué:** la UI compartida suma ~4.800 líneas (tareas, correo, eventos, alarmas,
rutinas, ajustes, temas). Reescribirla en SwiftUI duplicaría ese trabajo y obligaría
a mantener paridad pantalla a pantalla entre Android e iOS para una sola persona.

### 2. Un solo `core` compartido entre Android, iOS y el hub JVM

Toda la lógica de negocio —modelos, `TaskSource`, clientes Jira/hub/correo,
SQLDelight, auditoría, cron— vive en `core` (`commonMain`) y la reutilizan tres
destinos: la app Android, la app iOS y el servidor JVM `macServer`.

Solo se escribe código específico de plataforma donde la API lo exige, detrás de
`expect`/`actual`:

- HTTP: OkHttp en Android/JVM, Darwin en iOS (`core/src/iosMain/.../Http.ios.kt`).
- UI: portapapeles, selectores, hora local, decodificación de imagen, IP local y
  back del sistema (`shared/src/commonMain/.../Platform.kt` y equivalentes).
- Host Android: alarmas, receptores de arranque/notificaciones y listener del hub
  (`androidApp/`).

**Por qué:** un `core` en Swift puro obligaría a reimplementar esas ~3.200 líneas
comunes y a mantener dos implementaciones (móvil Swift + hub JVM) de Jira, hub,
correo y persistencia, con divergencias garantizadas.

### 3. Swift queda como host fino de iOS, no como segundo proyecto

`iosApp` contiene únicamente el `@main` de SwiftUI y el
`UIViewControllerRepresentable` que presenta Compose a pantalla completa. No se
escribe lógica de negocio ni UI en Swift.

**Por qué:** es la frontera mínima que necesita Xcode. Cada línea de Swift adicional
que replique UI o estado de `BacklogContainer` añade una segunda implementación que
mantener sin ganar paridad.

### 4. Los servicios nativos de iOS pendientes se resuelven como plataforma, no reescribiendo la app

Huecos conocidos en la build de iOS (hoy stubs en `iosMain`):

- `rememberPhotoPicker(...) = null` y `rememberDocumentPicker(...) = null`
  (`shared/src/iosMain/.../Platform.ios.kt`).
- `platformCipher() = null` y `rememberFingerprint(...) = null`
  (`shared/src/iosMain/.../MailVault.ios.kt`): sin Keychain ni Face ID en iOS.
- Sin refresco en segundo plano ni notificaciones push de sistema; iOS sondea solo
  con la app abierta (nota en `MainViewController.kt`).

Cuando se aborden, se implementarán como adaptadores finos de plataforma —
Kotlin/Native contra UIKit o Swift en el host (`PhotosUI`, `UIDocumentPicker`,
`LocalAuthentication`, `UserNotifications`, `BGTaskScheduler`, Keychain)— exponiendo
el `expect`/`actual` existente. No justifican por sí solos migrar la UI a SwiftUI.

### 5. Regla de ubicación del código

- Lógica de negocio y datos → `core/src/commonMain/`.
- Pantallas y estado de presentación → `shared/src/commonMain/`.
- Diferencias de SO → `androidMain`/`iosMain` o el host respectivo.
- Swift solo contiene el arranque de iOS y, como máximo, servicios nativos finos
  que llamen a `core`. Nada de lógica de negocio duplicada en Swift salvo que se
  apruebe explícitamente la alternativa híbrida de abajo.

## Alternativas consideradas

### A. Actual: KMP + Compose en Android e iOS (elegida)

- **Rendimiento en el dispositivo:** Compose iOS renderiza con Skia sobre una vista
  UIKit. Para una app de listas, formularios, HTTP y SQLite el cuello de botella no
  es el renderizado, así que no se espera diferencia perceptible frente a UI nativa.
  No hay benchmarks que justifiquen lo contrario.
- **Tamaño y arranque:** incluye runtime de Kotlin, Compose y el framework estático
  `Shared`; previsiblemente mayor que una app Swift pura (sin medir).
- **Compilación/iteración:** Gradle genera el framework iOS antes de compilar en
  Xcode; no hay previews de SwiftUI para pantallas Compose. Es el coste conocido.
- **Mantenimiento:** una sola UI y un solo `core`; paridad automática entre plataformas.

### B. Híbrido: `core` KMP intacto + UI SwiftUI solo en iOS (aplazada, no descartada)

Se conservaría `core` y el hub JVM, y la UI de iOS pasaría a SwiftUI consumiendo el
framework Kotlin. Requiere traducir las ~4.800 líneas de Compose y construir un
adaptador serio entre ambos mundos:

- `StateFlow`/`Flow` de `BacklogContainer` → observación en SwiftUI
  (p. ej. SKIE o KMP-NativeCoroutines).
- Errores Kotlin, clases selladas y tipos generados → API Swift idiomática.
- Dos UIs que mantener: Compose Android y SwiftUI iOS.

Ganaría iteración en Xcode (previews, build incremental, depuración nativa),
controles/gestos/accesibilidad del sistema y acceso cómodo a APIs nativas. Es la
opción a reconsiderar si iOS pasa a ser el dispositivo principal — ver
«Cuándo reconsiderar».

### C. Proyecto Swift puro y separado para iPhone (descartada)

Reescribir también `core` en Swift (URLSession, SQLite/SQLDelight equivalente,
clientes Jira/hub/correo, auditoría, cron) y mantenerlo en paralelo al hub JVM.

Sería la opción más ligera en binario y la más rápida de compilar (solo Xcode), pero
duplica las ~8.000 líneas de `commonMain` entre móvil y servidor, rompe la paridad y
multiplica el trabajo de una sola persona. Solo tendría sentido si se abandonaran
Android y el hub JVM, escenario que no es el actual.

## Resumen comparativo

| Criterio | A. Actual (Compose) | B. Híbrido SwiftUI + `core` KMP | C. Swift puro |
|---|---|---|---|
| UI a mantener | 1 (Compose) | 2 (Compose + SwiftUI) | 2 |
| `core` compartido con el hub | Sí | Sí | No, duplicado |
| Sensación nativa iOS | Media (Skia) | Alta | Alta |
| Iteración en Xcode | Lenta (Gradle + framework) | Rápida en UI | Rápida |
| Acceso a APIs iOS | Vía Kotlin/Native, más incómodo | Natural en Swift | Natural en Swift |
| Coste de cambio/mantenimiento | Bajo | Medio-alto | Alto |

«Más rápido» depende de qué se mida: Swift nativo probablemente itera y se siente
más rápido **en Xcode y en el iPhone**, pero desarrollar y mantener el proyecto
completo sería más lento por la duplicación.

## Cuándo reconsiderar la decisión

Reabrir la alternativa B (híbrida) si ocurre alguna de estas cosas:

1. iOS se convierte en el dispositivo diario principal y Android pasa a secundario.
2. Compose iOS muestra problemas reales y medibles (fluidez, texto, gestos,
   accesibilidad) que no se resuelven en `shared`.
3. Se necesitan de forma continuada APIs/experiencias nativas de iOS (widgets,
   Live Activities, background tasks, notificaciones fiables) que vía
   Kotlin/Native resulten más caras que mantener una UI SwiftUI.

Si se reconsidera, la migración sería gradual y por pantalla, empezando por el
adaptador `Flow` → SwiftUI y por los servicios nativos del punto 4 — nunca una
reescritura de `core`.

## Consecuencias aceptadas

- La build de iOS depende de Gradle + Xcode y es más lenta que un proyecto Swift puro.
- Compose iOS no usa controles nativos de Apple; la experiencia es funcional pero
  no idéntica a una app SwiftUI.
- Algunas funciones iOS (selectores de foto/documento, biometría del vault,
  notificaciones en segundo plano) quedan pendientes hasta implementar los
  `actual` correspondientes.
- A cambio, cualquier cambio de lógica o de UI se hace una sola vez y llega a
  Android, iOS y al hub.
