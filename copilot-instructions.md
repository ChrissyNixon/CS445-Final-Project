Redhawk Student Scheduler spec (read before every change)

Students keep a calendar of personal and university events and get reminders before them.

Stack
Java with Maven. Package edu.redhawk.
RedhawkScheduler serves pages and /api/ requests in handle(HttpExchange). Database: SQLite.
Tests: JUnit 5 with mvn test.
Rules (do not change)
Keep request handling in RedhawkScheduler. Put rules in service classes (like MaintainerService) so JUnit can test them.
Reuse PasswordUtil.hash and PasswordUtil.verify.
Validate on the server too: a request sent straight to /api/ gets the same checks as the form.
Ask before adding a dependency or framework.
Existing behavior (already tested)
POST /api/settings takes {tz, remind}. Preset reminder options save correctly.
Wrong passwords show "Incorrect username or password".
NFRs
NFR-1: every request finishes within 4,000 ms (handle() logs a warning if not).
Lockout: after 5 wrong passwords in a row, sign-in is blocked for 1 minute.
Slice 1: Custom reminder time (REQ-12)
Longest reminder: 10,080 minutes (7 days).
UI: the Settings page keeps the presets and adds a working custom box in minutes.

Acceptance criteria:

AC-R1: Given a student types 30 in the custom box and saves, when they reopen Settings, then 30 minutes is shown.
AC-R2: Given -1, typed in the box or sent straight to /api/settings, then it is refused with a message giving the allowed range, and the setting is unchanged (TC-07).
AC-R3: Given exactly the longest reminder, then it saves; given one minute more, then it is refused.
AC-R4: Given a preset is chosen, then it still saves with no error (TC-08).
AC-R5: Given 2.5 or text in the custom box, then the input is rejected with an error message and the existing setting remains unchanged.
Slice 2: Sign-in lockout

Acceptance criteria:

AC-L1: Given 5 wrong passwords in a row, when the student tries again with any password, then "Too many failed sign-ins. Wait a minute..." shows right away.
AC-L2: Given a locked account, when the correct password is entered within the minute, then sign-in is still refused.
AC-L3: Given the minute has passed, when the correct password is entered, then sign-in works and the failed count resets.
AC-L4: Given 4 wrong passwords and then the correct one, then sign-in works and the failed count resets.
AC-L5: Given wrong passwords for a username that doesn't exist, then failed attempts are handled without revealing whether the username exists.
Conventions
Name each test with its AC-ID. Mark Arrange, Act, Assert.
If this spec doesn't answer a question, ask me. Don't guess.
