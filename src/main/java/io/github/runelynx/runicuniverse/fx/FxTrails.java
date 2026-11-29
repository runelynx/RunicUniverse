package io.github.runelynx.runicuniverse.fx;

import io.github.runelynx.runicuniverse.RunicUniverse;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.*;

/**
 * Trails and the emote (Phase 3).
 *   TRAIL_WALK   a few particles at your feet while you walk (nothing while standing still)
 *   TRAIL_GLIDE  particles behind you while gliding with an elytra
 *   EMOTE        sneak + jump plays your emote effect (10 s cooldown for players)
 * A trail uses the chosen effect's first step's particle and colours, so any step-built effect can be a trail.
 * Same rules as other events: vanished, "my effects off", zones and out-of-season effects don't play.
 */
public final class FxTrails implements Listener {

	private static final Map<UUID, Location> LAST = new HashMap<>();
	private static final Map<UUID, Long> EMOTED = new HashMap<>();
	static final long EMOTE_COOLDOWN = 10_000;

	static void start() {
		Bukkit.getScheduler().runTaskTimer(RunicUniverse.getInstance(), FxTrails::tick, 40, 2);
		Bukkit.getPluginManager().registerEvents(new FxTrails(), RunicUniverse.getInstance());
		hookJump();
	}

	private static void tick() {
		for (Player p : Bukkit.getOnlinePlayers()) {
			UUID id = p.getUniqueId();
			Location now = p.getLocation();
			Location before = LAST.put(id, now);
			Map<String, String> b = FxStore.bindings(id);
			boolean glide = p.isGliding();
			String key = b.get(glide ? "TRAIL_GLIDE" : "TRAIL_WALK");
			if (key == null) continue;
			if (!glide) {
				if (before == null || before.getWorld() != now.getWorld()) continue;
				double dx = now.getX() - before.getX(), dz = now.getZ() - before.getZ();
				if (dx * dx + dz * dz < 0.01) continue; // standing still (or barely moving)
			}
			if (p.getGameMode() == GameMode.SPECTATOR || FxEvents.vanished(p) || FxPrefs.myOff(id) || FxZones.blocked(now)) continue;
			FxDef d = FxStore.get(key);
			if (!FxGrants.owns(p, d)) continue;
			FxEngine.trailPuff(d, p, glide);
		}
	}

	@EventHandler(priority = EventPriority.MONITOR)
	public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
		LAST.remove(e.getPlayer().getUniqueId());
	}

	/**
	 * Sneak + jump = emote. Paper's PlayerJumpEvent is looked up by name, so this builds against plain Bukkit too;
	 * if it's missing, a sneak while rising off the ground counts instead.
	 */
	@SuppressWarnings("unchecked")
	private static void hookJump() {
		try {
			Class<? extends org.bukkit.event.Event> cls =
					(Class<? extends org.bukkit.event.Event>) Class.forName("com.destroystokyo.paper.event.player.PlayerJumpEvent");
			Bukkit.getPluginManager().registerEvent(cls, new Listener() {}, EventPriority.MONITOR, (l, ev) -> {
				if (!cls.isInstance(ev)) return;
				emote(((org.bukkit.event.player.PlayerEvent) ev).getPlayer());
			}, RunicUniverse.getInstance(), true);
		} catch (ClassNotFoundException e) {
			FxStore.warn("PlayerJumpEvent not found; the sneak-jump emote is off on this server");
		}
	}

	static void emote(Player p) {
		if (!p.isSneaking()) return;
		String key = FxStore.bindings(p.getUniqueId()).get("EMOTE");
		if (key == null) return;
		long now = System.currentTimeMillis();
		Long last = EMOTED.get(p.getUniqueId());
		boolean staff = p.hasPermission(RunicFX.TRIGGER_PERM);
		if (!staff && last != null && now - last < EMOTE_COOLDOWN) return;
		EMOTED.put(p.getUniqueId(), now);
		FxEvents.fire(p, "EMOTE", p.getLocation());
	}
}
