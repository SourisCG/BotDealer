# Commands

> 🇪🇸 **Resumen:** esta es la referencia completa de comandos. Los comandos se registran
> por servidor. `/botdealer` funciona también por mensaje directo; el resto requiere un
> servidor. Las acciones de administración piden Manage Server, Administrator, ser dueño
> del servidor o tener el rol de administración configurado. Controlar la música pide estar
> en el canal de voz del bot o Manage Server. Cambiar la voz o la lectura en voz alta pide
> el mismo permiso de administración.

## `/botdealer`

| Subcommand | What it does |
|---|---|
| `help` | Shows the command card |
| `ping` | Gateway latency |
| `version` | Bot version |

Works in direct messages too.

## `/chorizos`

| Subcommand | What it does |
|---|---|
| `balance` | Your wallet, or another member's wallet |
| `daily` | Claims the daily reward when the cooldown elapsed |

## `/bet`

| Subcommand | What it does |
|---|---|
| `place event:<id> option:<id> amount:<n>` | Debits the stake and records the bet |
| `list [event:<id>]` | Lists open events, or the card of one event |
| `mine` | Your last 15 bets |

The event must belong to the current server. Fixed odds are frozen at placement; the
minimum/maximum bet and all amounts are controlled by the services.

## `/event` (managers)

| Subcommand | What it does |
|---|---|
| `create title option1 option2 [option3…5] [mode] [odds] [closes_in_minutes]` | Creates and opens an event |
| `close event:<id>` | Stops accepting bets |
| `settle event:<id> winner:<option-id>` | Pays the winners atomically |
| `cancel event:<id>` | Refunds every stake |

Close/settle/cancel verify that the event belongs to the caller's server.

## `/economy` (managers)

| Subcommand | What it does |
|---|---|
| `give user amount` | Credits a wallet |
| `remove user amount` | Debits a wallet (fails if funds are insufficient) |
| `set user amount` | Sets an absolute balance; a no-op change is accepted |

## Music

| Command | What it does |
|---|---|
| `/play query` | Joins your voice channel and queues a YouTube URL or search |
| `/pause`, `/resume` | Pauses/resumes |
| `/skip`, `/stop` | Skips the current track / stops and clears |
| `/queue` | Numbered queue |
| `/nowplaying` | Current track card |
| `/volume 0–200` | Sets the volume |
| `/loop` | Cycles off → track → queue |
| `/shuffle` | Toggles shuffle |
| `/disconnect` | Leaves the voice channel |

Control commands require being in the bot's voice channel or having Manage Server.

## `/tts`

| Subcommand | What it does |
|---|---|
| `say text` | Speaks a phrase in the bot's voice channel |
| `join`, `leave` | Connects/disconnects voice |
| `voice [name]` | Lists voices or selects one (manager) |
| `on`, `off` | Toggles read-aloud (manager) |
| `status` | Engine, voice and read-aloud status |

`on`, `off` and `voice` change global settings and require Manage Server/Administrator.
Read-aloud only reads the text chat of the bot's voice channel, from members in that
channel, and needs the privileged Message Content intent.
