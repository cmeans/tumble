# Contributing

Bug reports and pull requests are welcome. For anything large, please open an issue
first so we can agree on the approach.

Before sending a pull request, run what CI runs:

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
python3 home-assistant/test/run.py
```

The second one tries `tumble.yaml` in a real Home Assistant and needs Docker or Podman,
and its first run downloads an image that takes about 2.6 GB on disk.
You only need it if you change that file or the webhook messages. It sends its own copy
of a message, so update the one in `run.py` to match yours.

## How the code is laid out

| Package | What's in it |
|---|---|
| `org.intfar.tumble.core` | Detection, settings, REST and webhook delivery. No Android imports, so it can be unit tested. |
| `org.intfar.tumble.sensors` | Extra readings the phone can share |
| `org.intfar.tumble.ui` | The screens |
| `org.intfar.tumble` | The service that connects everything |

Samples flow one way: accelerometer → `VibrationMeter` (one level every 2 seconds) →
`ActivityDetector` (idle, running or done) → `Outbox` → `Webhook`.

## Add a sensor

**The phone's own hardware sensors are found automatically.** One that Tumble doesn't
know is called `type_<number>`. To give it a name and unit, add a line to
`SensorTypes`.

**For anything else,** such as free storage or the next alarm, implement
`ReadingSource` and add it in `SensorHub.create`. `WifiSource` is a short example. It
then shows up on the Sensors screen, in `GET /sensors`, and in check-ins once it's
ticked.

Please keep it that way: nothing new is shared until the owner ticks it. (Only the
shaking level, battery and Wi-Fi signal always are.) A source that needs a new permission,
or that could reveal who is home or what they're saying, needs an issue first.

## Add a setting

1. Add it to `Setting`, with its default and limits. Use `PHONE_ONLY` if it affects who
   can reach the phone or what it shares.
2. Give `Settings` a getter.
3. Add it to `res/xml/settings.xml`, with a `SettingPreference` if it's typed in, and to `docs/api.md` if it's remote.

## Ground rules

- **Android 4.1 has to keep working.** Lint fails the build if you use something newer
  without checking the version.
- **No runtime dependencies.** It keeps the app small and able to run on old phones.
- **Test what you change** in `core`. For the rest, say which phone and Android version
  you tried it on.
