# dsh-relay（vendored + SSE patch）

Vendored from `DING-HAO-RAN/dsh-watch` (`relay/`), MIT. Local change:

- `src/relay.mjs`: adds `GET /api/events` (Bearer auth, `text/event-stream`) and
  `emitEvent('dsh', {type,event,sessionId,at})` at the end of `onEventFrame()` so
  WatchAgent's `dsh_bridge.py --dsh-events` can refresh immediately instead of
  waiting for the fallback poll.
- Everything else is upstream behavior (pairing, REST, DSH cookie signing).
- Run: `node tools/dsh-relay/src/server.mjs --port 19390 --dsh-port <DSH port> --state-file <path>`
