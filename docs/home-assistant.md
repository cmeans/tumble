# Connect Home Assistant

[`tumble.yaml`](../home-assistant/tumble.yaml) is a ready-made
[package](https://www.home-assistant.io/docs/configuration/packages/) with sensors for
the state, shaking level, battery and last check-in, and alerts for when:

- the dryer is done
- the phone's check-in is 10 minutes late, its battery gets hot, or its motion sensor
  stops

If the phone was already late when Home Assistant started, it first gets one more interval
and a minute to check in, so 6 minutes by default. If the motion sensor had already
stopped, that alert comes about 10 minutes after the start.

## Set it up

1. If you don't use packages yet, add this to `configuration.yaml`:

   ```yaml
   homeassistant:
     packages: !include_dir_named packages
   ```

2. Copy `tumble.yaml` into a `packages` folder next to `configuration.yaml`.
3. Make up a long random webhook ID, for example with `openssl rand -hex 16`. Anyone on
   your network who knows it can send fake events. Add it to `secrets.yaml`:

   ```yaml
   tumble_webhook_id: your-webhook-id
   ```

4. In `tumble.yaml`, change `notify.notify` to the action for your phone, such as
   `notify.mobile_app_my_phone`. It's there once, in `tumble_notify`, which sends every
   alert.
5. Check the configuration under **Developer tools**, then restart Home Assistant.
6. In the app's Settings, set the webhook **URL** to
   `http://homeassistant.local:8123/api/webhook/your-webhook-id`. If the name doesn't
   work, use the IP address. To paste it from a computer instead, set `webhook_url` with
   the [REST API](api.md#settings).
7. Tap **Send a test** on the main screen. If the alert arrives, the others will too.

## If nothing arrives

- **The app says it can't reach the webhook:** check the URL. Old phones often
  can't use modern HTTPS, so use plain HTTP inside your home.
- **The app says it reached the webhook, but nothing happens:** the webhook ID is
  probably wrong. Home Assistant accepts any ID and only mentions unknown ones in its
  log.
- **Messages sent from outside your network are ignored.** That's on purpose: the
  webhook is `local_only`.

## Change settings from a dashboard

The [REST API](api.md) works with Home Assistant's
[`rest_command`](https://www.home-assistant.io/integrations/rest_command/):

```yaml
rest_command:
  tumble_set_trigger:
    url: http://tumble.local:8080/settings
    method: put
    headers:
      Authorization: !secret tumble_authorization # Bearer <token>
    content_type: application/json
    payload: '{"threshold_mg": {{ level | int }}}'
```

Keep `level` well above what the phone reads when the machine is off, which is up to about
10 mg. Otherwise a load never finishes.
