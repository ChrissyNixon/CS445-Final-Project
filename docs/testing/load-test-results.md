# Concurrent sign-in and calendar load test

## Result

**Pass** — all 120 requests returned HTTP 200, with no request exceeding the
4,000 ms NFR-1 response-time limit.

| Endpoint | Requests | HTTP 200 | p95 response time | Maximum |
| --- | ---: | ---: | ---: | ---: |
| `GET /` | 40 | 40 | 2,088.9 ms | 2,089.6 ms |
| `POST /api/login` | 40 | 40 | 2,168.0 ms | 2,184.7 ms |
| `GET /api/events` | 40 | 40 | 2,089.4 ms | 2,091.7 ms |
| **Total** | **120** | **120** | — | — |

## Method

- Run date: 2026-12-08.
- Eight concurrent clients began together; each made five cycles of:
  `GET /`, successful `POST /api/login`, and authenticated `GET /api/events`.
- The calendar request used the same `from` and `to` query parameters as the
  browser UI.
- Requests ran against a fresh, isolated local SQLite database. The project's
  normal database was not used or modified.
- The test was rerun after fixing concurrent login-history writes. The
  authenticated calendar route and login were both included in the measured
  response times.

## Scope and limitations

This is a bounded local smoke/load test of eight concurrent clients and 120
requests, not a long-duration or production-capacity benchmark. It verifies
that the tested workload completed successfully and stayed within NFR-1; it
does not establish performance at larger user counts or on other hardware.
