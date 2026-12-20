# Tumble

Turn an old Android phone into a sensor that knows when your dryer is done.

Put the phone on the dryer. Tumble feels it shake, works out when a load starts and
finishes, and tells [Home Assistant](https://www.home-assistant.io/) or any other
server that accepts a webhook. It helps where watching power use doesn't, and it works
for anything that shakes while it runs: washers, pumps, fans, compressors.

- **Runs by itself.** Everything happens on the phone. It resumes after a reboot
  if the phone has no screen lock, and keeps up to 50 events until they're delivered or
  the server refuses them. If it was off for more than an hour, it starts over, without
  the load or events from before.
- **Made for old phones.** Android 4.1 and later, no Google account, no dependencies,
  and an APK of about 100 KB.
- **Adjustable from anywhere at home.** Use the phone's screen or the
  [REST API](docs/api.md) at `http://tumble.local:8080`.
- **More than shaking.** Share any other sensor the phone has, if you choose to.

## Install

1. Download the APK from the [latest release](https://github.com/cmeans/tumble/releases/latest),
   or [build it](#build).
2. Install it with `adb install`, or copy it to the phone and open it there after
   allowing unknown sources. Old phones often can't download from GitHub themselves.
3. Open Tumble. It starts monitoring right away.
4. Turn off the phone's screen lock (PIN, pattern or password). With one, many phones
   don't let Tumble start after a restart until someone unlocks them. Without one, anyone
   holding the phone can [read its token](SECURITY.md).
5. [Connect Home Assistant](docs/home-assistant.md), or put another server's address in
   **Settings**. It gets [plain JSON](docs/api.md#webhook-messages).

## Set the trigger level

Shaking is measured in mg, thousandths of a g. A still phone reads up to about 10 mg.

1. Put the phone where it stays cool and can't slide off, and plug it in.
2. Start the dryer and wait a minute.
3. Tap **Set from current shaking**. If it still says there's too little shaking after
   another minute, move the phone to a spot that shakes more.

Do this again whenever you move the phone: another spot can shake much less, and then
loads go unnoticed. If you set the level by hand, keep it well above what the phone
reads when the machine is off. Otherwise the load never finishes.

By default, a load is running after 2 minutes of shaking and done after 5 minutes of
stillness. Both allow for a few odd moments: 80% of the time is enough, so 4 minutes of
stillness can already end a load. If your dryer pauses mid-cycle, set the stillness time
to at least 1.5 times the longest pause, or more if pauses come close together. `GET /log`
gives you a CSV of past levels if you'd like to see a whole load.

> [!WARNING]
> Heat is hard on old batteries. Keep the phone off hot surfaces and away from the
> exhaust, and stop using it if the battery swells. The Home Assistant setup includes a
> temperature alert.

## Privacy and security

Tumble sends data only to the webhook URL you enter. It has no analytics and
doesn't ask for the camera, microphone or location. The REST API needs a random token,
but it's plain HTTP: keep it on a network you trust, and never forward its port to the
internet. You can switch it off in Settings. See [SECURITY.md](SECURITY.md).

## Build

You need JDK 21 or later and the Android SDK. The first run of the tests downloads two
versions of Android, about 300 MB.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. Its signature differs from the
released one's, so uninstall one before you install the other. That deletes the settings.

## Contribute

[CONTRIBUTING.md](CONTRIBUTING.md) explains how the code is laid out and how to add a
sensor, which usually takes one line or one small class.

## License

[Apache 2.0](LICENSE)
