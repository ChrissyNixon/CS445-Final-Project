Project Overview
Redhawk Student Scheduler

The Redhawk Student Scheduler is a web-based scheduling application developed for CS445.

Purpose

The purpose of this project is to provide a centralized scheduling system for students, professors, club organizers, and university administrators.

Functional Requirements
Users can register and sign in.
Users can create and manage events according to their roles.
Users can view events through a monthly calendar.
Professors can schedule classes.
Professors and organizers can assign students to events.
The application detects overlapping events.
Users can configure reminders.
Users can configure their time zone.
Administrators can back up and restore calendars.
Maintainers can manage accounts and customer access.
Architecture

The application uses a Java HTTP server for backend processing and an HTML, CSS, and JavaScript frontend.

The frontend communicates with the backend using HTTP requests and JSON responses.

Main Components
index.html: User interface and calendar functionality.
RedhawkScheduler.java: Backend server and application logic.
data/: Application data storage.
backups/: Calendar backup storage.
docs/: Project documentation.
