package io.github.runelynx.runicuniverse.fx;

import io.github.runelynx.runicuniverse.RunicUniverse;
import io.github.runelynx.runicuniverse.staff.Gui;
import org.bukkit.entity.Player;

import java.io.File;
import java.nio.file.Files;
import java.sql.*;
import java.util.*;

/**
 * RunicFX overview for staff (Phase 3): how many players have each effect and use it on events, the most-used events,
 * plus zones, reward rules, the welcome-back reward and when the particle cap was last hit on this server.
 */
final class FxOverview {

	private FxOverview() {}

	static final class Stats {
		Map<String, Integer> grants = new HashMap<>(), uses = new HashMap<>();
		LinkedHashMap<String, Integer> events = new LinkedHashMap<>();
		int players, rules;
		FxRewards.Welcome welcome;
	}

	static void open(Player p) {
		FxStaffRewards.async(FxOverview::load, st -> show(p, st, 0));
	}

	static Stats load() {
		Stats st = new Stats();
		try (Connection c = FxStore.db().openConnection(); Statement s = c.createStatement()) {
			try (ResultSet rs = s.executeQuery("SELECT FxKey, COUNT(*) FROM rp_RunicFXGrants WHERE ExpiresAt = 0 OR ExpiresAt > "
					+ System.currentTimeMillis() + " GROUP BY FxKey")) {
				while (rs.next()) st.grants.put(rs.getString(1), rs.getInt(2));
			}
			try (ResultSet rs = s.executeQuery("SELECT FxKey, COUNT(DISTINCT UUID) FROM rp_RunicFXBindings GROUP BY FxKey")) {
				while (rs.next()) st.uses.put(rs.getString(1), rs.getInt(2));
			}
			try (ResultSet rs = s.executeQuery("SELECT EventKey, COUNT(*) n FROM rp_RunicFXBindings GROUP BY EventKey ORDER BY n DESC")) {
				while (rs.next()) st.events.put(rs.getString(1), rs.getInt(2));
			}
			try (ResultSet rs = s.executeQuery("SELECT COUNT(DISTINCT UUID) FROM rp_RunicFXBindings")) {
				if (rs.next()) st.players = rs.getInt(1);
			}
			try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM rp_RunicFXRules")) {
				if (rs.next()) st.rules = rs.getInt(1);
			}
		} catch (SQLException | RuntimeException e) {
			FxStore.warn("overview load failed: " + e.getMessage());
		}
		st.welcome = FxRewards.welcome();
		return st;
	}

	static String capLine() {
		File f = new File(RunicUniverse.getInstance().getDataFolder(), "runicfx-cap-notice.txt");
		try {
			long t = Long.parseLong(new String(Files.readAllBytes(f.toPath())).trim());
			return t <= 0 ? "&aNever hit on " + RunicUniverse.SERVER_NAME : "&eLast hit on " + RunicUniverse.SERVER_NAME + ": "
					+ new java.text.SimpleDateFormat("MMM d, HH:mm", Locale.ENGLISH).format(new java.util.Date(t));
		} catch (Exception e) {
			return "&aNever hit on " + RunicUniverse.SERVER_NAME;
		}
	}

	static void show(Player p, Stats st, int page) {
		List<FxDef> list = new ArrayList<>(FxStore.library());
		list.sort(Comparator.comparingInt((FxDef d) -> -(st.grants.getOrDefault(d.key, 0) + st.uses.getOrDefault(d.key, 0))));
		int per = 27, pages = Math.max(1, (list.size() + per - 1) / per), pg = Math.max(0, Math.min(page, pages - 1));
		Gui g = new Gui(6, "&8RunicFX overview" + (pages > 1 ? " (" + (pg + 1) + "/" + pages + ")" : ""));

		List<String> ev = new ArrayList<>();
		ev.add("&7Players using event effects: &f" + st.players);
		int n = 0;
		for (Map.Entry<String, Integer> e : st.events.entrySet()) {
			if (n++ >= 8) break;
			ev.add("&f" + FxEvents.EVENTS.getOrDefault(e.getKey(), e.getKey()) + "&7: " + e.getValue());
		}
		if (st.events.isEmpty()) ev.add("&8Nobody has chosen any yet");
		g.set(1, Gui.item("CLOCK", "&f&lMost-used events", ev), null);
		g.set(3, Gui.item("BLAZE_POWDER", "&f&lParticle cap", Arrays.asList(capLine(),
				"&7Limit: " + FxEngine.MAX_PER_TICK + " particles per tick per server", "&7Effects running now: &f" + FxEngine.RUNNING.get())), null);
		FxRewards.Welcome w = st.welcome;
		g.set(5, Gui.item("CAKE", "&f&lWelcome-back reward", Arrays.asList(
				w == null || w.start == 0 ? "&7Not started" : w.running() ? "&aRunning until " + FxGrants.date(w.end()) : "&7Ended " + FxGrants.date(w.end()),
				"&7Earned: &f" + (w == null ? 0 : w.earned) + (w != null && w.waiting > 0 ? " &e(" + w.waiting + " waiting for the effect)" : ""))),
				(pl, t) -> FxStaffRewards.welcome(pl));
		int allow = 0, block = 0;
		for (FxZones.Zone z : FxZones.all()) {
			if (z.allow) allow++;
			else block++;
		}
		g.set(7, Gui.item("BARRIER", "&f&lZones & rules", Arrays.asList("&7Zones on " + RunicUniverse.SERVER_NAME + ": &a" + allow + " allow&7, &c" + block + " block",
				"&7Reward rules (all servers): &f" + st.rules, "", "&eClick: zones")), (pl, t) -> FxStaffRewards.zones(pl));

		for (int i = 0; i < per && pg * per + i < list.size(); i++) {
			FxDef d = list.get(pg * per + i);
			int gr = st.grants.getOrDefault(d.key, 0), us = st.uses.getOrDefault(d.key, 0);
			g.set(18 + i, Gui.item(d.icon, (d.enabled ? "&b" : "&8") + d.display, Arrays.asList(
					"&7Given to: &f" + gr + " player" + (gr == 1 ? "" : "s") + " &8(rank/staff access not counted)",
					"&7Used on events by: &f" + us + " player" + (us == 1 ? "" : "s"),
					d.shown ? "&7Shown to players: &ayes" : "&7Shown to players: &8no",
					FxSeason.seasonal(d) ? FxSeason.note(d) : "&7All year",
					d.enabled ? null : "&cSwitched off", "", "&eClick: options")), (pl, t) -> FxMenu.options(pl, d));
		}
		g.set(45, Gui.item("ARROW", "&7« RunicFX"), (pl, t) -> FxMenu.main(pl));
		if (pg > 0) g.set(48, Gui.item("ARROW", "&7« Previous page"), (pl, t) -> show(pl, st, pg - 1));
		g.set(49, Gui.item("SUNFLOWER", "&fRefresh"), (pl, t) -> open(pl));
		if (pg < pages - 1) g.set(50, Gui.item("ARROW", "&7Next page »"), (pl, t) -> show(pl, st, pg + 1));
		g.frameRow(5);
		g.openLater(p);
	}
}
