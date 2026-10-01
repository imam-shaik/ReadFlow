# ADR-002: POST_NOTIFICATIONS permission for reading-goal reminders

- **Status:** Accepted (2026-09-24); addendum accepted (2026-10-01, RP-007)
- **Context:** F11 requires optional daily reading reminders. On Android 13+ (API 33)
  posting notifications requires the runtime `POST_NOTIFICATIONS` permission.
  AGENTS rule 4/9: permissions require an ADR.
- **Decision:** Add only `android.permission.POST_NOTIFICATIONS`. It is requested at the
  moment a user opts into a reminder (never on first launch), the feature degrades
  honestly when denied (WorkManager still runs, notification is skipped), and no other
  notifications exist in the app.
- **Alternatives:** Exact alarms (`SCHEDULE_EXACT_ALARM`) rejected — extra permission and
  F11 does not demand minute-level precision; inexact WorkManager delays are honest.
  Foreground services rejected — unnecessary battery cost.
- **Consequences:** Settings → Apps → ReadFlow → Notifications remains the user's
  kill switch; `ReminderWorker` checks `areNotificationsEnabled()` before posting.

## Addendum (2026-10-01, RP-007): RECEIVE_BOOT_COMPLETED

- **Context:** F12.5 requires reminders to survive reboot — `ReminderRescheduleReceiver`
  listens for `BOOT_COMPLETED`. Investigation during RP-007 established that the
  permission was *already present in the merged manifest*, but only transitively:
  `androidx.work:work-runtime:2.12.0` declares it for WorkManager's own internal
  receiver. The app's own source never declared it, so boot delivery for ReadFlow's
  receiver depended entirely on a library's manifest detail — silent breakage if
  work-runtime ever drops it or the dependency changes. AGENTS rule 9: a permission
  in our manifest needs an ADR.
- **Decision:** Declare `RECEIVE_BOOT_COMPLETED` explicitly in the app manifest,
  alongside POST_NOTIFICATIONS above. It is a normal (install-time, no runtime
  prompt) permission with a single use: re-enqueueing the app's own WorkManager
  reminder chain (`ReminderRescheduleReceiver`, `exported="false"`). The other
  rearm triggers (`MY_PACKAGE_REPLACED`, `TIMEZONE_CHANGED`, `TIME_SET`) need no
  permission.
- **Alternatives:** Doze/WorkManager-only persistence rejected — WorkManager work is
  persisted, but its computed delays drift across clock/timezone changes and reboot
  delivery is not guaranteed without the broadcast; the receiver recomputes each
  reminder from its weekly pattern per D10 (java.time, DST-safe). Relying on the
  transitive work-runtime declaration rejected — see Context; the guard below only
  stays meaningful while the app declares the permission itself.
- **Consequences:** No user-visible surface; `scripts/check-manifest.sh` now fails CI
  if either permission is ever dropped from the merged manifest.
