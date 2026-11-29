package io.github.runelynx.runicuniverse.fx;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.runelynx.runicuniverse.RunicUniverse;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.*;
import java.util.*;

/**
 * Skyblock island levels for RunicFX reward rules (Phase 3). Only runs on the server that has BentoBox (Skyblock):
 * every 10 minutes it reads BentoBox's island files (database/Island and database/IslandLevels, JSON storage) and
 * records, for every owner and member, the highest level of an island they belong to, in rp_RunicFXStats.SkyLevel.
 * Reward rules on any server then read that table.
 */
final class FxSkyLevels {

	private FxSkyLevels() {}

	static void start() {
		Plugin bb = Bukkit.getPluginManager().getPlugin("BentoBox");
		if (bb == null) return;
		File db = new File(bb.getDataFolder(), "database");
		Bukkit.getScheduler().runTaskTimerAsynchronously(RunicUniverse.getInstance(), () -> scan(db), 20L * 60, 20L * 600);
	}

	static void scan(File db) {
		File islands = new File(db, "Island"), levels = new File(db, "IslandLevels");
		File[] islandFiles = islands.listFiles((d, n) -> n.endsWith(".json"));
		if (islandFiles == null) return;
		Map<String, Integer> levelOf = new HashMap<>();
		File[] levelFiles = levels.listFiles((d, n) -> n.endsWith(".json"));
		if (levelFiles != null) {
			for (File f : levelFiles) {
				JsonObject o = read(f);
				if (o == null || !o.has("uniqueId") || !o.has("level")) continue;
				levelOf.put(o.get("uniqueId").getAsString(), (int) Math.min(Integer.MAX_VALUE, o.get("level").getAsLong()));
			}
		}
		Map<UUID, Integer> best = new HashMap<>();
		for (File f : islandFiles) {
			JsonObject o = read(f);
			if (o == null || !o.has("uniqueId")) continue;
			if (o.has("deleted") && o.get("deleted").getAsBoolean()) continue;
			Integer lvl = levelOf.get(o.get("uniqueId").getAsString());
			if (lvl == null || lvl <= 0 || !o.has("members") || !o.get("members").isJsonObject()) continue;
			for (Map.Entry<String, JsonElement> m : o.getAsJsonObject("members").entrySet()) {
				try {
					if (m.getValue().getAsInt() < 500) continue; // BentoBox: 500 member, 900 sub-owner, 1000 owner; lower = visitors/coop
					UUID id = UUID.fromString(m.getKey());
					best.merge(id, lvl, Math::max);
				} catch (RuntimeException ignored) {
				}
			}
		}
		if (best.isEmpty()) return;
		long now = System.currentTimeMillis();
		try (Connection c = FxStore.db().openConnection()) {
			try (Statement st = c.createStatement()) {
				st.executeUpdate("CREATE TABLE IF NOT EXISTS rp_RunicFXStats (UUID VARCHAR(36) NOT NULL PRIMARY KEY, SkyLevel INT NOT NULL DEFAULT 0, UpdatedAt BIGINT)");
			}
			try (PreparedStatement ps = c.prepareStatement("INSERT INTO rp_RunicFXStats (UUID, SkyLevel, UpdatedAt) VALUES (?,?,?)"
					+ " ON DUPLICATE KEY UPDATE SkyLevel = VALUES(SkyLevel), UpdatedAt = VALUES(UpdatedAt)")) {
				for (Map.Entry<UUID, Integer> e : best.entrySet()) {
					ps.setString(1, e.getKey().toString());
					ps.setInt(2, e.getValue());
					ps.setLong(3, now);
					ps.addBatch();
				}
				ps.executeBatch();
			}
		} catch (SQLException | RuntimeException e) {
			FxStore.warn("island level save failed: " + e.getMessage());
		}
	}

	private static JsonObject read(File f) {
		try (Reader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
			JsonElement e = JsonParser.parseReader(r);
			return e.isJsonObject() ? e.getAsJsonObject() : null;
		} catch (Exception e) {
			return null;
		}
	}
}
