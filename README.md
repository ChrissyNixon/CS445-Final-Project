# CS445-Final-Project
CS445-Final-Project
Redhawk Student Scheduler

Course: CS445
Project: Redhawk Student Scheduler
Primary Branch: main

Project Description

The Redhawk Student Scheduler is a Java-based web application designed to help students, professors, club organizers, and administrators manage academic and personal schedules.

The application provides a calendar interface that allows users to create, view, edit, and delete events while detecting scheduling conflicts.

Features
User registration and authentication
Role-based account permissions
Monthly calendar interface
Personal event scheduling
Class scheduling
University event scheduling
Club event scheduling
Recurring events (daily and weekly)
Scheduling conflict detection
Event reminders
Time-zone settings
Calendar backup and restoration
Customer and account management
Application distribution and updates
User Roles
Role	Permissions
Student	Manage personal events
Professor	Schedule classes and assign students
Club Organizer	Schedule club events
Administrator	Manage university events and backups
Maintainer	Manage accounts, permissions, customers, and releases
Technologies
Java 17+
HTML5
CSS3
JavaScript
Java HTTP Server
JSON
HTTP REST API
Project Structure
text
CS445-Final-Project/
├── README.md
├── .gitignore
├── index.html
├── src/
│   └── RedhawkScheduler.java
├── data/
├── backups/
└── docs/
    └── PROJECT-OVERVIEW.md

Installation and Setup

Requirements: Java 17 or newer.

Clone the repository:
bash
git clone https://github.com/YOUR-USERNAME/CS445-Final-Project.git

Enter the project directory:
bash
cd CS445-Final-Project

Compile the Java backend:
bash
javac --add-modules jdk.httpserver -d out src/RedhawkScheduler.java

Run the application:
bash
java --add-modules jdk.httpserver -cp out RedhawkScheduler

Open your browser:
text
http://localhost:8080

Demo Accounts

The application creates demonstration accounts on its first run. Check the server console for the generated passwords.

student1
student2
professor1
organizer1
admin1
maintainer1
Development

The main branch contains the primary project version.

To create a development branch:

bash
git checkout -b development


To commit changes:

bash
git add .
git commit -m "Update Redhawk Student Scheduler"
git push origin development

License

This project was developed for academic purposes as part of CS445.
