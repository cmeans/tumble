# REST API

The phone answers at `http://tumble.local:8080`. Its IP address is on the main screen
too, for devices that can't look up `.local` names; see
[Finding the phone](#finding-the-phone). Every request needs the token from **Settings > REST interface**:

```sh
curl -H "Authorization: Bearer $TOKEN" http://tumble.local:8080/status
```

| Request | What it does |
|---|---|
| `GET /status` | What's happening now |
| `GET /settings` | Settings that can be changed remotely |
| `PUT /settings` | Changes some or all of them |
| `GET /sensors` | Every sensor the phone has, with readings from the shared ones |
| `GET /sensors/{key}` | One shared sensor |
| `GET /log` | Past shaking levels as CSV, one line every 10 seconds. The level is empty while the sensor has stopped |
| `POST /test` | Sends a `test` event to the webhook, or answers 400 if there's no `webhook_url` |
| `POST /reset` | Forgets the last run and goes back to `idle` |

Answers are JSON, except for the log. Errors look like `{"error": "what went wrong"}`,
with one of these statuses:

- 400: a bad value or request
- 401: a missing or wrong token
- 404 or 405: no such path, or not with that method
- 408: the request took too long to arrive
- 411: the body was sent in chunks, without a `Content-Length`
- 413 or 431: the body or the headers are too long
- 500: something went wrong on the phone
- 503: too many requests at once, so try again. One address can have 6 open

Tumble answers 408 if nothing arrives within 2 seconds, and closes a connection after a
minute at most. Both count from when it gets to the connection, so they can take longer
while it's busy.

## Status

```json
{
  "device": "Dryer",
  "host": "tumble.local",
  "state": "running",
  "state_since": "2026-01-31T18:05:00Z",
  "level_mg": 84.2,
  "threshold_mg": 40,
  "sensor_ok": true,
  "battery": {"percent": 100, "temperature_c": 31.5, "plugged_in": true},
  "wifi_dbm": -52,
  "uptime_seconds": 86400,
  "webhook": {
    "configured": true,
    "last_success": "2026-01-31T18:10:00Z",
    "last_error": "",
    "waiting": 0,
    "dropped": 0
  },
  "app_version": "0.1.0"
}
```

- `state` is `idle`, `running` or `done`. `done` lasts until the next run or a reset.
- `state_since` is about when the change really happened, not when it was confirmed. It's
  often early by up to 20% of `start_seconds` or `stop_seconds`, and further off if the
  machine paused or the sensor stopped around then.
- `wifi_dbm` can be null while the screen is off, because some phones stop measuring it.
- `sensor_ok` is false if the accelerometer has stopped. The state won't change until
  it's back.
- `webhook.waiting` is how many messages haven't been delivered yet. `webhook.dropped` is
  how many events and tests were lost since Tumble started, because
  [too many were waiting or the server refused them](#webhook-messages).

## Settings

```sh
curl -X PUT -H "Authorization: Bearer $TOKEN" \
  -d '{"threshold_mg": 40, "stop_seconds": 420}' \
  http://tumble.local:8080/settings
```

| Key | Allowed | Default |
|---|---|---|
| `threshold_mg` | 2 to 2000 | 25 |
| `start_seconds` | 10 to 3600 | 120 |
| `stop_seconds` | 10 to 3600 | 300 |
| `check_in_seconds` | 30 to 86400 | 300 |
| `device_name` | 1 to 40 characters, at least one of them visible | `Dryer` |
| `host_name` | Up to 50 letters, digits or hyphens | `tumble` |
| `webhook_url` | A full `http` or `https` URL, or empty. Use an IP address if the server's name has an underscore | Empty |

A load is done once the phone was still for 80% of `stop_seconds`, so set it to at least
1.5 times the longest pause mid-cycle, or more if pauses come close together.
`start_seconds` works the same way for shaking.

Keep `threshold_mg` well above what the phone reads when the machine is off, which is up
to about 10 mg. Otherwise a load never finishes.

Changes apply at once and survive a reboot. If any value is refused, nothing changes.
The token, port and shared sensors can only be changed on the phone.

## Finding the phone

The phone gets its address from your router (DHCP), so it can change. Tumble announces
itself on the local network with multicast DNS, so `tumble.local` always leads to the
current one. If the name is taken, for example by a second phone, it becomes
`tumble-2.local`. That can take a minute or so to notice if the network loses packets. You can
choose another name in Settings.

Multicast doesn't cross between networks or VLANs, and some routers block it between
Wi-Fi and wired devices. If `tumble.local` doesn't work for you, reserve an address for
the phone in your router. Many routers can also give it a name there, such as
`tumble.lan`; that name comes from the router, so an app can't set it.

## Webhook messages

Tumble sends a `POST` with a JSON body to `webhook_url`. Any server can receive it, such
as Home Assistant, Node-RED or your own; every 2xx answer counts as delivered. Services
that expect their own format, such as Discord or Slack, need something in between.

The JSON has the same fields as the status, without `threshold_mg`, `uptime_seconds` and
`webhook`, plus:

- `event`: `running`, `done`, `reset`, `test` or `check_in`
- `time`: when Tumble made the message. For `running` and `done`, that's when the change was
  confirmed; `state_since` says about when it began
- `check_in_seconds`: the longest wait until the next message, unless something is wrong
- `readings`: the values of each shared sensor, by key. Battery and Wi-Fi signal are always
  shared

Events are retried, in order, until they're delivered. If the server refuses one (a 4xx
answer other than 408 or 429), Tumble goes on to the next and tries the refused one again
later. Once it was refused twice and the server accepts a later message, it's dropped. If
the server refuses everything, all of it waits.

A `check_in` only describes the moment, so a newer one replaces any still waiting. Up to
50 messages wait. Beyond that, a `check_in` is dropped first, then the oldest `test`, then
the oldest event. Nothing is kept while `webhook_url` is empty, and emptying it while
Tumble is monitoring forgets whatever is waiting.

If Tumble stops for less than an hour, such as for a restart or an update, it continues
with the same state and undelivered events and tests. After a longer break it starts
over, so old news can't mislead anyone. It also starts over if the phone's clock is more
than an hour off after a restart. Rarely, a message that was on its way when Tumble
stopped arrives twice.
