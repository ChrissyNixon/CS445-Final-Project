/*
 * RedhawkScheduler.java  -  Backend for "The Redhawk Student Scheduler" (CS445)
 *
 * Java's built-in HTTP server + JDBC (SQLite). No frameworks.
 * Everything runs on ONE computer: browser -> http://localhost:8080 -> this program -> data/redhawk.db
 *
 * This file shares its database with Database.java (schema + connections), and stores data in the same
 * layout that AdminService.java / MaintainerService.java expect, so all of them can use one data/redhawk.db.
 *
 * HOW TO RUN (Java 17+, sqlite-jdbc jar downloaded from https://github.com/xerial/sqlite-jdbc/releases):
 *   1. Put index.html, Database.java, RedhawkScheduler.java and the sqlite-jdbc jar in one folder.
 *   2. Compile:  javac -d out Database.java RedhawkScheduler.java
 *   3. Run:      java -cp "out:sqlite-jdbc-3.45.1.0.jar" edu.redhawk.RedhawkScheduler       (Windows: use ; instead of :)
 *   4. Open http://localhost:8080
 * data/redhawk.db and all tables are created automatically on first start.
 *
 * SECTION MAP (each section says which REQ / NFR it serves):
 *   1  Configuration & shared types
 *   2  Server start-up, routing, NFR-1 timing
 *   3  Database start-up and demo accounts (NFR-3, NFR-2, REQ-8, REQ-10)
 *   4  Accounts, passwords, sessions       (NFR-3, REQ-9)
 *   5  Calendar logic: recurrence, time zones, conflicts (REQ-6, REQ-7, REQ-13)
 *   6  Event endpoints: create/edit/list/delete, conflict review (REQ-1..REQ-7)
 *   7  Settings and reminders              (REQ-11, REQ-12, REQ-13)
 *   8  Backup / restore (SQLite backup files) (NFR-2)
 *   9  Maintainer console: accounts, permissions, customers, distribution, updates (REQ-8, REQ-9, REQ-10)
 *  10  Small helpers (JSON, form parsing, audit log)
 */
package edu.redhawk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

public class RedhawkScheduler {

    // =====================================================================
    // SECTION 1: CONFIGURATION & SHARED TYPES
    // =====================================================================
    static final int PORT = 8080;
    static final String DEMO_PASSWORD = env("DEMO_PASSWORD", "Redhawk#2026"); // demo accounts only
    static final int HASH_ITERATIONS = 120_000;                               // NFR-3 (same value AdminService uses)
    static final ConcurrentHashMap<String, String> SESSIONS = new ConcurrentHashMap<>(); // token -> username
    static final SecureRandom RNG = new SecureRandom();
    static final String APP_VERSION = "1.1.0";                       // REQ-10: bump for each release, then use "Push update" in the maintainer console
    static final String CUSTOMER = loadCustomer();                   // REQ-8: which customer this copy was distributed to (customer.properties)
    static final ConcurrentHashMap<String, long[]> FAILS = new ConcurrentHashMap<>(); // NFR-3: failed sign-ins per username {count, lockedUntilMs}
    static final Path BACKUP_DIR = Path.of("data", "backups");

