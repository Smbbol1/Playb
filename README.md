# AndroidBase

Esqueleto de aplicación Android nativa en Kotlin, con Gradle Kotlin DSL, recursos XML y Android Gradle Wrapper.

- Paquete / identificador provisional: `com.example.app`
- Nombre provisional: `Mi aplicación`
- Activity inicial: `MainActivity`
- No utiliza Flutter, React Native ni Capacitor.
- No incluye GitHub Actions ni keystores externos.

## Requisitos

JDK 17 o posterior y Android SDK con Android Platform 35 y Build Tools 35.0.0.

## Compilar APK de depuración

```bash
./gradlew assembleDebug
```

Salida: `app/build/outputs/apk/debug/app-debug.apk`. Android Gradle Plugin crea y usa la clave de depuración local estándar automáticamente.

El nombre e identificador de aplicación son provisionales y se pueden cambiar cuando se definan los datos definitivos.
