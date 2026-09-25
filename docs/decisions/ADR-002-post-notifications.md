# ADR-002: POST_NOTIFICATIONS permission for reading-goal reminders

- **Status:** Accepted (2026-09-24)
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
