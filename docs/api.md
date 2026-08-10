# Meridian REST API

Base path: `/jobs`. All request and response bodies are JSON (`Content-Type: application/json`).

## Job status lifecycle

One-shot jobs: `scheduled → claimed → completed | dead_letter`. A failed attempt returns the job
to `scheduled` with a retry schedule computed by the coordinator (ADR-0003); exhausting `maxRetries`
moves it to `dead_letter`. Cron jobs follow the same states but `dead_letter` means the schedule is
paused (see `CONTEXT.md`).

## POST /jobs — create a job

**Request body**

| Field | Type | Required | Notes |
|---|---|---|---|
| `jobType` | `"ONE_SHOT"` \| `"CRON"` | yes | |
| `payload` | string | no | A JSON document serialized as a string (e.g. `"{\"url\":\"…\"}"`). |
| `cronExpr` | string | no | Cron schedule; only meaningful for `CRON`. |
| `runAt` | string (ISO-8601 instant) | no | First due time for one-shot jobs. Omitted → due immediately. |
| `maxRetries` | integer ≥ 0 | no | Retry budget per occurrence. `null` (omitted) → system default (`meridian.retry.default-max-retries`, default 3). |

**Responses**

- `201 Created` — job persisted in `scheduled` status; `Location: /jobs/{id}`.
- `400 Bad Request` — `maxRetries` present and negative; or the body is not valid JSON, or `jobType`
  is missing or not one of the enum values.

**Validation enforced today:** `jobType` is required (missing or unknown → 400); `maxRetries` must
be `null` or ≥ 0 — anything negative is rejected. Not yet enforced: `payload` must be valid JSON
(an invalid payload currently fails server-side with 500 rather than 400).

**Example**

```bash
curl -i -X POST http://localhost:8080/jobs \
  -H "Content-Type: application/json" \
  -d '{"jobType":"ONE_SHOT","payload":"{\"url\":\"https://example.com\"}","maxRetries":5}'
```

## GET /jobs — list jobs

- `200 OK` — array of `Job` objects, newest first.

## GET /jobs/{id} — fetch one job

- `200 OK` — the `Job` object.
- `404 Not Found` — no job with that id.

## POST /jobs/{id}/completions — report a terminal result (worker → coordinator, ADR-0004)

**Request body:** `{"startedAt": "<ISO-8601 instant>", "success": true|false, "errorMessage": "<string|null>"}`

The coordinator writes the execution row and computes the retry / dead-letter transition. Reports
for jobs not in `claimed` status are rejected, so a retried duplicate report is harmless; occurrence
keys (ADR-0001) give the destination side-effect its idempotency.

**Responses**

- `204 No Content` — accepted and applied.
- `409 Conflict` — the job exists but is not in `claimed` status (duplicate report, or it was never
  claimed / already completed).
- `404 Not Found` — unknown job.

## Job object

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "jobType": "ONE_SHOT",
  "payload": "{\"url\":\"https://example.com\"}",
  "cronExpr": null,
  "runAt": "2026-08-09T10:00:00Z",
  "status": "SCHEDULED",
  "createdAt": "2026-08-09T09:59:00Z",
  "maxRetries": 5,
  "attempt": 0,
  "nextAttemptAt": null,
  "occurrenceKey": null
}
```

| Field | Meaning |
|---|---|
| `status` | `SCHEDULED` \| `CLAIMED` \| `COMPLETED` \| `DEAD_LETTER` |
| `attempt` | Failed attempts so far for this occurrence (incremented only on reported execution outcomes, ADR-0003) |
| `nextAttemptAt` | When the next retry becomes claimable; `null` unless a retry is scheduled |
| `occurrenceKey` | Idempotency key assigned at first claim, fixed across retries and reassignments (ADR-0001) |
