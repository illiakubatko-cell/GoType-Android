# GoType Android

Проект Android-приложения GoType. Минимальная версия Android — 8.0 (API 26).

## Сборка debug APK

Откройте эту папку в Android Studio с установленным JDK 17 и Android SDK Platform 36. Дождитесь Gradle Sync, затем выберите **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

APK появится в `app/build/outputs/apk/debug/app-debug.apk`.

## Библиотеки

- AndroidX Core KTX 1.17.0 — системные совместимые API и insets.
- AndroidX WebKit 1.12.1 — `WebViewAssetLoader`.
- AndroidX AppCompat 1.7.1 — `AppCompatActivity` и тема.
- AndroidX Activity KTX 1.11.0 — Activity Result API.

Вызов инструмента `pydroid` сохраняет код во временный `.py` и передаёт его в Pydroid 3 через `FileProvider`. Для этого на устройстве должен быть установлен Pydroid 3; запуск файла и результат остаются в Pydroid.

