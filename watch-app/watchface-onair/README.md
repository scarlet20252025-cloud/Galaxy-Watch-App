# watchface-onair

Wear OS Watch Face Format v2 watch face: **ON AIR · 像素电台**.

- Application ID: `com.scarlet.watchagent.watchface.onair`
- Canvas: 480×480
- Build: `gradle :watchface-onair:assembleDebug` from `watch-app/`
- Dynamic fields: hour/minute (four digit cards), month/day, weekday (Chinese + English), heart rate, battery %, steps, ambient time + date.
- Assets: `res/raw/watchface.xml` + pixel bitmap fonts in `res/drawable-nodpi/`.
- Source notes and layout: [`docs/91-watchface-onair.md`](../../docs/91-watchface-onair.md).
