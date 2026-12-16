package com.popeye.queue.contract;

import java.io.BufferedInputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Disposable real servers. Never connect to the developer's 3306/6379, never flush a shared Redis. */
final class QueueTestInfrastructure implements AutoCloseable {
    final String suffix = UUID.randomUUID().toString().substring(0, 8);
    final String mysql = "popeye-queue-test-mysql-" + suffix;
    final String redis = "popeye-queue-test-redis-" + suffix;
    final int corePort = freePort();
    final int queuePort = freePort();
    int mysqlPort;
    int redisPort;
    private boolean closed;

    static QueueTestInfrastructure start() {
        var infrastructure = new QueueTestInfrastructure();
        Runtime.getRuntime().addShutdownHook(new Thread(infrastructure::close));
        try {
            docker("info", "--format", "{{.ServerVersion}}");
            // Choose each port once and publish it explicitly so Docker keeps it across restarts.
            infrastructure.mysqlPort = freePort();
            docker("run", "-d", "--name", infrastructure.mysql, "-p", "127.0.0.1:" + infrastructure.mysqlPort + ":3306",
                    "-e", "MYSQL_ROOT_PASSWORD=queue-test-only", "-e", "MYSQL_ROOT_HOST=%", "-e", "MYSQL_DATABASE=queue_contract",
                    "mysql:8.4");
            infrastructure.redisPort = freePort();
            docker("run", "-d", "--name", infrastructure.redis, "-p", "127.0.0.1:" + infrastructure.redisPort + ":6379", "redis:7.4",
                    "redis-server", "--save", "", "--appendonly", "no");
            infrastructure.awaitReady();
            return infrastructure;
        } catch (Exception exception) {
            infrastructure.close();
            throw new IllegalStateException("Real Redis/MySQL fixtures could not start. This is an infrastructure error, not TDD Red.", exception);
        }
    }
    String jdbcUrl() {
        return "jdbc:mysql://127.0.0.1:" + mysqlPort
                + "/queue_contract?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";
    }
    Connection connection() throws Exception { return DriverManager.getConnection(jdbcUrl(), "root", "queue-test-only"); }
    Object redis(String... arguments) throws Exception {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", redisPort), 1000); socket.setSoTimeout(2000);
            var bytes = new java.io.ByteArrayOutputStream();
            bytes.write(("*" + arguments.length + "\r\n").getBytes(StandardCharsets.UTF_8));
            for (String argument : arguments) {
                byte[] value = argument.getBytes(StandardCharsets.UTF_8);
                bytes.write(("$" + value.length + "\r\n").getBytes(StandardCharsets.UTF_8));
                bytes.write(value); bytes.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            socket.getOutputStream().write(bytes.toByteArray());
            return read(new BufferedInputStream(socket.getInputStream()));
        }
    }
    private static Object read(BufferedInputStream input) throws Exception {
        int prefix = input.read();
        StringBuilder line = new StringBuilder();
        int character;
        while ((character = input.read()) != '\r') {
            if (character == -1) throw new java.io.EOFException(); line.append((char) character);
        }
        if (input.read() != '\n') throw new java.io.IOException("Invalid RESP");
        return switch (prefix) {
            case '+' -> line.toString();
            case '-' -> throw new java.io.IOException("Redis: " + line);
            case ':' -> Long.parseLong(line.toString());
            case '$' -> {
                int length = Integer.parseInt(line.toString());
                if (length == -1) yield null;
                byte[] value = input.readNBytes(length); input.readNBytes(2);
                yield new String(value, StandardCharsets.UTF_8);
            }
            case '*' -> {
                int length = Integer.parseInt(line.toString()); var values = new ArrayList<>();
                for (int index = 0; index < length; index++) values.add(read(input)); yield values;
            }
            default -> throw new java.io.IOException("Unknown RESP prefix " + prefix);
        };
    }
    void loseRedis() throws Exception {
        docker("restart", redis); awaitReady();
        org.junit.jupiter.api.Assertions.assertEquals(0L, redis("DBSIZE"), "Nonpersistent restart must really lose queue data");
    }
    void stopRedis() throws Exception { docker("stop", redis); }
    void startRedis() throws Exception { docker("start", redis); awaitReady(); }
    // Freeze the live process instead of restarting nonpersistent Redis, so memory really survives the outage.
    void pauseRedis() throws Exception { docker("pause", redis); }
    void unpauseRedis() throws Exception { docker("unpause", redis); awaitReady(); }
    private void awaitReady() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        Exception last = null;
        while (System.nanoTime() < deadline) {
            try (var connection = connection()) {
                if (connection.isValid(1) && "PONG".equals(redis("PING"))) return;
            } catch (Exception exception) { last = exception; }
            // Infrastructure readiness only; no business timers use wall-clock sleeps.
            Thread.sleep(100);
        }
        throw new IllegalStateException("Disposable servers did not become ready", last);
    }
    static String docker(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("docker")); command.addAll(List.of(arguments));
        var output = java.nio.file.Files.createTempFile("queue-test-docker-", ".log");
        try {
            var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
            if (!process.waitFor(120, TimeUnit.SECONDS)) {
                process.destroyForcibly(); throw new IllegalStateException("Docker command timed out: " + arguments[0]);
            }
            String text = java.nio.file.Files.readString(output);
            if (process.exitValue() != 0) throw new IllegalStateException("Docker " + arguments[0] + " failed: " + text);
            return text;
        } finally { java.nio.file.Files.deleteIfExists(output); }
    }
    @Override public synchronized void close() {
        if (closed) return; closed = true;
        // Only names generated by this fixture; no volumes, shared containers or developer data are removed.
        try { docker("rm", "-f", mysql, redis); } catch (Exception ignored) { /* original startup error remains visible */ }
    }
    private static int freePort() {
        try (var socket = new ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) { return socket.getLocalPort(); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
