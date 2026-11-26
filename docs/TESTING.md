# Testing

> 🇪🇸 **Resumen:** la suite corre con `mvn verify` (726 pruebas al momento de escribir
> esto). Usá `-Dskip.assets=true` para no descargar voces ni motores. Las pruebas de UI son
> headless: no crean un `Stage` real y usan `UiEventBus.inlineForTests()`. Las pruebas de
> concurrencia usan barreras con timeout, nunca `Thread.sleep` fijo.

## Quick commands

```bash
mvn -Dskip.assets=true verify              # full suite, no asset downloads
mvn -Dskip.assets=true test                # tests only
mvn -Dskip.assets=true -Dtest=BettingLifecycleTest test
mvn -Dskip.assets=true -Dtest='WalletService*Test' test
```

Requirements: **JDK 25** and Maven 3.9+. The enforcer rejects older versions.

## What the suite covers

| Category | Examples |
|---|---|
| Pure unit | `BettingMathTest`, `MoneyAndRetryTest`, `TtsTextSanitizerTest`, `ChecksumTest` |
| Spring integration | `BettingLifecycleTest`, `WalletServiceConcurrencyTest`, `AppSettingsServiceTest` |
| Concurrency | `BettingConcurrencyTest`, `WalletServiceConcurrencyTest`, `TrackSchedulerConcurrencyTest` |
| Discord translation | `CommandDispatcherTest`, command handlers, `EmbedLimitsTest` |
| UI/FXML | `FxmlControllerWiringTest`, `FxmlTranslationsTest`, `UiRouterTest`, `SectionControllersTest` |
| Headless JavaFX | no real `Stage`/`Scene`; controllers use mocks and `UiEventBus.inlineForTests()` |
| Process/network fakes | `ProcessRunnerTest`, `EngineUpdaterTest`, `YtDlpResolverTest`, `HttpFetcherImplTest` |
| Security | `EncryptedFileSecretStoreTest`, `TokenPatternsTest`, token redaction, path traversal |

## Isolation rules

- Spring tests use `src/test/resources/application.properties`: a file H2 database under
  `target/test-db`, `create-drop` schema, and the encrypted-file secret store. They never
  touch the real OS keychain or the developer's data folder.
- Tests that create wallets, events, settings or ledger rows clean up in
  `@BeforeEach`/`@AfterEach`; do the same in new integration tests.
- Use `@TempDir` for files. Do not write to the repository root or the user's home.
- Restore any system property, locale or static cache you change (`AppPaths`, `os.name`,
  `user.name`, `jpackage.app-path`, `Locale.setDefault`). Several tests mutate these and
  restore them in `finally`.
- UI tests must not require a display. Prefer mocks and the `UiRouter.SceneFactory` test
  seam; use `UiEventBus.inlineForTests()` so assertions are synchronous.
- Never use a bare `CyclicBarrier.await()`. Always give it a timeout so a broken task
  cannot hang the JVM; the same applies to `Future.get`.

## Flakiness checklist

- No fixed `Thread.sleep` to wait for a background result; use a `CountDownLatch` or a
  bounded `Future`.
- No real ports or website calls. `HttpFetcher` has a test stub; `ProcessRunnerTest`
  compiles a tiny helper class and uses the local JDK.
- Time comparisons allow for H2's microsecond rounding (truncate to milliseconds or allow
  a small drift).
- Concurrency tests should assert invariants (no orphan `PLACED` bets, one wallet row,
  ledger sum) rather than a particular interleaving.

## Adding a regression test

1. Reproduce the bug with the smallest possible test; mock everything outside the class.
2. Make the assertion describe the invariant, not the implementation.
3. Run the single class until green, then the full suite.
4. If the test changes global state, restore it in `finally`/`@AfterEach`.

## Test-only helpers

- `TestTokens` holds clearly fake token-shaped literals for redaction tests.
- `UiEventBus.inlineForTests()` delivers synchronously.
- `UiRouter` has a package-private constructor that accepts a `SceneFactory`.
- `MediaCache`, `VoiceRegistry`, `PiperTtsEngine` and `EngineInstaller` expose package-private
  test seams that keep them out of the real data folder.

`--self-test` is the packaged-build equivalent of this suite: it checks the database,
translations, credential store, bundled assets and native libraries without a display.
