# Redhawk Student Scheduler

The Redhawk Student Scheduler is a Java web application for managing personal,
class, university, and club events. It includes a calendar UI, role-based access,
recurring-event conflict checks, reminders, time-zone settings, backups, and
account/customer management.

## Roles

| Role | Main capabilities |
| --- | --- |
| Student | Manage personal events and calendar settings |
| Professor | Schedule classes and assign students |
| Club Organizer | Schedule club events |
| Administrator | Manage university events and backups |
| Maintainer | Manage accounts, permissions, customers, and releases |

## Requirements

- Java 21 or newer
- Maven

## Run locally

From the project root:

```powershell
mvn test
mvn exec:java
```

Open [http://localhost:8080](http://localhost:8080) in a browser. The server
listens on the local computer only. On first startup, it initializes the SQLite
database at `data/redhawk.db` and prints the demo account names and passwords
to the server console.

To build the project:

```powershell
mvn package
```

The frontend served by the application is
`src/main/resources/static/index.html`.

## Tests and performance

Run the JUnit 5 test suite with `mvn test`. The recorded eight-client concurrent
load test, including sign-in and calendar requests, is documented in
[docs/testing/load-test-results.md](docs/testing/load-test-results.md).

## Project layout

```text
src/
  main/
    java/edu/redhawk/       Java server, services, and database code
    resources/static/       Browser frontend
  test/java/edu/redhawk/    JUnit tests
docs/
  testing/                  Test and load-test documentation
data/                       Local SQLite database (generated)
```

Do not commit local database files or generated Maven output under `target/`.
