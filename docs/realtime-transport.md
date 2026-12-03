# Realtime transport (MQTT / Phoenix)

The SDK receives realtime events (new comments, updates, delivered/read, typing) over **MQTT by default**.
An app can be switched, on the server side, to the Phoenix realtime gateway. The SDK reads the choice
from `/config` (`realtime_transport`, `realtime_url`); there is nothing to configure in the app.

| `realtime_transport` | Receiving | Typing publish | Presence / custom events | Channel room comments |
|----------------------|-----------|----------------|--------------------------|-----------------------|
| `mqtt` (default, also missing/unknown/`unknown`) | MQTT | MQTT | MQTT | MQTT |
| `both` | Phoenix | Phoenix **and** MQTT | MQTT | MQTT |
| `phoenix` | Phoenix | Phoenix | **not available** (no-op) | **not realtime** (sync only) |

Server facts this follows (qiscus-sdk-api `api/sdk/v2/realtime.go`, qismo-realtime `lib/`):

- For an app on `phoenix`, `/config` answers `enable_realtime: false` and
  `broker_url: "realtime-disabled.invalid"` so that SDKs without Phoenix poll `/sync`. This SDK keeps
  realtime on in that case when `realtime_url` is a usable `wss://` URL (no MQTT broker is used).
- Transitions are only `mqtt` <-> `both` <-> `phoenix`.
- The gateway forwards comments, updates, notifications, delivered/read, typing and AI typing. It drops
  presence, custom events and channel room comments.

## Rules

- `realtime_url` must be a `wss://` URL. If it is empty or invalid: `both` stays on MQTT, `phoenix` has no
  realtime (the periodic sync keeps working).
- Every connect and reconnect fetches a new one-time socket token (`GET api/v2/mobile/realtime_token`,
  `{"results":{"token","expires_at","url"}}`); room channels use
  `GET api/v2/mobile/realtime_room_token?room_id=`.
- `both`: if Phoenix cannot be reached 3 times in a row before it ever joined (token fetch, socket failure
  or refused join) the SDK receives over MQTT for the rest of the session (until the next `/config`).
  `phoenix`: there is no broker to fall back to, the SDK keeps reconnecting with backoff (cap 60 s) and the
  periodic sync covers the gap.
- Reconnects use exponential backoff with jitter; the backoff is reset only after the connection stayed up
  30 s. A connect that never opens is dropped after 20 s.
- After every (re)join of the user channel the SDK runs a sync. The gateway `resync` event
  (`payload` = JSON string with `jitter_ms`) triggers a sync after a random 0..jitter_ms wait;
  `transport_changed` (`payload` = JSON string with `transport`) reloads `/config` after a random
  0..5 s wait and switches transport.
- A room channel is joined when the room is subscribed (max 200 rooms per socket) and left when it is
  unsubscribed. After `room_left` (or a server close) the room is not rejoined. A refused join
  (`unauthorized`: not a member, over the cap, or a transient refusal when the gateway cannot read
  Redis and fails closed) is not retried in a loop: the room stays wanted, is joined again on the next
  reconnect, and an explicit re-subscribe retries it at most every 30 s. A join timeout is retried a
  few times.
- Presence (`publishOnlinePresence`, `subscribeUserOnlinePresence`) and custom room events: in `phoenix`
  mode those APIs do nothing.
- No `Origin` header is sent on the websocket.

## Code map

- `QiscusPusherApi`: transport selection (`currentMode()`), MQTT code path unchanged in `mqtt` mode.
- `data/remote/phoenix/PhoenixSocket`: Phoenix v2 socket (frames, heartbeat, refs, reconnect with backoff + jitter).
- `data/remote/phoenix/PhoenixRealtimeClient`: `user:me` / `room:<id>` channels and event mapping.
- `data/remote/phoenix/RealtimeTransportMode`: config parsing and the fallback rules.
