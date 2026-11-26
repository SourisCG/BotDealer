# Configuration

> 🇪🇸 **Resumen:** la configuración de infraestructura vive en
> `src/main/resources/application.properties` (sin secretos) y se puede sobrescribir con
> `<dataDir>/config/application.properties`. Los ajustes de economía, música y voz se
> guardan en la base H2 como claves tipadas. El token de Discord nunca se guarda ahí: va al
> llavero o a un archivo cifrado.

## Data folder

| Platform | Default |
|---|---|
| Windows | `%APPDATA%\BotDealer` |
| Linux / macOS | `~/.local/share/BotDealer` (XDG), falling back to `~/.botdealer` |

Pin it before startup with `-Dbotdealer.data.dir=/path/to/folder` (the portable builds and
tests use this). Inside the folder:

| Folder | Contents |
|---|---|
| `db/` | H2 database (wallets, events, bets, settings) |
| `config/` | Optional `application.properties` overrides |
| `logs/` | Rotating logs with token-shaped text redacted |
| `secrets/` | AES-256-GCM encrypted credentials when no keychain is available |
| `voices/` | Piper `.onnx` + `.onnx.json` pairs |
| `engines/` | yt-dlp, Deno and the challenge solver |
| `cache/` | Media downloads and synthesized speech (pruned) |

## Infrastructure properties

`src/main/resources/application.properties` is committed and contains no secrets.

| Key | Default / meaning |
|---|---|
| `spring.application.name` | `botdealer` |
| `spring.main.web-application-type` | `none` (desktop app, no web server) |
| `spring.datasource.url` | H2 file under `${botdealer.data.dir}/db/botdealer` |
| `spring.datasource.username` / `password` | `sa` / empty |
| `spring.jpa.hibernate.ddl-auto` | `update` (Hibernate keeps the local schema current) |
| `spring.jpa.open-in-view` | `false` (queries are explicit, not lazy on the UI thread) |
| `botdealer.log.dir` | `${botdealer.data.dir}/logs` |
| `botdealer.security.store` | `auto`, `keyring` or `file` |
| `logging.level.*` | root `INFO`, Spring/Hibernate `WARN` |

### Overrides

Create `<dataDir>/config/application.properties` and put only the keys you want to change:

```properties
# Force the encrypted-file credential store (useful on headless Linux)
botdealer.security.store=file

# Point the database somewhere else
spring.datasource.url=jdbc:h2:file:/mnt/ssd/BotDealer/db/botdealer
```

Environment variables and `JAVA_TOOL_OPTIONS` also work. For a proxy, use JVM options, not
an application property:

```bash
JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=proxy.example -Dhttps.proxyPort=3128" ./BotDealer
```

## Runtime settings

These live in the `app_settings` table and are edited from the wizard/screens or the
commands. Unparseable values fall back to the default instead of breaking startup.

| Key | Default | Meaning |
|---|---|---|
| `app.language` | `en` | UI/bot language (`en` or `es`) |
| `app.onboardingComplete` | `false` | Set when the wizard finishes |
| `economy.currency.singular` | `chorizo` | Currency name |
| `economy.currency.plural` | `chorizos` | Currency name, plural |
| `economy.currency.symbol` | 🌭 | Currency symbol |
| `economy.startingBalance` | `100` | First wallet balance |
| `economy.dailyAmount` | `25` | Daily reward |
| `economy.dailyCooldownHours` | `24` | Daily cooldown |
| `economy.rakePercent` | `0` | Parimutuel rake |
| `music.engine` | `AUTO` | `AUTO`, `YOUTUBE_DIRECT` or `YTDLP` |
| `music.defaultVolume` | `100` | 0–200 |
| `music.maxQueueSize` | `100` | Bounded queue per guild |
| `music.maxTrackMinutes` | `30` | 0 disables the limit |
| `music.folder` | empty | Local music folder override |
| `music.cacheMaxMb` | `2048` | Media cache cap; 0 disables it |
| `tts.enabled` | `true` | Master speech switch |
| `tts.voice` | empty | Voice id; empty uses the default |
| `tts.speed` | `1.0` | Piper `length_scale` (clamped to 0.5–2.0) |
| `tts.readAloud` | `false` | Read the voice channel chat |
| `tts.duck` | `true` | Lower music while speaking |
| `tts.duckPercent` | `25` | Ducking percentage (0 keeps a muted guild muted) |
| `tts.maxLength` | `300` | Max characters per utterance |

### Per-guild overrides

`guild_config` holds overrides for currency, starting balance, daily reward/cooldown,
minimum/maximum bet, language, admin role and DJ role. Blank values fall back to the
application defaults; `Servers` in the app edits them. Music queue/track limits and all
speech settings are global, not per guild.

## Secrets

`botdealer.security.store=auto` probes the OS keychain (bounded by a timeout) and falls
back to `secrets/discord_token.enc`. `keyring` forces the keychain; `file` forces the
encrypted file. Secrets never enter the database or the logs. See [SECURITY.md](SECURITY.md).