    /** Roles from SRS section 2.3. A user is identified by username (the primary key in Database.java's users table). */
    record User(String name, String role, String tz, int remind) {}
    /** One stored event. 'tz' is the OWNER's time zone: date/time are the owner's wall-clock time, 'start' is that instant in UTC (REQ-13). */
    record Ev(int id, String owner, String kind, String title, long start, int minutes, String tz,
              String rule, LocalDate until, int priority, String attendees) {}
    /** One occurrence of an event (a recurring event expands into many of these). */
    record Occ(Ev ev, long start, long end) {}
    /** Lets a handler choose a non-200 status (used for the REQ-7 conflict review). */
    record Reply(int code, Object body) {}
    static class Http extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int code;
        Http(int code, String msg) { super(msg); this.code = code; }
    }

    /** REQ-8: a distributed copy carries a customer.properties file naming its customer; the original install defaults to SEMO. */
    static String loadCustomer() {
        try {
            for (String l : Files.readAllLines(Path.of("customer.properties")))
                if (l.startsWith("customer=") && !l.substring(9).isBlank()) return l.substring(9).trim();
        } catch (IOException e) { /* no file: this is the original install */ }
        return "SEMO";
    }

    static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isEmpty() ? d : v; }

    // =====================================================================
    // SECTION 2: SERVER START-UP, ROUTING, NFR-1 TIMING
    // =====================================================================
    public static void main(String[] args) throws Exception {
        initDatabase();
        seedDemoAccounts();
        // NFR-2: automatic backup once a day (an admin can also back up on demand, section 8).
        Executors.newSingleThreadScheduledExecutor().scheduleAtFixedRate(() -> {
            try (Connection c = Database.getConnection()) { backup(c, "system"); } catch (Exception e) { System.err.println("Backup failed: " + e); }
        }, 1, 24, TimeUnit.HOURS);
        // Bound to localhost only: this system runs on one computer (NFR-3: nothing else on the network can reach it).
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 0);
        server.createContext("/", RedhawkScheduler::handle);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("Redhawk Student Scheduler running at http://localhost:" + PORT);
    }

    /** Every request passes through here. Serves the page, routes /api/*, turns errors into JSON, and times the call. */
    static void handle(HttpExchange x) throws IOException {
        long t0 = System.nanoTime();
        try {
            String path = x.getRequestURI().getPath(), method = x.getRequestMethod();
            if (method.equals("GET") && (path.equals("/") || path.equals("/index.html"))) { serveHtml(x); return; }
            if (!path.startsWith("/api/")) { send(x, 404, Map.of("error", "Not found")); return; }
            try (Connection c = Database.getConnection()) {
                Map<String, String> p = params(x);
                String route = method + " " + path;
                Object out = switch (route) {
                    case "POST /api/register" -> register(x, c, p);
                    case "POST /api/login" -> login(x, c, p);
                    default -> authed(x, c, p, route);
                };
                if (out instanceof Reply r) send(x, r.code(), r.body()); else send(x, 200, out);
            }
        } catch (Http e) {
            send(x, e.code, Map.of("error", e.getMessage()));
        } catch (NumberFormatException | DateTimeException e) {
            send(x, 400, Map.of("error", "Some of the information entered is not valid. Check it and try again."));
        } catch (Exception e) {
            e.printStackTrace();
            // UC-1 alternative flow: if saving fails, tell the user the event was not saved.
            send(x, 500, Map.of("error", "The server could not finish this request, so nothing was changed."));
        } finally {
            long ms = (System.nanoTime() - t0) / 1_000_000;
            if (ms > 4000) System.err.println("NFR-1 WARNING: " + x.getRequestURI() + " took " + ms + " ms (limit 4000 ms)");
            x.close();
        }
    }

    /** All routes that need a signed-in user. */
    static Object authed(HttpExchange x, Connection c, Map<String, String> p, String route) throws Exception {
        User u = current(x, c);
        if (u == null) throw new Http(401, "Sign in to continue.");
        return switch (route) {
            case "GET /api/me" -> userJson(u);
            case "POST /api/logout" -> logout(x, c, u);
            case "POST /api/settings" -> settings(c, u, p);
            case "GET /api/events" -> listEvents(c, u, p);
            case "POST /api/events" -> saveEvent(c, u, p, null);
            case "GET /api/events/get" -> getEvent(c, u, p);
            case "POST /api/events/update" -> saveEvent(c, u, p, Integer.parseInt(p.getOrDefault("id", "")));
            case "POST /api/events/delete" -> deleteEvent(c, u, p);
            case "GET /api/reminders" -> reminders(c, u);
            case "POST /api/backup" -> { requireRole(u, "ADMIN"); Path f = backup(c, u.name()); yield Map.of("ok", true, "file", f.getFileName().toString()); }
            case "POST /api/restore" -> restore(c, u, p);
            case "GET /api/customers" -> listCustomers(c, u);
            case "POST /api/access" -> access(c, u, p);
            case "POST /api/distribute" -> distribute(c, u, p);
            case "POST /api/update" -> pushUpdate(c, u);
            case "GET /api/users" -> listUsers(c, u);
            case "POST /api/users/create" -> createAccount(c, u, p);
            case "POST /api/users/role" -> setRole(c, u, p);
            case "POST /api/users/active" -> setActive(c, u, p);
            default -> throw new Http(404, "Not found");
        };
    }

    static void serveHtml(HttpExchange x) throws IOException {
        byte[] b = null;
        try (InputStream in = RedhawkScheduler.class.getResourceAsStream("/static/index.html")) {
            if (in != null) b = in.readAllBytes();
        }
        if (b == null) {
            try {
                b = Files.readAllBytes(Path.of("index.html"));
            } catch (NoSuchFileException e) {
                send(x, 404, Map.of("error", "index.html must be in the folder you started the server from."));
                return;
            }
        }
        x.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        x.sendResponseHeaders(200, b.length);
        try (OutputStream o = x.getResponseBody()) { o.write(b); }
    }

    // =====================================================================
    // SECTION 3: DATABASE START-UP AND DEMO ACCOUNTS
    // The tables are created by Database.initialize() (one shared schema, all IF NOT EXISTS, so a restart or an
    // update never wipes data). NFR-3: only password hashes are stored, never passwords. NFR-2: see section 8.
    // REQ-8 / REQ-10: the whole system is these source files + index.html + one SQLite file, so "sending it to
    //   a customer" is copying the files and "updating" is replacing them and restarting.
    // =====================================================================
    static void initDatabase() throws Exception {
        Database.initialize();
        try (Connection c = Database.getConnection(); Statement s = c.createStatement()) {
            // WAL lets readers and the writer work at the same time (the server handles requests on 8 threads). Persistent in the file.
            s.execute("PRAGMA journal_mode = WAL");
            try {   // an older data/redhawk.db (made before the shared schema) would be silently kept by IF NOT EXISTS, so check for it
                s.executeQuery("SELECT username,password_hash,role,customer,active,tz,remind,created_at FROM users LIMIT 1").close();
                s.executeQuery("SELECT owner,title,kind,date,time,minutes,repeat,until,priority,attendees FROM events LIMIT 1").close();
                s.executeQuery("SELECT name,active,version FROM customers LIMIT 1").close();
            } catch (SQLException e) {
                throw new IllegalStateException("data/redhawk.db was made by an older version with a different table layout. "
                        + "Stop the server, rename or delete data/redhawk.db, and start again.", e);
            }
        }
    }

    /** Creates one account per role on first run so every use case can be demonstrated. Self-registration only makes students. */
    static void seedDemoAccounts() throws Exception {
        try (Connection c = Database.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO customers (name, active, version) VALUES (?, 1, ?)")) {
                for (String n : new String[]{"SYSTEM", CUSTOMER}) { ps.setString(1, n); ps.setString(2, APP_VERSION); ps.executeUpdate(); }
            }
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM users")) { rs.next(); if (rs.getInt(1) > 0) return; }
            createUser(c, CUSTOMER, "student1", "STUDENT", DEMO_PASSWORD, "America/Chicago");
            createUser(c, CUSTOMER, "student2", "STUDENT", DEMO_PASSWORD, "America/New_York");
            createUser(c, CUSTOMER, "professor1", "PROFESSOR", DEMO_PASSWORD, "America/Chicago");
            createUser(c, CUSTOMER, "organizer1", "ORGANIZER", DEMO_PASSWORD, "America/Chicago");
            createUser(c, CUSTOMER, "admin1", "ADMIN", DEMO_PASSWORD, "America/Chicago");
            createUser(c, "SYSTEM", "maintainer1", "MAINTAINER", DEMO_PASSWORD, "America/Chicago");
            System.out.println("Demo accounts created: student1, student2, professor1, organizer1, admin1, maintainer1");
            System.out.println("Demo password: " + DEMO_PASSWORD + "  (set DEMO_PASSWORD to change it)");
        }
    }

    // =====================================================================
    // SECTION 4: ACCOUNTS, PASSWORDS, SESSIONS
    // NFR-3: salted PBKDF2 password hashing; session cookie is HttpOnly + SameSite=Strict.
    // REQ-9: every request re-checks that the user's customer is still active, so revoking access takes effect immediately.
    // The stored format is "salt:hash" (Base64, 120,000 rounds) - the same format AdminService writes, so accounts made
    // by either can sign in here. The "iterations:salt:hash" format used by PasswordUtil is also accepted when verifying.
    // =====================================================================
    static byte[] derive(String pw, byte[] salt, int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pw.toCharArray(), salt, iterations, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }

    static String hashPassword(String pw) throws Exception {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);                                         // NFR-3: a fresh random salt per user
        return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(derive(pw, salt, HASH_ITERATIONS));
    }

    static boolean verifyPassword(String pw, String stored) throws Exception {
        if (stored == null) return false;
        String[] part = stored.split(":");
        int iterations = HASH_ITERATIONS, at = 0;
        if (part.length == 3) { iterations = Integer.parseInt(part[0]); at = 1; if (iterations < 100_000 || iterations > 1_000_000) return false; }
        else if (part.length != 2) return false;
        byte[] expected = Base64.getDecoder().decode(part[at + 1]);
        // constant-time comparison of the stored hash and the hash of what was typed
        return MessageDigest.isEqual(expected, derive(pw, Base64.getDecoder().decode(part[at]), iterations));
    }

    static void createUser(Connection c, String customer, String name, String role, String pw, String tz) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM users WHERE username = ? COLLATE NOCASE")) {   // "Bob" and "bob" are the same name
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) throw new Http(400, "That username is already taken."); }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO users (username,password_hash,role,customer,tz) VALUES (?,?,?,?,?)")) {
            ps.setString(1, name); ps.setString(2, hashPassword(pw)); ps.setString(3, role); ps.setString(4, customer); ps.setString(5, tz);
            ps.executeUpdate();
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("UNIQUE")) throw new Http(400, "That username is already taken.");
            throw e;
        }
    }

    /** Student self-registration. Other roles are created by the maintainer/seed only, so nobody can sign up as an admin. */
    static Object register(HttpExchange x, Connection c, Map<String, String> p) throws Exception {
        String name = p.getOrDefault("username", "").trim(), pw = p.getOrDefault("password", "");
        if (!name.matches("[A-Za-z0-9_.-]{3,40}")) throw new Http(400, "Username must be 3 to 40 letters, numbers, dots, dashes or underscores.");
        if (pw.length() < 8) throw new Http(400, "Password must be at least 8 characters.");
        String tz = p.get("tz");
        createUser(c, CUSTOMER, name, "STUDENT", pw, tz != null && ZoneId.getAvailableZoneIds().contains(tz) ? tz : "America/Chicago");
        return login(x, c, p);
    }

    static Object login(HttpExchange x, Connection c, Map<String, String> p) throws Exception {
        String name = p.getOrDefault("username", "").trim(), pw = p.getOrDefault("password", ""), key = name.toLowerCase();
        long[] lock = FAILS.get(key);                               // NFR-3: after 5 wrong passwords a username is locked for 60 seconds
        if (lock != null && lock[1] > System.currentTimeMillis()) throw new Http(429, "Too many failed sign-ins. Wait a minute and try again.");
        try (PreparedStatement ps = c.prepareStatement("SELECT u.username, u.password_hash FROM users u"
                + " JOIN customers k ON k.name = u.customer WHERE u.username = ? COLLATE NOCASE AND k.active = 1 AND u.active = 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && verifyPassword(pw, rs.getString(2))) {
                    String who = rs.getString(1);
                    User u = loadUser(c, who);
                    if (u != null) {
                        byte[] t = new byte[32];
                        RNG.nextBytes(t);
                        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(t);
                        SESSIONS.put(token, who);
                        FAILS.remove(key);
                        x.getResponseHeaders().add("Set-Cookie", "sid=" + token + "; Path=/; HttpOnly; SameSite=Strict");
                        log(c, who, "LOGIN");
                        return userJson(u);
                    }
                }
            }
        }
        long[] fails = FAILS.computeIfAbsent(key, k -> new long[2]);
        if (++fails[0] >= 5) { fails[0] = 0; fails[1] = System.currentTimeMillis() + 60_000; }
        log(c, name, "LOGIN_FAILED");
        throw new Http(401, "Incorrect username or password, or access for this account has been revoked.");
    }

    static Object logout(HttpExchange x, Connection c, User u) throws SQLException {
        String t = token(x);
        if (t != null) SESSIONS.remove(t);
        log(c, u.name(), "LOGOUT");
        x.getResponseHeaders().add("Set-Cookie", "sid=; Path=/; Max-Age=0");
        return Map.of("ok", true);
    }

    static String token(HttpExchange x) {
        String ck = x.getRequestHeaders().getFirst("Cookie");
        if (ck != null) for (String part : ck.split(";\\s*")) if (part.startsWith("sid=")) return part.substring(4);
        return null;
    }

    static User current(HttpExchange x, Connection c) throws SQLException {
        String t = token(x);
        String name = t == null ? null : SESSIONS.get(t);
        return name == null ? null : loadUser(c, name);
    }

    /** Returns null if the user is gone, disabled, or their customer was revoked (REQ-9). Role changes apply on the very next request. */
    static User loadUser(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT u.username,u.role,u.tz,u.remind FROM users u"
                + " JOIN customers k ON k.name = u.customer WHERE u.username = ? AND k.active = 1 AND u.active = 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new User(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4)) : null;
            }
        }
    }

    static Map<String, Object> userJson(User u) {
        return Map.of("username", u.name(), "role", u.role(), "tz", u.tz(), "remind", u.remind());
    }

    static void requireRole(User u, String role) {
        if (!u.role().equals(role)) throw new Http(403, "Your account is not allowed to do that.");
    }

    // =====================================================================
    // SECTION 5: CALENDAR LOGIC
    // REQ-6: recurring events are expanded into occurrences here.
    // REQ-13: events are stored as the owner's local date + time (columns date, time); the owner's time zone turns
    //   that into a UTC instant, and every viewer sees it in their own zone. java.time handles daylight saving.
    // REQ-7: conflict detection compares occurrences against everything a user can see.
    // =====================================================================
    /** Expands an event into occurrences that overlap [from, to). Capped at 400 repeats (about a year of daily events). */
    static List<Occ> expand(Ev e, long from, long to) {
        List<Occ> out = new ArrayList<>();
        ZonedDateTime first = Instant.ofEpochSecond(e.start()).atZone(ZoneId.of(e.tz()));
        boolean once = e.rule().equals("NONE");
        int stepDays = e.rule().equals("DAILY") ? 1 : 7;
        for (int i = 0; i < 400; i++) {
            ZonedDateTime s = once ? first : first.plusDays((long) i * stepDays); // plusDays keeps the same local time across DST
            if (!once && e.until() != null && s.toLocalDate().isAfter(e.until())) break;
            long a = s.toEpochSecond(), b = a + e.minutes() * 60L;
            if (a >= to) break;
            if (b > from) out.add(new Occ(e, a, b));
            if (once) break;
        }
        return out;
    }

    /** Every event a user can see: their own, all university events (REQ-5), and class/club events they were added to (REQ-3). */
    static List<Ev> loadVisible(Connection c, String username) throws SQLException {
        List<Ev> list = new ArrayList<>();
        // attendees is a comma-separated list of usernames; instr() on ",list," matches whole names only
        try (PreparedStatement ps = c.prepareStatement("SELECT e.id,e.owner,e.kind,e.title,e.date,e.time,e.minutes,e.repeat,e.until,e.priority,e.attendees,u.tz"
                + " FROM events e JOIN users u ON u.username = e.owner"
                + " WHERE e.owner = ? OR e.kind = 'UNIVERSITY' OR instr(',' || e.attendees || ',', ',' || ? || ',') > 0")) {
            ps.setString(1, username); ps.setString(2, username);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        String tz = rs.getString(12), until = rs.getString(9), att = rs.getString(11);
                        long start = LocalDateTime.of(LocalDate.parse(rs.getString(5)), LocalTime.parse(rs.getString(6)))
                                .atZone(ZoneId.of(tz)).toEpochSecond();
                        list.add(new Ev(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), start, rs.getInt(7), tz,
                                rs.getString(8), until == null || until.isBlank() ? null : LocalDate.parse(until), rs.getInt(10), att == null ? "" : att));
                    } catch (DateTimeException bad) { System.err.println("Skipping event " + rs.getInt(1) + " with an unreadable date/time/zone."); }
                }
            }
        }
        return list;
    }

    static List<Occ> occurrences(Connection c, String username, long from, long to) throws SQLException {
        List<Occ> all = new ArrayList<>();
        for (Ev e : loadVisible(c, username)) all.addAll(expand(e, from, to));
        all.sort(Comparator.comparingLong(Occ::start));
        return all;
    }

    /** REQ-7: finds existing occurrences that overlap the new ones, for each affected student. Returns at most 6.
     *  skipId is the event being edited (so it does not conflict with itself). */
    static List<Map<String, Object>> findConflicts(Connection c, Collection<String> people, List<Occ> mine, ZoneId z, int skipId) throws SQLException {
        List<Map<String, Object>> found = new ArrayList<>();
        long lo = mine.get(0).start(), hi = mine.get(mine.size() - 1).end();
        DateTimeFormatter f = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a");
        for (String person : people)
            for (Ev e : loadVisible(c, person)) {
                if (e.id() == skipId) continue;
                for (Occ o : expand(e, lo, hi))
                    for (Occ n : mine)
                        if (o.start() < n.end() && n.start() < o.end() && found.size() < 6) {
                            found.add(Map.of("student", person, "title", e.title(), "kind", e.kind(), "priority", e.priority(),
                                    "when", Instant.ofEpochSecond(o.start()).atZone(z).format(f)));
                            break;
                        }
            }
        return found;
    }

    // =====================================================================
    // SECTION 6: EVENT ENDPOINTS
    // =====================================================================
    /**
     * UC-1 (Create Personal Event) for students, generalized by role. editId != null means "edit this existing event"
     * (UC-5 manage recurring events, UC-13 university calendar, UC-19 club events; the whole series is changed).
     *   STUDENT   -> personal event (REQ-1)
     *   PROFESSOR -> a class for chosen students (REQ-3, UC-2) or their own personal event; recurrence and priority (REQ-4, UC-11, UC-12)
     *   ADMIN     -> university event for everyone (REQ-5)
     *   ORGANIZER -> low-priority club event for chosen students (UC-17)
     * Priority order (highest wins): university 3, professor events 2 (or 1), student personal 1, club 0.
     */
    static Object saveEvent(Connection c, User u, Map<String, String> p, Integer editId) throws Exception {
        String kind; int prio;
        switch (u.role()) {
            case "STUDENT" -> { kind = "PERSONAL"; prio = 1; }
            case "PROFESSOR" -> { kind = p.getOrDefault("type", "CLASS").equals("PERSONAL") ? "PERSONAL" : "CLASS";
                                  prio = p.getOrDefault("priority", "2").equals("1") ? 1 : 2; }          // REQ-4
            case "ORGANIZER" -> { kind = "CLUB"; prio = 0; }
            case "ADMIN" -> { kind = "UNIVERSITY"; prio = 3; }
            default -> throw new Http(403, "This account cannot create events.");
        }
        if (editId != null)                                                      // only the owner may edit their event
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM events WHERE id = ? AND owner = ?")) {
                ps.setInt(1, editId); ps.setString(2, u.name());
                try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new Http(404, "That event is not yours to edit, or it no longer exists."); }
            }
        // --- UC-1 alternative flow: validate required information and return a clear error ---
        String bad = "Enter a name, date, and time. Try again.";
        String title = p.getOrDefault("title", "").trim();
        if (title.isEmpty() || title.length() > 100) throw new Http(400, bad);
        LocalDate date; LocalTime time;
        try { date = LocalDate.parse(p.getOrDefault("date", "")); time = LocalTime.parse(p.getOrDefault("time", "")); }
        catch (DateTimeException e) { throw new Http(400, bad); }
        int minutes = Integer.parseInt(p.getOrDefault("minutes", "60"));
        if (minutes < 1 || minutes > 1440) throw new Http(400, "Length must be between 1 and 1440 minutes.");
        String rule = p.getOrDefault("repeat", "NONE");
        if (!List.of("NONE", "DAILY", "WEEKLY").contains(rule)) throw new Http(400, "Choose how often the event repeats.");
        LocalDate until = null;                                                   // REQ-6
        if (!rule.equals("NONE")) {
            until = p.getOrDefault("until", "").isBlank() ? date.plusWeeks(16) : LocalDate.parse(p.get("until"));
            if (until.isBefore(date) || until.isAfter(date.plusDays(399)))
                throw new Http(400, "Repeat until must be on or after the start date and within about a year.");
        }
        ZoneId z = ZoneId.of(u.tz());                                             // REQ-13: input is in the user's zone
        long start = LocalDateTime.of(date, time).atZone(z).toEpochSecond();

        // --- who gets the event (REQ-3): the owner, plus named students for class/club events ---
        Set<String> people = new LinkedHashSet<>();
        people.add(u.name());
        List<String> audience = new ArrayList<>();
        if (kind.equals("CLASS") || kind.equals("CLUB")) {
            for (String name : p.getOrDefault("attendees", "").split("[,\\s]+")) {
                if (name.isBlank()) continue;
                try (PreparedStatement ps = c.prepareStatement("SELECT username FROM users WHERE username = ? COLLATE NOCASE AND role = 'STUDENT'")) {
                    ps.setString(1, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new Http(400, "No student named \"" + name + "\".");
                        if (!audience.contains(rs.getString(1))) { audience.add(rs.getString(1)); people.add(rs.getString(1)); }
                    }
                }
            }
            if (audience.isEmpty()) throw new Http(400, "Add at least one student username.");
        }

        // --- REQ-7: warn about overlaps and let the user review before saving (UC-2 alternative flow, UC-6). ---
        // University events are the highest priority and are never blocked by this check.
        if (!kind.equals("UNIVERSITY") && !p.containsKey("force")) {
            Ev draft = new Ev(0, u.name(), kind, title, start, minutes, u.tz(), rule, until, prio, "");
            List<Map<String, Object>> clashes = findConflicts(c, people, expand(draft, 0, Long.MAX_VALUE), z, editId == null ? 0 : editId);
            if (!clashes.isEmpty()) return new Reply(409, Map.of("error", "This event overlaps with something already scheduled.", "conflicts", clashes));
        }

        // --- save: one statement, so it is saved completely or not at all ---
        String attendees = String.join(",", audience), untilText = until == null ? "" : until.toString();
        if (editId == null) {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO events (owner,title,kind,date,time,minutes,repeat,until,priority,attendees)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, u.name()); ps.setString(2, title); ps.setString(3, kind); ps.setString(4, date.toString()); ps.setString(5, time.toString());
                ps.setInt(6, minutes); ps.setString(7, rule); ps.setString(8, untilText); ps.setInt(9, prio); ps.setString(10, attendees);
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = c.prepareStatement("UPDATE events SET title=?,kind=?,date=?,time=?,minutes=?,repeat=?,until=?,priority=?,attendees=?"
                    + " WHERE id=? AND owner=?")) {
                ps.setString(1, title); ps.setString(2, kind); ps.setString(3, date.toString()); ps.setString(4, time.toString()); ps.setInt(5, minutes);
                ps.setString(6, rule); ps.setString(7, untilText); ps.setInt(8, prio); ps.setString(9, attendees); ps.setInt(10, editId); ps.setString(11, u.name());
                ps.executeUpdate();
            }
        }
        return Map.of("ok", true);
    }

    /**
     * Calendar screen data (UC-4): every occurrence between two dates ('to' is exclusive) - the visible month grid, including the
     * grey days from neighbouring months. Times are in the user's own zone (REQ-13). Overlapping occurrences are flagged and listed
     * so the user can review them (UC-6, REQ-7).
     */
    static Object listEvents(Connection c, User u, Map<String, String> p) throws SQLException {
        ZoneId z = ZoneId.of(u.tz());
        LocalDate from = LocalDate.parse(p.getOrDefault("from", "")), to = LocalDate.parse(p.getOrDefault("to", ""));
        if (!to.isAfter(from) || java.time.temporal.ChronoUnit.DAYS.between(from, to) > 62) throw new Http(400, "Choose a date range of 1 to 62 days.");
        List<Occ> occ = occurrences(c, u.name(), from.atStartOfDay(z).toEpochSecond(), to.atStartOfDay(z).toEpochSecond());
        boolean[] clash = new boolean[occ.size()];
        List<Map<String, Object>> pairs = new ArrayList<>();
        DateTimeFormatter f = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a");
        for (int i = 0; i < occ.size(); i++)
            for (int j = i + 1; j < occ.size() && occ.get(j).start() < occ.get(i).end(); j++) {   // the list is sorted by start time
                Occ a = occ.get(i), b = occ.get(j);
                if (a.ev().id() == b.ev().id()) continue;
                clash[i] = clash[j] = true;
                if (pairs.size() < 50)
                    pairs.add(Map.of("a", a.ev().title(), "aPriority", a.ev().priority(), "b", b.ev().title(), "bPriority", b.ev().priority(),
                            "when", Instant.ofEpochSecond(b.start()).atZone(z).format(f)));
            }
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < occ.size(); i++) items.add(occJson(occ.get(i), u, z, clash[i]));
        return Map.of("events", items, "conflicts", pairs);
    }

    static Map<String, Object> occJson(Occ o, User u, ZoneId z, boolean clash) {
        ZonedDateTime s = Instant.ofEpochSecond(o.start()).atZone(z), e = Instant.ofEpochSecond(o.end()).atZone(z);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.ev().id()); m.put("title", o.ev().title()); m.put("kind", o.ev().kind()); m.put("priority", o.ev().priority());
        m.put("date", s.toLocalDate().toString()); m.put("time", s.toLocalTime().toString()); m.put("end", e.toLocalTime().toString());
        m.put("mine", o.ev().owner().equals(u.name())); m.put("repeat", o.ev().rule()); m.put("start", o.start()); m.put("clash", clash);
        return m;
    }

    /** UC-5 / UC-13 / UC-19: loads one event's full definition (series start, repeat rule, students) so its owner can edit it. */
    static Object getEvent(Connection c, User u, Map<String, String> p) throws SQLException {
        int id = Integer.parseInt(p.getOrDefault("id", ""));
        for (Ev e : loadVisible(c, u.name())) {
            if (e.id() != id) continue;
            if (!e.owner().equals(u.name())) throw new Http(403, "Only the person who created an event can edit it.");
            ZonedDateTime s = Instant.ofEpochSecond(e.start()).atZone(ZoneId.of(u.tz()));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("kind", e.kind()); m.put("title", e.title()); m.put("date", s.toLocalDate().toString());
            m.put("time", s.toLocalTime().toString()); m.put("minutes", e.minutes()); m.put("repeat", e.rule());
            m.put("until", e.until() == null ? "" : e.until().toString()); m.put("priority", e.priority());
            m.put("attendees", e.attendees().replace(",", ", "));
            return m;
        }
        throw new Http(404, "That event no longer exists.");
    }

    /** REQ-2 (students delete personal events), REQ-3 (professors delete classes), UC-13/UC-18: only the owner may delete. Removes every repeat. */
    static Object deleteEvent(Connection c, User u, Map<String, String> p) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM events WHERE id = ? AND owner = ?")) {
            ps.setInt(1, Integer.parseInt(p.getOrDefault("id", ""))); ps.setString(2, u.name());
            if (ps.executeUpdate() == 0) throw new Http(404, "That event is not yours to delete, or it no longer exists.");
        }
        return Map.of("ok", true);
    }

    // =====================================================================
    // SECTION 7: SETTINGS AND REMINDERS
    // REQ-12: the student chooses how far ahead reminders arrive.  REQ-13: the student chooses a time zone.
    // REQ-11: the page asks /api/reminders every 30 seconds and shows what is coming up.
    // =====================================================================
    static Object settings(Connection c, User u, Map<String, String> p) throws SQLException {
        String tz = p.getOrDefault("tz", "");
        if (!ZoneId.getAvailableZoneIds().contains(tz)) throw new Http(400, "Choose a valid time zone.");
        int remind;
        try {
            remind = ReminderService.validate(p.get("remind"));
        } catch (IllegalArgumentException e) {
            throw new Http(400, e.getMessage());
        }
        c.setAutoCommit(false);
        try {
            if (!tz.equals(u.tz())) shiftOwnEvents(c, u.name(), ZoneId.of(u.tz()), ZoneId.of(tz));
            try (PreparedStatement ps = c.prepareStatement("UPDATE users SET tz = ?, remind = ? WHERE username = ?")) {
                ps.setString(1, tz); ps.setInt(2, remind); ps.setString(3, u.name()); ps.executeUpdate();
            }
            c.commit();
        } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        return Map.of("ok", true);
    }

    /** Events store the owner's wall-clock time, so changing the owner's zone rewrites date/time to keep every event at the same moment in time. */
    static void shiftOwnEvents(Connection c, String owner, ZoneId from, ZoneId to) throws SQLException {
        List<String[]> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id,date,time FROM events WHERE owner = ?")) {
            ps.setString(1, owner);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) rows.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}); }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE events SET date = ?, time = ? WHERE id = ?")) {
            for (String[] r : rows) {
                try {
                    LocalDateTime moved = LocalDateTime.of(LocalDate.parse(r[1]), LocalTime.parse(r[2])).atZone(from).withZoneSameInstant(to).toLocalDateTime();
                    ps.setString(1, moved.toLocalDate().toString()); ps.setString(2, moved.toLocalTime().toString()); ps.setInt(3, Integer.parseInt(r[0]));
                    ps.executeUpdate();
                } catch (DateTimeException skip) { /* leave an unreadable row alone */ }
            }
        }
    }

    static Object reminders(Connection c, User u) throws SQLException {
        long now = Instant.now().getEpochSecond();
        ZoneId z = ZoneId.of(u.tz());
        List<Map<String, Object>> items = new ArrayList<>();
        if (u.remind() > 0)
            for (Occ o : occurrences(c, u.name(), now, now + u.remind() * 60L))
                if (o.start() >= now) items.add(occJson(o, u, z, false));
        return Map.of("items", items);
    }

    // =====================================================================
    // SECTION 8: BACKUP / RESTORE
    // NFR-2: the system keeps backups of the calendar data, and an authorized administrator can restore a student's
    //        personal calendar if their profile is lost or compromised.
    // A backup is a complete standalone SQLite file in data/backups/ (VACUUM INTO) plus a row in the backups table.
    // Note: on one computer the backups sit beside the database. In a real deployment they would go to a separate node (ADR 1).
    // =====================================================================
    static Path backup(Connection c, String actor) throws Exception {
        Files.createDirectories(BACKUP_DIR);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        Path file = BACKUP_DIR.resolve("redhawk-backup-" + stamp + ".db").toAbsolutePath().normalize();
        try (Statement s = c.createStatement()) {
            s.execute("VACUUM INTO '" + file.toString().replace("'", "''") + "'");   // consistent snapshot, safe while the server is running
        }
        if (!Files.exists(file) || Files.size(file) == 0) throw new SQLException("Backup file could not be created.");
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO backups (filename, backup_type, created_by, status) VALUES (?, 'FULL', ?, 'SUCCESS')")) {
            ps.setString(1, file.toString()); ps.setString(2, actor); ps.executeUpdate();
        }
        audit(c, actor, "CREATE_BACKUP", file.getFileName().toString(), "Full database backup created.");
        pruneBackups(c);
        return file;
    }

    /** Keeps 30 days of backups (always keeping the newest one). */
    static void pruneBackups(Connection c) throws Exception {
        List<Object[]> old = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT id, filename FROM backups WHERE created_at < datetime('now','-30 days')"
                + " AND id <> COALESCE((SELECT MAX(id) FROM backups WHERE status = 'SUCCESS'), -1)")) {
            while (rs.next()) old.add(new Object[]{rs.getInt(1), rs.getString(2)});
        }
        Path allowed = BACKUP_DIR.toAbsolutePath().normalize();
        for (Object[] o : old) {
            Path f = Path.of((String) o[1]).toAbsolutePath().normalize();
            if (f.startsWith(allowed)) Files.deleteIfExists(f);
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM backups WHERE id = ?")) { ps.setInt(1, (Integer) o[0]); ps.executeUpdate(); }
        }
    }

    /** Puts one student's personal events back to how they were in the newest backup. */
    static Object restore(Connection c, User u, Map<String, String> p) throws Exception {
        requireRole(u, "ADMIN");
        String student;
        try (PreparedStatement ps = c.prepareStatement("SELECT username FROM users WHERE username = ? COLLATE NOCASE AND role = 'STUDENT'")) {
            ps.setString(1, p.getOrDefault("username", "").trim());
            try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new Http(404, "No student with that username."); student = rs.getString(1); }
        }
        Path file;
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT filename FROM backups WHERE backup_type = 'FULL' AND status = 'SUCCESS' ORDER BY id DESC LIMIT 1")) {
            if (!rs.next()) throw new Http(404, "There is no backup yet. Run a backup first.");
            file = Path.of(rs.getString(1)).toAbsolutePath().normalize();
        }
        if (!file.startsWith(BACKUP_DIR.toAbsolutePath().normalize()) || !Files.isRegularFile(file))
            throw new Http(404, "The newest backup file is missing from data/backups.");
        int restored = 0;
        // SQLite cannot DETACH a database while a transaction that used it is open, so attach first and detach after the commit.
        try (PreparedStatement ps = c.prepareStatement("ATTACH DATABASE ? AS backup_db")) { ps.setString(1, file.toString()); ps.execute(); }
        try {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM events WHERE owner = ? AND kind = 'PERSONAL'")) { ps.setString(1, student); ps.executeUpdate(); }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO events (owner,title,kind,date,time,minutes,repeat,until,priority,attendees)"
                        + " SELECT owner,title,kind,date,time,minutes,repeat,until,priority,attendees FROM backup_db.events WHERE owner = ? AND kind = 'PERSONAL'")) {
                    ps.setString(1, student); restored = ps.executeUpdate();
                }
                audit(c, u.name(), "RESTORE_STUDENT_EVENTS", student, "Restored " + restored + " personal events from " + file.getFileName());
                c.commit();
            } catch (Exception e) { c.rollback(); throw e; }
            finally { c.setAutoCommit(true); }
        } finally {
            try (Statement s = c.createStatement()) { s.execute("DETACH DATABASE backup_db"); }
        }
        return Map.of("ok", true, "restored", restored);
    }

    // =====================================================================
    // SECTION 9: MAINTAINER CONSOLE (everything here is MAINTAINER-only)
    // The maintainer (SRS 2.3) sets up and maintains the calendar:
    //   Accounts & permissions: create accounts with a role, change a role, enable/disable one account.
    //       A role IS the permission set: STUDENT, PROFESSOR (UC-2 "has permission to schedule classes"), ORGANIZER, ADMIN.
    //       Role changes take effect on the user's very next request, because loadUser reads the role from the database every time.
    //   REQ-8  distribute  -> register a customer and build its install folder under ./distributions/<customer>/
    //   REQ-10 push update -> copy the current release (APP_VERSION) into every active customer's folder
    //   REQ-9  revoke      -> switch a customer's access off or on
    // Every change is written to audit_log; distributions and updates are also recorded in their history tables.
    // =====================================================================
    static final List<String> GRANTABLE_ROLES = List.of("STUDENT", "PROFESSOR", "ORGANIZER", "ADMIN");

    static Object listCustomers(Connection c, User u) throws SQLException {
        requireRole(u, "MAINTAINER");
        List<Map<String, Object>> list = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT k.name, k.active, COALESCE(k.version,''),"
                + " (SELECT COUNT(*) FROM users WHERE customer = k.name) FROM customers k ORDER BY k.name")) {
            while (rs.next()) list.add(Map.of("name", rs.getString(1), "active", rs.getInt(2) == 1, "version", rs.getString(3), "users", rs.getInt(4)));
        }
        return Map.of("customers", list, "appVersion", APP_VERSION);
    }

    static Object listUsers(Connection c, User u) throws SQLException {
        requireRole(u, "MAINTAINER");
        List<Map<String, Object>> list = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT username, role, customer, active FROM users ORDER BY customer, username")) {
            while (rs.next()) list.add(Map.of("username", rs.getString(1), "role", rs.getString(2), "customer", rs.getString(3), "active", rs.getInt(4) == 1));
        }
        return Map.of("users", list);
    }

    /** Creates an account with a chosen role. The password is salted and hashed like any other (NFR-3). */
    static Object createAccount(Connection c, User u, Map<String, String> p) throws Exception {
        requireRole(u, "MAINTAINER");
        String name = p.getOrDefault("username", "").trim(), pw = p.getOrDefault("password", ""), role = p.getOrDefault("role", "");
        String customer = p.getOrDefault("customer", "").isBlank() ? CUSTOMER : p.get("customer").trim();
        if (!name.matches("[A-Za-z0-9_.-]{3,40}")) throw new Http(400, "Username must be 3 to 40 letters, numbers, dots, dashes or underscores.");
        if (pw.length() < 8) throw new Http(400, "Password must be at least 8 characters.");
        if (!GRANTABLE_ROLES.contains(role)) throw new Http(400, "Choose a role: student, professor, club organizer or administrator.");
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM customers WHERE name = ?")) {
            ps.setString(1, customer);
            try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new Http(404, "No customer named \"" + customer + "\"."); }
        }
        createUser(c, customer, name, role, pw, "America/Chicago");
        audit(c, u.name(), "CREATE_ACCOUNT", name, "Created " + role + " account for " + customer);
        return Map.of("ok", true);
    }

    /** Finds an account the maintainer may change (maintainer accounts are protected). Returns the stored username. */
    static String targetUser(Connection c, String username) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT username, role FROM users WHERE username = ? COLLATE NOCASE")) {
            ps.setString(1, username.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new Http(404, "No account named \"" + username + "\".");
                if (rs.getString(2).equals("MAINTAINER")) throw new Http(400, "Maintainer accounts cannot be changed here.");
                return rs.getString(1);
            }
        }
    }

    /** Gives an account a new role (its permissions). */
    static Object setRole(Connection c, User u, Map<String, String> p) throws SQLException {
        requireRole(u, "MAINTAINER");
        String role = p.getOrDefault("role", "");
        if (!GRANTABLE_ROLES.contains(role)) throw new Http(400, "Choose a role: student, professor, club organizer or administrator.");
        String name = targetUser(c, p.getOrDefault("username", ""));
        try (PreparedStatement ps = c.prepareStatement("UPDATE users SET role = ? WHERE username = ?")) { ps.setString(1, role); ps.setString(2, name); ps.executeUpdate(); }
        audit(c, u.name(), "CHANGE_ROLE", name, "Role set to " + role);
        return Map.of("ok", true);
    }

    /** Enables or disables one account. A disabled account is refused at sign-in and on its next request. */
    static Object setActive(Connection c, User u, Map<String, String> p) throws SQLException {
        requireRole(u, "MAINTAINER");
        String name = targetUser(c, p.getOrDefault("username", ""));
        boolean on = p.getOrDefault("active", "true").equals("true");
        try (PreparedStatement ps = c.prepareStatement("UPDATE users SET active = ? WHERE username = ?")) { ps.setInt(1, on ? 1 : 0); ps.setString(2, name); ps.executeUpdate(); }
        audit(c, u.name(), "SET_USER_ACTIVE", name, on ? "Account enabled" : "Account disabled");
        return Map.of("ok", true);
    }

    /** REQ-9: revoke or restore a whole customer's access. */
    static Object access(Connection c, User u, Map<String, String> p) throws SQLException {
        requireRole(u, "MAINTAINER");
        String customer = p.getOrDefault("customer", "").trim();
        if (customer.equalsIgnoreCase("SYSTEM")) throw new Http(400, "The SYSTEM customer cannot be revoked.");
        boolean on = p.getOrDefault("active", "true").equals("true");
        try (PreparedStatement ps = c.prepareStatement("UPDATE customers SET active = ? WHERE name = ?")) {
            ps.setInt(1, on ? 1 : 0); ps.setString(2, customer);
            if (ps.executeUpdate() == 0) throw new Http(404, "No customer named \"" + customer + "\".");
        }
        audit(c, u.name(), "SET_CUSTOMER_ACCESS", customer, on ? "Access restored" : "Access revoked");
        return Map.of("ok", true);
    }

    /** REQ-8: sends the program to a customer. On one computer "sending" means building ./distributions/<customer>/ with the program files. */
    static Object distribute(Connection c, User u, Map<String, String> p) throws Exception {
        requireRole(u, "MAINTAINER");
        String name = p.getOrDefault("customer", "").trim();
        if (!name.matches("[A-Za-z0-9_-]{2,40}") || name.equalsIgnoreCase("SYSTEM")) throw new Http(400, "Customer names use 2 to 40 letters, numbers, dashes or underscores.");
        try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO customers (name, active, version) VALUES (?, 1, '')")) { ps.setString(1, name); ps.executeUpdate(); }
        writeDistribution(c, u.name(), name);
        audit(c, u.name(), "DISTRIBUTE", name, "Program built in distributions/" + name + " (release " + APP_VERSION + ")");
        return Map.of("ok", true, "folder", "distributions/" + name, "version", APP_VERSION);
    }

    /** REQ-10: rolls the current release out to every active customer. */
    static Object pushUpdate(Connection c, User u) throws Exception {
        requireRole(u, "MAINTAINER");
        List<String> names = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT name FROM customers WHERE active = 1 AND name <> 'SYSTEM'")) {
            while (rs.next()) if (rs.getString(1).matches("[A-Za-z0-9_-]{2,40}")) names.add(rs.getString(1));
        }
        for (String name : names) writeDistribution(c, u.name(), name);
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO updates (version, description, created_by) VALUES (?, ?, ?)")) {
            ps.setString(1, APP_VERSION); ps.setString(2, "Release sent to " + names.size() + " customer(s)"); ps.setString(3, u.name()); ps.executeUpdate();
        }
        audit(c, u.name(), "PUSH_UPDATE", APP_VERSION, "Sent to " + names.size() + " customer(s)");
        return Map.of("ok", true, "updated", names.size(), "version", APP_VERSION);
    }

    static final List<String> PROGRAM_FILES = List.of("RedhawkScheduler.java", "Database.java", "AdminService.java", "MaintainerService.java", "PasswordUtil.java", "index.html");
    static final List<String> REQUIRED_FILES = List.of("RedhawkScheduler.java", "Database.java", "index.html");

    static void writeDistribution(Connection c, String actor, String customer) throws Exception {
        for (String f : REQUIRED_FILES)
            if (!Files.exists(Path.of(f))) throw new Http(500, "Start the server from the folder that contains " + f + ".");
        Path dir = Path.of("distributions", customer);
        Files.createDirectories(dir);
        for (String f : PROGRAM_FILES)
            if (Files.exists(Path.of(f))) Files.copy(Path.of(f), dir.resolve(f), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(dir.resolve("customer.properties"), "customer=" + customer + "\nversion=" + APP_VERSION + "\n");
        try (PreparedStatement ps = c.prepareStatement("UPDATE customers SET version = ? WHERE name = ?")) { ps.setString(1, APP_VERSION); ps.setString(2, customer); ps.executeUpdate(); }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO distributions (customer, version, folder, created_by) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, customer); ps.setString(2, APP_VERSION); ps.setString(3, dir.toString()); ps.setString(4, actor); ps.executeUpdate();
        }
    }

    // =====================================================================
    // SECTION 10: SMALL HELPERS (audit log, JSON output, form parsing)
    // =====================================================================
    static void audit(Connection c, String actor, String action, String target, String details) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO audit_log (actor, action, target, details) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, actor); ps.setString(2, action); ps.setString(3, target); ps.setString(4, details); ps.executeUpdate();
        }
    }

    /** Sign-in history (sessions_log). */
    static void log(Connection c, String username, String action) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO sessions_log (username, action) VALUES (?, ?)")) {
            ps.setString(1, username.length() > 40 ? username.substring(0, 40) : username); ps.setString(2, action); ps.executeUpdate();
        }
    }

    static void send(HttpExchange x, int code, Object body) throws IOException {
        byte[] b = json(body).getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.sendResponseHeaders(code, b.length);
        try (OutputStream o = x.getResponseBody()) { o.write(b); }
    }

    /** Reads form-encoded values from the query string and the request body. */
    static Map<String, String> params(HttpExchange x) throws IOException {
        Map<String, String> m = new HashMap<>();
        String q = x.getRequestURI().getRawQuery(), body = new String(x.getRequestBody().readNBytes(65536), StandardCharsets.UTF_8);
        for (String src : new String[]{q == null ? "" : q, body})
            for (String kv : src.split("&")) {
                if (kv.isEmpty()) continue;
                int i = kv.indexOf('=');
                m.put(URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), StandardCharsets.UTF_8), i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
            }
        return m;
    }

    /** Minimal JSON writer for Map / List / String / Number / Boolean. */
    static String json(Object o) {
        if (o == null) return "null";
        if (o instanceof Number || o instanceof Boolean) return o.toString();
        if (o instanceof Map<?, ?> m) {
            StringJoiner j = new StringJoiner(",", "{", "}");
            for (Map.Entry<?, ?> e : m.entrySet()) j.add(json(String.valueOf(e.getKey())) + ":" + json(e.getValue()));
            return j.toString();
        }
        if (o instanceof Collection<?> l) {
            StringJoiner j = new StringJoiner(",", "[", "]");
            for (Object v : l) j.add(json(v));
            return j.toString();
        }
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : o.toString().toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(ch < 0x20 ? String.format("\\u%04x", (int) ch) : String.valueOf(ch));
            }
        }
        return sb.append('"').toString();
    }
}
