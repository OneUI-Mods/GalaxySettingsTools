# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · Español

Un módulo de Vector que amplía la aplicación Ajustes de Samsung.

## Funciones

- **Reproducción de audio por aplicación**: añade en **Sonidos y vibración** una pantalla para permitir o silenciar el audio por app usando la lista nativa, con cambio entre perfil Personal/Trabajo y la acción **Activar todas las apps**.
- **Detalles de salud de la batería**: muestra la salud de la batería (%), capacidad máxima (ASOC), salud real de la batería (`FullCapRep` ÷ pico inicial `CAP_MAX` y factor interno `batt_capacity_max`), capacidad real de carga completa (`FullCapRep` y rango diario), capacidad nominal de carga completa (`FullCapNom`), ciclos de carga, fecha de fabricación y fecha de primer uso en **Acerca del teléfono → Información de la batería**.
- **Corrección de memoria y desplazamiento en Servicios en ejecución**: concilia los totales de Sistema, Apps/Caché y Libre en **Opciones de desarrollador → Servicios en ejecución** con `/proc/meminfo` y el total de la lista, corrige el recorte inferior al desplazarse y añade un acceso directo desde el módulo.
- **Escalas de animación de desarrollador**: ajusta las tres escalas de animación en pasos de `0,01`.
- **Optimización de la lista nativa de Aplicaciones**: elimina trabajo redundante al aplicar filtros y optimiza el cálculo de almacenamiento en Android 17+.
- **Optimizaciones de navegación, tema e inicio**: acelera el cambio entre gestos y botones (reutilizando notificaciones si System UI está activado), agrupa diseños ocultos del panel y reutiliza el tirador del panel Edge en el cambio claro/oscuro, y reduce la carga al iniciar Ajustes.
- **Protección contra fallos (CrashGuard)**: pausa automáticamente los hooks de un host que falla repetidamente al iniciar (ignorando ANR en segundo plano) y se restablece al actualizar. Pulsa **Restablecer protección contra fallos** para reactivar los hooks al instante.
- **Material 3**: el interruptor **Material You** alterna al instante entre Dynamic Color basado en el fondo de pantalla y el tema azul estándar.
- **Visor de licencias a pantalla completa**: reúne las licencias de la app y sus bibliotecas de código abierto con búsqueda por nombre, licencia o ID y copia del texto completo.

## Requisitos

Requiere un Samsung Galaxy `arm64-v8a` con Android 15 (API 35) o posterior y Vector (u otro gestor libxposed API 102); `targetSdk 37`.

- **Android 15 / One UI 7 y Android 16 / One UI 8 (incluido 8.5)**: editor de escala de animación, optimización de filtros en Aplicaciones, detalles de batería, correcciones de Servicios en ejecución y cambio manual claro/oscuro en segundo plano.
- **Android 17 / One UI 9 o posterior**: además admite cálculo de almacenamiento, audio por app, cambio rápido de navegación, optimizaciones de transición de tema en System UI y One UI Home, e inicio más rápido de Ajustes.

El módulo utiliza DexKit para resolver dinámicamente los objetivos y guardarlos en caché persistente, activando cada función solo cuando se verifican las clases, firmas de métodos y campos.

## Idiomas compatibles

La interfaz está disponible en **10 idiomas**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`) y Español (`es`).

Por defecto sigue el idioma del dispositivo. En Android 13 y posteriores puedes elegir un idioma específico en **Ajustes → Aplicaciones → Galaxy Settings Tools → Idioma**.

## Instalación

Instala o actualiza la versión estable desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest).

1. Activa el módulo para **Ajustes** en Vector y recarga la aplicación Ajustes.
2. Para reutilizar notificaciones al cambiar la navegación, activa también **System UI** y recárgalo una vez.
3. Para optimizar la transición de tema del panel Edge, activa también **One UI Home** y recarga Inicio.

Si migras desde One UI Home Tweaks, actualízalo a 0.21.279+ (o 0.21.288+ para la optimización del panel Edge). El estado de audio por app se guarda en Android.

## Compilación y licencia

Apunta `GALAXY_SETTINGS_SIGNING_PROPERTIES` a un archivo de firma fuera del repositorio (o ignorado por Git) y ejecuta `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`.

Las compilaciones de lanzamiento aplican R8 para reducir código y recursos, incluyen solo `arm64-v8a` y los 10 idiomas compatibles indicados arriba.

Distribuido bajo la [MIT License](../LICENSE).

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
