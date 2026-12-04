# BookMT — Handoff для продолжения работы (TTS: Piper RU + импорт моделей)

Этот документ описывает текущее состояние незавершённой задачи по переходу на **Piper Russian (Ирина + Руслан)** и реализации **подключаемых локальных TTS-моделей с импортом архивов** (`.zip`, `.tar.bz2`/`.tbz2`, `.tar.gz`/`.tgz`, `.tar`).

> **Важные ограничения проекта (`AGENTS.md`):**
> - Приложение **строго офлайн**: никаких runtime `INTERNET`-разрешений, HTTP-клиентов, телеметрии, облачных бэкапов и автозагрузок моделей.
> - Документ-пикер для импорта моделей обязан использовать `LocalOpenDocument` (`EXTRA_LOCAL_ONLY = true`).
> - Сохранять обратную совместимость Room и DataStore/ZIP-бэкапов (без destructive migrations).
> - Пользователь просил **не запускать долгие Gradle-тесты** (`./gradlew test...`) без крайней необходимости.

---

## 1. Что уже сделано и закоммичено (в этом коммите)

### 1.1. Подготовка и бандл новой офлайн-модели Piper RU
- Вместо `supertonic-3` выбрана лучшая офлайн-пара для русского языка под `sherpa-onnx-1.13.8.aar`:
  - `vits-piper-ru_RU-irina-medium` (женский голос)
  - `vits-piper-ru_RU-ruslan-medium` (мужской голос)
  - Общая папка фонетизатора `espeak-ng-data/`.
- Обновлены:
  - `tools/tts-downloads.json` — прописаны точные размеры и SHA-256 для `sherpa-onnx-1.13.8.aar`, `vits-piper-ru_RU-irina-medium.tar.bz2`, `vits-piper-ru_RU-ruslan-medium.tar.bz2`.
  - `tools/prepare_tts.py` — удаляет legacy `.tts-cache/assets/tts/supertonic-3` и раскладывает оба Piper-голоса + общий `espeak-ng-data` в `.tts-cache/assets/tts/piper-ru/`:
    - `ru_RU-irina-medium.onnx`, `irina-tokens.txt`, `irina-MODEL_CARD`
    - `ru_RU-ruslan-medium.onnx`, `ruslan-tokens.txt`, `ruslan-MODEL_CARD`
    - `espeak-ng-data/...`, `.ready`
  - **Примечание для ПК:** `.tts-cache/` не хранится в Git. На новом ПК перед сборкой APK нужно выполнить `python tools/prepare_tts.py` (скачает и распакует артефакты в `.tts-cache/`).

### 1.2. Зависимости и настройки
- `gradle/libs.versions.toml` — добавлена библиотека `org.apache.commons:commons-compress:1.27.1` (`libs.commons.compress`) для прямой распаковки `.tar.bz2` / `.tar.gz` / `.tar` / `.zip` на Android без перепаковки.
- `app/src/main/java/com/TopMob/bookmt/domain/model/ReaderSettings.kt` — добавлено поле `val ttsModelId: String = ""` (пустая строка = встроенная модель).
- `app/src/main/java/com/TopMob/bookmt/data/settings/ReaderSettingsCodec.kt` — сериализация/десериализация `tts_model_id` в DataStore (обратно совместимо).

### 1.3. Архитектура бэкендов и реестр моделей
- `app/src/main/java/com/TopMob/bookmt/data/tts/DefaultVoices.kt`:
  - Дефолт переключён на `BUNDLED_MODEL_ID = "bundled-piper-ru"`, `BUNDLED_ASSET_DIR = "tts/piper-ru"`.
  - `female = piper-ru-irina`, `male = piper-ru-ruslan` (`22050 Hz`).
  - Добавлен метод `forVoices(voices: List<VoiceProfile>, settings: ReaderSettings)` и `registerVoices(...)` для отображения имён импортированных голосов в `DefaultVoices.name(...)`.
- `app/src/main/java/com/TopMob/bookmt/data/tts/TtsModelBackend.kt`:
  - `TtsModelKind` (`PIPER_PAIR`, `VITS_PIPER`, `KOKORO`, `SUPERTONIC`), `TtsModelDescriptor`, `TtsSynthesisSession`, `TtsModelBackend`.
  - `BundledPiperPairBackend` — использует `MultiVoiceVitsSession` (держит до 2 тёплых `OfflineTts` в памяти для переключения женский/мужской за ~0 мс; сами `.onnx` и `tokens.txt` читаются напрямую из `context.assets`, а в `filesDir/tts_espeak_ng_data` однократно копируется только `espeak-ng-data` с маркером `.ready`, т.к. C++ `espeak-ng` использует `fopen`).
  - `VitsPiperTtsBackend`, `KokoroTtsBackend`, `SupertonicTtsBackend` — все поддерживают `useAssets = false` для локально импортированных моделей с ФС.
