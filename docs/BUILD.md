# Building and packaging BotDealer

> 🇪🇸 Resumen: `mvn verify` compila y prueba; `mvn -Ppackage -Djpackage.type=... package`
> genera un instalador autocontenido (rpm, deb, exe o app-image) que ya incluye su propio
> Java, así que el usuario final no instala nada.

## Requirements

- **JDK 25** (JDAVE, the Discord voice encryption library, requires it).
- **Maven 3.9+**.
- To build installers: a JDK whose `jlink` works (any standard Temurin/Liberica/Zulu build).
- Platform tools jpackage shells out to:
  - `.rpm` → `rpmbuild` (`sudo dnf install rpm-build`)
  - `.deb` → `fakeroot` + `dpkg-deb` (`sudo apt-get install -y fakeroot`)
  - `.exe` → WiX Toolset 3.x (`candle.exe`/`light.exe`); install it on the Windows machine
    that builds the installer

## Everyday commands

```bash
./mvnw verify -Dskip.assets=true   # compile + 726 tests (offline, no asset downloads)
./mvnw package                     # standalone jar with bundled Piper voices
./mvnw javafx:run                  # run the desktop app from sources
./packaging/linux/build-appimage.sh   # Linux .AppImage + standalone jar
```

## Installers

```powershell
.\packaging\windows\build-exe.ps1     # Windows .exe installer + standalone jar
```

```bash
./mvnw -Ppackage -Djpackage.type=app-image package   # portable folder under target/dist
./mvnw -Ppackage -Djpackage.type=rpm package         # Fedora / RHEL
./mvnw -Ppackage -Djpackage.type=deb package         # Debian / Mint / Ubuntu
./mvnw -Ppackage -Djpackage.type=exe package         # Windows installer
```

Artifacts land in `target/dist/`. The application image bundles its own Java runtime
(jlink), so end users install nothing else.

### Versioning

`--app-version` comes from `${app.version}`, which defaults to the project version.
Release builds override it from the tag:

```bash
mvn -Ppackage -Djpackage.type=rpm -Dapp.version=1.2.3 package
```

### Using a different JDK for packaging

`jpackage` runs from `${jpackage.home}`, which defaults to the JDK running Maven.
Some Linux distributions ship a modified `java.security` and `jlink` then refuses to
build a runtime image ("java.security has been modified"). Point the build at a clean
JDK instead:

```bash
mvn -Ppackage -Djpackage.type=rpm -Djpackage.home=/opt/jdk-25 package
```

## How the image is assembled

1. `maven-jar-plugin` writes the **plain** application jar (the Spring Boot fat jar is
   skipped: jpackage needs a normal classpath jar, not nested jars).
2. `maven-dependency-plugin` copies every runtime dependency next to it in `target/app`.
3. `AssetFetcher` downloads the two bundled Piper voices (`es_MX-claude-high` and `en_US-amy-medium`) into the jar (`--voices-only`) and `yt-dlp`/`Deno` into `target/app/engines` (`--engines-only`). Skip downloads with `-Dskip.assets=true`.
4. `jpackage` builds a jlink runtime and a native launcher, then bundles `target/app`.

### Installer size

| Content | Approximate size |
|---|---|
| Java runtime (jlink) + application + dependencies | ~250 MB |
| Two bundled Piper voices (inside jar) | ~126 MB |
| yt-dlp + Deno | ~120 MB |
| **Total application image** | **~500 MB** |

This is the cost of the "the user installs nothing" requirement: offline speech and a
self-contained music engine, both bundled. `-Dskip.assets=true` builds a ~250 MB
installer instead, which downloads the engines and voices on first use.

JavaFX is loaded from the **classpath** (the platform classifier jars Maven already
resolved). That works as of JavaFX 25 because the main class is deliberately *not* a
`javafx.application.Application` subclass — see `BotDealerApplication`.

The jlink runtime must contain the modules listed in `jpackage.modules`. `jdk.security.auth`
is easy to miss and matters: without it the freedesktop keychain backend cannot load
`com.sun.security.auth.module.UnixSystem` and the packaged app silently falls back to the
encrypted file store.

## Distribution artifacts

| Artifact | Platform |
|---|---|
| `BotDealer-<v>.exe` | Windows installer (zero dependencies) |
| `BotDealer-<v>.rpm` | Fedora / RHEL installer |
| `BotDealer-<v>.deb` | Debian / Mint / Ubuntu installer |
| `BotDealer-<v>-x86_64.AppImage` | Linux portable AppImage (zero dependencies) |
| app-image folder / zip | Portable image with its own runtime |
| `BotDealer-<v>.jar` | Cross-platform jar with voices embedded (requires Java 25) |

Release builds also run the packaged app with `--self-test`, which boots Spring, checks
the database, the credential backend and the bundled assets, then exits with a status
code. That catches packaging regressions (like a missing jlink module) before a release is
published.

## Manual verification after UI changes

FXML is resolved at load time, so a typo in a controller field or an `fx:id` only shows
up when the screen is opened. Before a release, launch the app and click through every
sidebar entry once (Dashboard, Events, Wallets, Music, Text to speech, Servers, Settings,
About). `FxmlTranslationsTest` already covers missing translation keys, but it cannot
check controller wiring.

For a packaged build, `BotDealer --self-test` covers everything that does not need a
display: database, translations, credential store, native libraries and bundled assets.
