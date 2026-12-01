import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;

public class KineticEngine {

    private static final String URL = "jdbc:sqlite:kinetic.db";

    public static void main(String[] args) {
        try {
            // 1. Crea automaticamente il database e le tabelle all'avvio
            initDatabase();

            // 2. Legge la porta dal cloud (Render) o usa 8080 sul tuo PC
            String envPort = System.getenv("PORT");
            int webPort = (envPort != null) ? Integer.parseInt(envPort) : 8080;

            HttpServer webServer = HttpServer.create(new InetSocketAddress(webPort), 0);

            webServer.createContext("/", exchange -> {
                byte[] html = Files.readAllBytes(Paths.get("dashboard.html"));
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
                exchange.sendResponseHeaders(200, html.length);
                exchange.getResponseBody().write(html);
                exchange.close();
            });

            webServer.createContext("/api/sessions", exchange -> {
                String json = getSessionsJson();
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });

            webServer.createContext("/api/telemetry", exchange -> {
                String query = exchange.getRequestURI().getQuery();
                int targetSessionId = -1;
                if (query != null && query.startsWith("session=")) {
                    try {
                        targetSessionId = Integer.parseInt(query.split("=")[1]);
                    } catch (NumberFormatException ignored) {}
                }
                String json = getTelemetryJson(targetSessionId);
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });

            webServer.createContext("/api/upload", exchange -> {
                if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    java.util.Scanner s = new java.util.Scanner(exchange.getRequestBody(), "UTF-8").useDelimiter("\\A");
                    String body = s.hasNext() ? s.next() : "";
                    String resultJson = processCsvUpload(body);
                    byte[] bytes = resultJson.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } else {
                    exchange.sendResponseHeaders(405, -1);
                }
                exchange.close();
            });

            webServer.start();
            System.out.println("[CLOUD] Server attivo sulla porta: " + webPort);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void initDatabase() throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection(URL);
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS robot_sessions (" +
                    "session_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                    "robot_model TEXT NOT NULL," +
                    "task_type TEXT," +
                    "created_at DATETIME DEFAULT CURRENT_TIMESTAMP)");

            stmt.execute("CREATE TABLE IF NOT EXISTS telemetry_frames (" +
                    "frame_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                    "session_id INTEGER," +
                    "timestamp_ms INTEGER NOT NULL," +
                    "joint_1_torque REAL," +
                    "gripper_force REAL," +
                    "collision_detected INTEGER DEFAULT 0)");
        }
    }

    private static String processCsvUpload(String csvContent) {
        int saved = 0, discarded = 0, sessionId = -1;
        try (Connection conn = DriverManager.getConnection(URL)) {
            sessionId = createSession(conn, "Web_Upload_Robot", "ai_training");
            String[] lines = csvContent.split("\\r?\\n");
            for (String line : lines) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("timestamp")) continue;
                String[] parts = line.contains(";") ? line.split(";") : line.split(",");
                if (parts.length >= 3) {
                    try {
                        long ts = Long.parseLong(parts[0].trim());
                        double torque = Double.parseDouble(parts[1].trim());
                        double force = Double.parseDouble(parts[2].trim());
                        if (processAndStoreFrame(conn, sessionId, ts, torque, force)) saved++;
                        else discarded++;
                    } catch (NumberFormatException e) { discarded++; }
                }
            }
        } catch (Exception e) { e.printStackTrace(); }
        return String.format("{\"sessionId\":%d,\"saved\":%d,\"discarded\":%d}", sessionId, saved, discarded);
    }

    private static String getSessionsJson() {
        StringBuilder json = new StringBuilder("[");
        try (Connection conn = DriverManager.getConnection(URL);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT session_id, robot_model FROM robot_sessions ORDER BY session_id DESC")) {
            boolean first = true;
            while (rs.next()) {
                if (!first) json.append(",");
                json.append(String.format("{\"id\":%d,\"model\":\"%s\"}", rs.getInt("session_id"), rs.getString("robot_model")));
                first = false;
            }
        } catch (Exception e) { e.printStackTrace(); }
        json.append("]");
        return json.toString();
    }

    private static String getTelemetryJson(int sessionId) {
        StringBuilder json = new StringBuilder("[");
        String sql = (sessionId > 0)
                ? "SELECT session_id, timestamp_ms, joint_1_torque, gripper_force, collision_detected FROM telemetry_frames WHERE session_id = " + sessionId + " ORDER BY timestamp_ms ASC"
                : "SELECT session_id, timestamp_ms, joint_1_torque, gripper_force, collision_detected FROM telemetry_frames WHERE session_id = (SELECT MAX(session_id) FROM robot_sessions) ORDER BY timestamp_ms ASC";
        try (Connection conn = DriverManager.getConnection(URL);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            boolean first = true;
            while (rs.next()) {
                if (!first) json.append(",");
                json.append(String.format(java.util.Locale.US,
                        "{\"session\":%d,\"time\":%d,\"torque\":%.2f,\"force\":%.2f,\"collision\":%b}",
                        rs.getInt("session_id"), rs.getLong("timestamp_ms"),
                        rs.getDouble("joint_1_torque"), rs.getDouble("gripper_force"),
                        rs.getInt("collision_detected") == 1));
                first = false;
            }
        } catch (Exception e) { e.printStackTrace(); }
        json.append("]");
        return json.toString();
    }

    private static int createSession(Connection conn, String model, String task) throws SQLException {
        String sql = "INSERT INTO robot_sessions (robot_model, task_type) VALUES (?, ?)";
        try (PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, model);
            pstmt.setString(2, task);
            pstmt.executeUpdate();
            try (ResultSet rs = pstmt.getGeneratedKeys()) {
                if (rs.next()) return rs.getInt(1);
            }
        }
        throw new SQLException("Errore sessione");
    }

    private static boolean processAndStoreFrame(Connection conn, int sessionId, long timestamp, double torque, double force) throws SQLException {
        if (Double.isNaN(torque) || Double.isNaN(force) || force < 0 || torque > 500.0) return false;
        int isCollision = (force > 85.0) ? 1 : 0;
        String sql = "INSERT INTO telemetry_frames (session_id, timestamp_ms, joint_1_torque, gripper_force, collision_detected) VALUES (?, ?, ?, ?, ?)";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, sessionId);
            pstmt.setLong(2, timestamp);
            pstmt.setDouble(3, torque);
            pstmt.setDouble(4, force);
            pstmt.setInt(5, isCollision);
            pstmt.executeUpdate();
        }
        return true;
    }
}