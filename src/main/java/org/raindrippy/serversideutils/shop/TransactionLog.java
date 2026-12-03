package org.raindrippy.serversideutils.shop;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Append-only log of auto-shop transactions (item, qty, type, total, player, time), written off the
 * main thread. SQLite ({@code transactions.db}) via the driver CraftBukkit/Arclight bundle; if the
 * driver is missing, JSON lines ({@code transactions.jsonl}) instead.
 */
public final class TransactionLog implements AutoCloseable {
    public record Tx(long at, String playerUuid, String playerName, String item, String itemPath, int qty,
                     String type, String mode, double total) {}

    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ServerSideUtils-txlog");
        t.setDaemon(true);
        return t;
    });
    private final Logger log;
    private final Path jsonl;
    private Connection db;

    public TransactionLog(Path dir, Logger log) {
        this.log = log;
        this.jsonl = dir.resolve("transactions.jsonl");
        try {
            Files.createDirectories(dir);
            Class.forName("org.sqlite.JDBC");
            db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transactions.db").toAbsolutePath());
            try (Statement s = db.createStatement()) {
                s.executeUpdate("CREATE TABLE IF NOT EXISTS transactions (at INTEGER NOT NULL, player_uuid TEXT, "
                        + "player_name TEXT, item TEXT NOT NULL, item_path TEXT, qty INTEGER NOT NULL, type TEXT, "
                        + "mode TEXT, total REAL)");
                s.executeUpdate("CREATE INDEX IF NOT EXISTS tx_item_at ON transactions(item, at)");
            }
        } catch (ClassNotFoundException | SQLException | IOException e) {
            db = null;
            log.info("[Shop] SQLite unavailable (" + e.getMessage() + "); logging transactions to transactions.jsonl");
        }
    }

    public String backend() {
        return db != null ? "sqlite" : "jsonl";
    }

    public void log(Tx tx) {
        writer.execute(() -> {
            if (db != null) {
                try (PreparedStatement p = db.prepareStatement(
                        "INSERT INTO transactions (at, player_uuid, player_name, item, item_path, qty, type, mode, total) "
                                + "VALUES (?,?,?,?,?,?,?,?,?)")) {
                    p.setLong(1, tx.at());
                    p.setString(2, tx.playerUuid());
                    p.setString(3, tx.playerName());
                    p.setString(4, tx.item());
                    p.setString(5, tx.itemPath());
                    p.setInt(6, tx.qty());
                    p.setString(7, tx.type());
                    p.setString(8, tx.mode());
                    p.setDouble(9, tx.total());
                    p.executeUpdate();
                    return;
                } catch (SQLException e) {
                    log.warning("[Shop] Transaction log write failed, falling back to JSONL: " + e.getMessage());
                }
            }
            JsonObject o = new JsonObject();
            o.addProperty("at", tx.at());
            o.addProperty("player_uuid", tx.playerUuid());
            o.addProperty("player_name", tx.playerName());
            o.addProperty("item", tx.item());
            o.addProperty("item_path", tx.itemPath());
            o.addProperty("qty", tx.qty());
            o.addProperty("type", tx.type());
            o.addProperty("mode", tx.mode());
            o.addProperty("total", tx.total());
            try {
                Files.writeString(jsonl, o + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                log.warning("[Shop] Could not write transactions.jsonl: " + e.getMessage());
            }
        });
    }

    @Override
    public void close() {
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (db != null) {
            try {
                db.close();
            } catch (SQLException ignored) {
                // closing on shutdown
            }
        }
    }
}
