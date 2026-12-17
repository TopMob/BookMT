# BookMT agent guide

Follow explicit user instructions and more specific project rules. Work autonomously within the requested task or wave. Stop at its checkpoint. Leave later waves and their verification to the user’s schedule.

## Find context efficiently

- Start with the relevant section of [README.md](README.md) or [ARCHITECTURE.md](ARCHITECTURE.md). Use the [feature baseline](docs/specs/FEATURE_BASELINE.md), [reader engine](docs/specs/READER_ENGINE.md), [offline TTS](docs/specs/OFFLINE_TTS.md) or [UX guide](docs/ux/README.md) as needed.
- Treat the [development plan](docs/specs/DEVELOPMENT_PLAN.md) as planning context. Verify current behavior against the owning code, callers, manifest, Gradle configuration and Room schemas.
- Search for the exact symbol or error. Batch independent lookups, reuse current findings and filter long logs. When a contract or workflow changes, update the existing guide briefly. Avoid duplicate reports.

## Keep BookMT offline

- Reading, search, annotations, analysis and speech synthesis must run on the device. Keep Internet and network-state permissions out of the merged manifest. Do not add HTTP clients, telemetry, ads, accounts, remote catalogues, online AI, cloud backup or sync.
- Use bundled voices or locally imported model packages with on-device inference. Do not download models at runtime, require network voices or delegate to Android system TTS, which may use a network service.
- Support manual local ZIP backups and Android file import and export. Request local-only sources in document pickers with `Intent.EXTRA_LOCAL_ONLY`. External providers control their own behavior.
- Development dependency resolution, Git and build-time model preparation may use the network. Reuse prepared assets in `.tts-cache/`. Follow the README if preparation is needed. Prefer `python tools/prepare_tts.py --offline` when downloads are cached.

## Protect the library

- Prefer app-owned copies of books, fonts and covers. Preserve book IDs, metadata, bookmarks, annotations and separate reading and listening positions when moving files or changing parsers. Keep source files and user data outside disposable caches.
- Preserve existing Room databases and ZIP backups. Use non-destructive migrations and keep versioned schemas in `app/schemas/`. Validate staged data before replacing live files. After a failed restore, require fresh confirmation before trying again.
- Treat documents, model archives and backups as untrusted input. Validate paths and sizes, bound decompression and memory use, and clean up partial writes without removing referenced files.

## Implementation

- BookMT uses a single Android module, `:app`. Under `app/src/main/java/com/TopMob/bookmt/`, keep domain contracts and use cases in pure Kotlin, persistence and platform integrations in `data/`, Compose UI and ViewModels in `presentation/`, and shared utilities and Hilt bindings in `core/`.
- Keep parsing, pagination, database and file operations, PDF processing and inference off the main thread. Reuse the injected `DispatcherProvider` where available. Propagate coroutine cancellation and handle failures at external boundaries.
- Use stable APIs compatible with `app/build.gradle.kts`, `gradle/libs.versions.toml` and the Gradle wrapper. Consult official documentation for unresolved version questions or changing behavior. Avoid deprecated APIs, unrelated upgrades and unnecessary dependencies.
- Use descriptive names and small, focused changes. Keep user-facing strings in both `values/` and `values-ru/`. Avoid placeholders and unrelated refactors. Add comments or docstrings only when requested. Preserve required directives and license notices.

## Verification

- Review the affected diff once at the end of the task. Avoid build, test and lint cycles after individual edits or commits.
- During implementation waves, run only the smallest check needed to resolve a concrete correctness question. For example, on Windows use `.\gradlew.bat :app:testDebugUnitTest --tests "*RestoreTransactionTest"`. Use `./gradlew` on Unix. Add `--offline` when dependencies are cached.
- Reserve the full suite, broad lint, packaging, emulator and end-to-end runs for the user-designated verification wave, an explicit request or a required project gate. Repeat a check only if relevant inputs changed or the result was inconclusive.
- Verify migrations, restore, deletion and other irreversible writes on isolated data before using real data. Preserve existing test coverage. Never disable checks to hide failures. Distinguish code review from tests actually executed.

## Git

- Check the current branch and working tree first. Stay on that branch. Preserve unrelated work, including staged changes. Respect requests for local-only work, no commits or no push.
- Commit each coherent unit when ready, before starting the next. A focused task can have one commit. Before each commit, check status and the staged diff. Include only task-owned files or hunks. Exclude secrets, signing keys, local IDE and SDK settings, caches, downloaded models and build outputs.
- If you made commits, push once at task end to the same branch on `origin` and verify the remote tip matches local `HEAD`. Never force-push. If blocked, preserve local work and report the reason.

## Communication

Respond in Russian. Use English for identifiers and concise commit messages. Match the language of existing documentation, using English for new technical guides by default. Keep reports brief and state what changed, which checks ran or were deferred, relevant limitations and Git status.