- `app/src/main/java/com/TopMob/bookmt/data/tts/TtsModelRegistry.kt` **(новый файл, написан полностью)**:
  - Хранит список моделей `StateFlow<List<TtsModelDescriptor>>` (встроенная + импортированные в `filesDir/tts_models/<id>/bookmt_model.json`).
  - `backendFor(modelId)`, `backendForVoice(voice)`, `voicesForSettings(settings)`.
  - `importModelArchive(uri)` — стриминговая распаковка `.zip`, `.tar.bz2`, `.tbz2`, `.tar.gz`, `.tgz`, `.tar` с проверкой path traversal, симлинков, лимитов (10 000 файлов / 1.5 ГБ), авто-определением архитектуры (`SUPERTONIC`, `KOKORO`, `VITS_PIPER`), записью `bookmt_model.json`.
  - `deleteModel(modelId)` — удаление импортированной модели.

---

## 2. Что осталось доделать (в текущем виде проект ещё НЕ скомпилируется, пока не завершены шаги ниже)

1. **`app/build.gradle.kts`:**
   - Добавить `implementation(libs.commons.compress)` в `dependencies` (без этого `TtsModelRegistry.kt` не увидит `org.apache.commons.compress.*`).
   - Обновить задачу `verifyBundledTts`: проверять файлы `.tts-cache/assets/tts/piper-ru/` (`ru_RU-irina-medium.onnx`, `irina-tokens.txt`, `ru_RU-ruslan-medium.onnx`, `ruslan-tokens.txt`, `espeak-ng-data`) вместо `supertonic-3`.

2. **`OnnxTtsEngine.kt` и `core/di/TtsModule.kt`:**
   - В `app/src/main/java/com/TopMob/bookmt/data/tts/OnnxTtsEngine.kt` сейчас в конструкторе дефолт `SupertonicTtsBackend()` (который был переписан под новый конструктор) и жёсткий `backend` вместо резолвера:
     - Сделать основной конструктор с `private val backendResolver: (VoiceProfile) -> TtsModelBackend = { BundledPiperPairBackend() }` (и вторичный конструктор с `backend: TtsModelBackend` для совместимости с тестами).
     - В `prepare(assignment, bookId)` определять `val nextBackend = backendResolver(assignment.narrator)`; если `nextBackend.descriptor.id != activeBackend.descriptor.id`, освободить старую `session` и обновить `activeBackend`.
     - В `createBundledRuntime(...)` (если используется) вызывать `BundledPiperPairBackend.createRuntime(context)`.
   - В `app/src/main/java/com/TopMob/bookmt/core/di/TtsModule.kt` подключить `TtsModelRegistry` к `OnnxTtsEngine(context, dispatchers, registry::backendForVoice)` и поменять биндинг `TtsModelBackend` на `BundledPiperPairBackend()`.

3. **`presentation/reader/ReaderViewModel.kt`:**
   - Внедрить `TtsModelRegistry` и заменить вызов `DefaultVoices.forSettings(settings)` (около строки 415) на `ttsModelRegistry.voicesForSettings(settings)`.

4. **UI выбора, импорта и удаления моделей (`presentation/settings/`):**
   - Файлы: `TtsPreferences.kt`, `AppSettingsViewModel.kt`, `AppSettingsScreen.kt` (и проверить все вызовы `TtsPreferences(...)` в `src/main`, например в bottom sheet читалки).
   - Добавить в состояние `AppSettingsViewModel`: `ttsModels`, `ttsImportBusy`, методы `onSelectTtsModel(id)`, `onImportTtsModel(uri)`, `onDeleteTtsModel(id)` (с показом ошибки/успеха через snackbar/state).
   - В `AppSettingsScreen.kt` использовать `LocalOpenDocument` для выбора архива (`.zip`, `.tar.bz2`, `.tar.gz`, `.tar`, или `*/*` с фильтром при импорте).
   - В `TtsPreferences.kt` обновить `TtsLicenseDialog`, чтобы загружал `licenses/TTS-NOTICE.txt`.

5. **Лицензии, строки и совместимость тестов:**
   - Обновить `app/src/main/assets/licenses/TTS-NOTICE.txt` (добавить атрибуции для Piper `ru_RU-irina-medium` / RHVoice, `ru_RU-ruslan-medium` / RUSLAN CC BY-NC-SA 4.0, `espeak-ng`, `sherpa-onnx`, ONNX Runtime; убрать устаревший `Supertonic-3.txt`, если не нужен).
   - Добавить EN/RU строки в `app/src/main/res/values/strings.xml` и `app/src/main/res/values-ru/strings.xml` (сохраняя 100% паритет ключей).
   - Проверить `src/test` и `src/androidTest` (например, `OfflineTtsTest.kt`, тесты `ReaderViewModel`, `AppSettingsViewModel`, `OnnxTtsEngine`) на старые ссылки на `SupertonicTtsBackend()` и обновлённые конструкторы ViewModel.
   - После всех правок выполнить сборку (`./gradlew assembleDebug` / `compileDebugKotlin` — без прогона долгих тестов, если пользователь не попросит).
