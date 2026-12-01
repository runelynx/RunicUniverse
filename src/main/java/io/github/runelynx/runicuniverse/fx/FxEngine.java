package io.github.runelynx.runicuniverse.fx;

import io.github.runelynx.runicuniverse.RunicUniverse;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Plays RunicFX effects. Works on Paper 1.20.2 and 26.x: particle names are looked up at runtime (with aliases for
 * names that changed in 1.20.5, e.g. REDSTONE -> DUST), never referenced as enum constants.
 */
public final class FxEngine {

	private FxEngine() {}

	/** Particles offered in the editor (resolved per server version). DUST uses the step's colours and size. */
	public static final List<String> PARTICLES = Arrays.asList("DUST", "FALLING_DUST", "END_ROD", "FLAME", "SOUL_FIRE_FLAME", "HAPPY_VILLAGER",
			"FIREWORK", "ENCHANT", "WITCH", "HEART", "NOTE", "CLOUD", "CRIT", "PORTAL", "SNOWFLAKE", "GLOW", "ELECTRIC_SPARK",
			"CHERRY_LEAVES", "TOTEM_OF_UNDYING", "DRAGON_BREATH", "SOUL", "ASH", "WAX_ON");

	private static final Map<String, String[]> ALIASES = new HashMap<>();
	static {
		ALIASES.put("DUST", new String[] { "DUST", "REDSTONE" });
		ALIASES.put("HAPPY_VILLAGER", new String[] { "HAPPY_VILLAGER", "VILLAGER_HAPPY" });
		ALIASES.put("FIREWORK", new String[] { "FIREWORK", "FIREWORKS_SPARK" });
		ALIASES.put("ENCHANT", new String[] { "ENCHANT", "ENCHANTMENT_TABLE" });
		ALIASES.put("WITCH", new String[] { "WITCH", "SPELL_WITCH" });
		ALIASES.put("TOTEM_OF_UNDYING", new String[] { "TOTEM_OF_UNDYING", "TOTEM" });
		ALIASES.put("CRIT", new String[] { "CRIT" });
	}

	public static Particle particle(String name) {
		String[] tries = ALIASES.getOrDefault(name, new String[] { name });
		for (String t : tries) {
			try {
				return Particle.valueOf(t);
			} catch (IllegalArgumentException ignored) {
			}
		}
		return null;
	}

	static boolean isDust(Particle p) {
		return p != null && (p.name().equals("DUST") || p.name().equals("REDSTONE"));
	}

	static boolean isFallingDust(Particle p) {
		return p != null && p.name().equals("FALLING_DUST");
	}

	/** FALLING_DUST takes its colour from a block: use the wool whose colour is closest to the hex colour. */
	static Object fallingDustData(String hex) {
		Color c = color(hex);
		String best = "WHITE_WOOL";
		long bestDist = Long.MAX_VALUE;
		for (String[] p : FxMenu.PALETTE) {
			Color pc = color(p[1]);
			long dr = c.getRed() - pc.getRed(), dg = c.getGreen() - pc.getGreen(), db = c.getBlue() - pc.getBlue();
			long dist = dr * dr + dg * dg + db * db;
			if (dist < bestDist && p[2].endsWith("_WOOL")) {
				bestDist = dist;
				best = p[2];
			}
		}
		org.bukkit.Material m = org.bukkit.Material.matchMaterial(best);
		return (m == null ? org.bukkit.Material.WHITE_WOOL : m).createBlockData();
	}

	/** Fireworks spawned by RunicFX carry this tag; FxEvents cancels any damage they would do. */
	public static final String FIREWORK_TAG = "runicfx";

	/** The note-wheel value (0-1, in 1/24 steps) whose colour is closest to the hex colour. Same maths Minecraft uses. */
	static double noteValue(String hex) {
		Color c = color(hex);
		double best = 0;
		double bestDist = Double.MAX_VALUE;
		for (int n = 0; n <= 24; n++) {
			double v = n / 24.0;
			double r = Math.max(0, Math.sin((v + 0.0) * Math.PI * 2) * 0.65 + 0.35) * 255;
			double g = Math.max(0, Math.sin((v + 1 / 3.0) * Math.PI * 2) * 0.65 + 0.35) * 255;
			double b = Math.max(0, Math.sin((v + 2 / 3.0) * Math.PI * 2) * 0.65 + 0.35) * 255;
			double dist = Math.pow(c.getRed() - r, 2) + Math.pow(c.getGreen() - g, 2) + Math.pow(c.getBlue() - b, 2);
			if (dist < bestDist) {
				bestDist = dist;
				best = v;
			}
		}
		return best;
	}

	static Color color(String hex) {
		try {
			return Color.fromRGB(Integer.parseInt(hex.replace("#", ""), 16) & 0xFFFFFF);
		} catch (RuntimeException e) {
			return Color.WHITE;
		}
	}

	// ------------------------------------------------------------------ playing

	/** Particles spawned this tick across all running effects (keeps a crowd of effects from flooding clients). */
	private static int tickBudget = 0;
	private static long budgetTick = -1;
	static final int MAX_PER_TICK = 900;

	private static boolean spend(World w, int n) {
		// The server's own tick counter. (World time stands still in worlds with doDaylightCycle off, e.g. Hub's lobby,
		// which once made the budget never reset: after 900 particles every effect stopped drawing. Fixed 2026-12-01.)
		long now = Bukkit.getCurrentTick();
		if (now != budgetTick) {
			budgetTick = now;
			tickBudget = 0;
		}
		if (tickBudget + n > MAX_PER_TICK) {
			capReached();
			return false;
		}
		tickBudget += n;
		return true;
	}

	/** Effects currently animating on this server (for the cap notice). */
	static final java.util.concurrent.atomic.AtomicInteger RUNNING = new java.util.concurrent.atomic.AtomicInteger();

	private static final long CAP_NOTICE_COOLDOWN = 24L * 60 * 60 * 1000;
	private static long lastCapNotice = -1;

	/**
	 * The server-wide particle cap was hit: tell staff through the audit log (file + Discord audit channel when the
	 * webhook is set), at most once a day per server. The time is kept in a file so restarts don't reset it.
	 */
	private static void capReached() {
		long now = System.currentTimeMillis();
		java.io.File f = new java.io.File(RunicUniverse.getInstance().getDataFolder(), "runicfx-cap-notice.txt");
		if (lastCapNotice < 0) {
			try {
				lastCapNotice = Long.parseLong(new String(java.nio.file.Files.readAllBytes(f.toPath())).trim());
			} catch (Exception e) {
				lastCapNotice = 0;
			}
		}
		if (now - lastCapNotice < CAP_NOTICE_COOLDOWN) return;
		lastCapNotice = now;
		try {
			java.nio.file.Files.write(f.toPath(), String.valueOf(now).getBytes());
		} catch (java.io.IOException ignored) {
		}
		String details = "the " + MAX_PER_TICK + " particles-per-tick limit was reached on " + RunicUniverse.SERVER_NAME + " with "
				+ RUNNING.get() + " effect(s) running and " + Bukkit.getOnlinePlayers().size()
				+ " player(s) online. Some particles were skipped to protect performance. (Next notice in 24h at the earliest.)";
		RunicUniverse.getInstance().getLogger().warning("[RunicFX] " + details);
		io.github.runelynx.runicuniverse.staff.Audit.log(Bukkit.getConsoleSender(), "RunicFX particle cap", details);
	}

	/** How long an effect runs, in ticks (rain includes the time its slowest piece takes to land). */
	public static int lengthTicks(FxDef d) {
		if (d.type == FxDef.Type.COMMAND) return Math.max(1, d.repeat) * Math.max(1, d.interval);
		int longest = 0;
		for (FxStep s : d.steps) {
			int len = s.delay + s.duration;
			if (s.shape.equals("rain") && !s.particle.equals("FALLING_DUST")) {
				len += (int) Math.ceil(Math.max(0, s.top - s.bottom) / Math.max(0.005, s.speedMin));
			} else if (s.shape.equals("rain")) {
				len += 60; // falling dust drifts down by itself for a few seconds
			}
			longest = Math.max(longest, len);
		}
		return Math.max(20, longest);
	}

	/**
	 * One puff of a trail (Phase 3): a few particles at the player's feet (walking) or behind them (gliding), using the
	 * effect's first step's particle, colours and size. Command and coded effects can't be trails. Respects hide-others
	 * and the server-wide particle cap. Returns false if this effect can't be used as a trail.
	 */
	static boolean trailPuff(FxDef d, Player p, boolean glide) {
		if (d.type != FxDef.Type.RECIPE || d.steps.isEmpty()) return false;
		FxStep s = d.steps.get(0);
		Particle particle = particle(s.particle);
		if (particle == null) return false;
		Location at = p.getLocation();
		World w = at.getWorld();
		int n = glide ? 4 : 2;
		if (w == null || !spend(w, n)) return true;
		ThreadLocalRandom rnd = ThreadLocalRandom.current();
		org.bukkit.util.Vector back = glide ? p.getVelocity().clone().normalize().multiply(-0.8) : new org.bukkit.util.Vector();
		double bx = at.getX() + (Double.isFinite(back.getX()) ? back.getX() : 0), by = at.getY() + (glide ? 0.4 : 0.1) + (Double.isFinite(back.getY()) ? back.getY() : 0),
				bz = at.getZ() + (Double.isFinite(back.getZ()) ? back.getZ() : 0);
		List<Player> viewers = FxPrefs.viewers(at, p);
		List<String> cols = s.colors.isEmpty() ? Collections.singletonList("#FFFFFF") : s.colors;
		for (int i = 0; i < n; i++) {
			String hex = cols.get(rnd.nextInt(cols.size()));
			double x = bx + (rnd.nextDouble() - 0.5) * 0.5, y = by + rnd.nextDouble() * 0.2, z = bz + (rnd.nextDouble() - 0.5) * 0.5;
			Object data = isDust(particle) ? new Particle.DustOptions(color(hex), (float) Math.max(0.1, Math.min(4, s.size)))
					: isFallingDust(particle) ? fallingDustData(hex) : null;
			boolean note = particle.name().equals("NOTE");
			for (Player v : viewers == null ? w.getPlayers() : viewers) {
				if (v.getLocation().distanceSquared(at) > 64 * 64) continue;
				if (note) v.spawnParticle(particle, x, y, z, 0, noteValue(hex), 0.0, 0.0, 1.0);
				else if (data != null) v.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0, data);
				else v.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0);
			}
		}
		return true;
	}

	/** Play on a player (follows them when a step says so). */
	public static boolean play(FxDef d, Player target) {
		return play(d, target, target.getLocation());
	}

	/** Play at a location, optionally tied to an entity it follows. */
	public static boolean play(FxDef d, Entity follow, Location at) {
		if (d == null || at == null || at.getWorld() == null) return false;
		switch (d.type) {
			case COMMAND:
				runCommands(d, follow, at);
				return true;
			case CODED:
				RunicFX.Coded c = RunicFX.coded(d.key);
				if (c != null) c.play(follow instanceof Player ? (Player) follow : null, at.clone());
				return c != null;
			default:
				for (FxStep s : d.steps) start(s, follow, at.clone());
				return true;
		}
	}

	private static void runCommands(FxDef d, Entity follow, Location start) {
		final int runs = Math.max(1, Math.min(50, d.repeat));
		new BukkitRunnable() {
			int done = 0;

			@Override
			public void run() {
				Location l = follow != null && follow.isValid() ? follow.getLocation() : start;
				for (String cmd : d.commands) {
					String c = cmd.replace("%player%", follow instanceof Player ? follow.getName() : "")
							.replace("%x%", fmt(l.getX())).replace("%y%", fmt(l.getY())).replace("%z%", fmt(l.getZ()))
							.replace("%world%", l.getWorld().getName());
					if (c.startsWith("/")) c = c.substring(1);
					try {
						Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
					} catch (RuntimeException e) {
						FxStore.warn(d.key + " command failed: " + e.getMessage());
					}
				}
				if (++done >= runs) cancel();
			}
		}.runTaskTimer(RunicUniverse.getInstance(), 0, Math.max(1, d.interval));
	}

	private static String fmt(double v) {
		return String.format(Locale.ROOT, "%.2f", v);
	}

	private static final class Drop {
		double dx, y, dz, speed, lastDrawn = Double.NaN; Object data;
	}

	private static void start(FxStep s, Entity follow, Location origin) {
		final Particle particle = particle(s.particle);
		if (particle == null) {
			FxStore.warn("unknown particle " + s.particle + " on this server");
			return;
		}
		final boolean falling = isFallingDust(particle); // falls by itself: spawn once, never redraw
		final boolean note = particle.name().equals("NOTE"); // coloured through the note-block colour wheel
		final boolean dust = isDust(particle) || falling || note;
		final List<Object> dustData = new ArrayList<>();
		if (dust) {
			for (String c : s.colors.isEmpty() ? Collections.singletonList("#FFFFFF") : s.colors) {
				dustData.add(note ? (Object) noteValue(c) : falling ? fallingDustData(c)
						: new Particle.DustOptions(color(c), (float) Math.max(0.1, Math.min(4, s.size))));
			}
		}
		final double spacing = Math.max(0.05, s.spacing);
		final int duration = Math.max(1, Math.min(20 * 60, s.duration));
		final int interval = Math.max(1, s.interval);
		final int count = Math.max(1, Math.min(400, s.count));
		final ThreadLocalRandom rnd = ThreadLocalRandom.current();

		RUNNING.incrementAndGet();
		new BukkitRunnable() {
			int t = 0;
			final List<Drop> drops = new ArrayList<>();
			final Player owner = follow instanceof Player ? (Player) follow : null;
			List<Player> viewers = null; // null = everyone nearby (nobody close is hiding effects)

			@Override
			public synchronized void cancel() throws IllegalStateException {
				RUNNING.decrementAndGet();
				super.cancel();
			}

			Location base() {
				return s.follow && follow != null && follow.isValid() ? follow.getLocation() : origin;
			}

			Object data() {
				return dust ? dustData.get(rnd.nextInt(dustData.size())) : null;
			}

			void spawn(World w, double x, double y, double z, Object data) {
				if (viewers != null) {
					for (Player v : viewers) {
						if (note && data instanceof Double) v.spawnParticle(particle, x, y, z, 0, ((Double) data).doubleValue(), 0.0, 0.0, 1.0);
						else if (data != null) v.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0, data);
						else v.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0);
					}
					return;
				}
				if (note && data instanceof Double) {
					// NOTE colour = offsetX (0-1 around the note wheel) when count is 0
					w.spawnParticle(particle, x, y, z, 0, ((Double) data).doubleValue(), 0.0, 0.0, 1.0);
				} else if (data != null) {
					w.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0, data);
				} else {
					w.spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0);
				}
			}

			void firework(World w, Location at) {
				org.bukkit.entity.Firework fw = w.spawn(at, org.bukkit.entity.Firework.class);
				fw.addScoreboardTag(FIREWORK_TAG);
				org.bukkit.inventory.meta.FireworkMeta meta = fw.getFireworkMeta();
				org.bukkit.FireworkEffect.Type type;
				try {
					type = org.bukkit.FireworkEffect.Type.valueOf(s.fireworkType);
				} catch (IllegalArgumentException e) {
					type = org.bukkit.FireworkEffect.Type.BALL;
				}
				List<Color> cols = new ArrayList<>();
				for (String c : s.colors.isEmpty() ? Collections.singletonList("#FFFFFF") : s.colors) cols.add(color(c));
				meta.addEffect(org.bukkit.FireworkEffect.builder().with(type).withColor(cols).flicker(s.flicker).trail(s.trail).build());
				meta.setPower(0);
				fw.setFireworkMeta(meta);
				if (viewers != null) {
					// hide the burst from players who hide others' effects (before the entity is ever sent to them)
					for (Player p : w.getPlayers()) if (!viewers.contains(p)) p.hideEntity(RunicUniverse.getInstance(), fw);
				}
				fw.detonate();
			}

			@Override
			public void run() {
				if (t % 10 == 0) viewers = FxPrefs.viewers(base(), owner); // refreshed every half second
				if (t == 0 && s.sound != null && !s.sound.isEmpty()) {
					Location l = base();
					if (viewers == null) l.getWorld().playSound(l, s.sound, (float) s.volume, (float) s.pitch);
					else for (Player v : viewers) v.playSound(l, s.sound, (float) s.volume, (float) s.pitch);
				}
				Location b = base();
				World w = b.getWorld();
				double bx = b.getX(), by = b.getY(), bz = b.getZ();
				switch (s.shape) {
					case "rain": {
						if (t < duration) {
							for (int i = 0; i < Math.max(1, Math.min(20, s.rate)); i++) {
								Drop d = new Drop();
								double ang = rnd.nextDouble() * Math.PI * 2;
								double r = s.radius * Math.sqrt(rnd.nextDouble()); // even spread over the disc
								d.dx = Math.cos(ang) * r;
								d.dz = Math.sin(ang) * r;
								d.y = s.top;
								d.speed = s.speedMin + rnd.nextDouble() * Math.max(0, s.speedMax - s.speedMin);
								d.data = data();
								if (falling) {
									// FALLING_DUST drifts down on its own: one particle per piece
									if (spend(w, 1)) spawn(w, bx + d.dx, by + d.y, bz + d.dz, d.data);
								} else {
									drops.add(d);
								}
							}
						}
						// Particles linger on screen, so a piece is only redrawn once it has fallen `spacing` blocks
						// (redrawing every tick drew solid streaks of 20-40 copies per piece).
						List<Drop> due = new ArrayList<>();
						for (Drop d : drops) {
							if (Double.isNaN(d.lastDrawn) || d.lastDrawn - d.y >= spacing) due.add(d);
						}
						if (!due.isEmpty() && spend(w, due.size())) {
							for (Drop d : due) {
								spawn(w, bx + d.dx, by + d.y, bz + d.dz, d.data);
								d.lastDrawn = d.y;
							}
						}
						for (Iterator<Drop> it = drops.iterator(); it.hasNext();) {
							Drop d = it.next();
							d.y -= d.speed;
							if (d.y < s.bottom) it.remove();
						}
						if (t >= duration && drops.isEmpty()) cancel();
						break;
					}
					case "firework": {
						if (t >= duration) { cancel(); break; }
						if (t % interval != 0) break;
						int n = Math.max(1, Math.min(8, count));
						for (int i = 0; i < n; i++) {
							double a = rnd.nextDouble() * Math.PI * 2, r = s.radius * Math.sqrt(rnd.nextDouble());
							firework(w, new Location(w, bx + Math.cos(a) * r, by + s.height, bz + Math.sin(a) * r));
						}
						break;
					}
					case "helix": {
						if (t >= duration) { cancel(); break; }
						double frac = (double) t / duration;
						double y = s.bottom + (s.top - s.bottom) * frac;
						double ang = frac * Math.PI * 2 * Math.max(1, count / 10.0);
						if (spend(w, 2)) {
							for (int k = 0; k < 2; k++) {
								double a = ang + Math.PI * k;
								spawn(w, bx + Math.cos(a) * s.radius, by + y, bz + Math.sin(a) * s.radius, data());
							}
						}
						break;
					}
					case "spiral": {
						// three arms climbing from Bottom to Top, narrowing as they rise
						if (t >= duration) { cancel(); break; }
						double frac = (double) t / duration;
						double y = s.bottom + (s.top - s.bottom) * frac;
						double r = s.radius * (1 - 0.65 * frac);
						double ang = frac * Math.PI * 2 * Math.max(1, count / 10.0);
						if (spend(w, 3)) {
							for (int k = 0; k < 3; k++) {
								double a = ang + Math.PI * 2 * k / 3;
								spawn(w, bx + Math.cos(a) * r, by + y, bz + Math.sin(a) * r, data());
							}
						}
						break;
					}
					case "wings": {
						// two wings behind the player (turns with them), redrawn every Interval
						if (t >= duration) { cancel(); break; }
						if (t % interval != 0) break;
						int per = Math.max(4, count / 4); // points per edge; 4 edges
						if (!spend(w, per * 4)) break;
						double yaw = Math.toRadians(b.getYaw());
						double rx = -Math.cos(yaw), rz = -Math.sin(yaw);      // player's right
						double bkx = Math.sin(yaw), bkz = -Math.cos(yaw);     // behind the player
						for (int side = -1; side <= 1; side += 2) {
							for (int i = 0; i <= per; i++) {
								double u = (double) i / per;
								double out = side * (0.15 + u * 1.3 * s.radius);
								double back = 0.3 + u * 0.25;
								double top = s.height + 0.15 + Math.sin(Math.PI * u) * 0.75 * s.radius - u * 0.1;
								double bottom = s.height - 0.25 + Math.sin(Math.PI * u) * 0.25 * s.radius - u * 0.35;
								spawn(w, bx + rx * out + bkx * back, by + top, bz + rz * out + bkz * back, data());
								spawn(w, bx + rx * out + bkx * back, by + bottom, bz + rz * out + bkz * back, data());
							}
						}
						break;
					}
					case "groundring": {
						// a ring on the ground that grows from nothing to Radius over the Duration
						if (t >= duration) { cancel(); break; }
						if (t % interval != 0) break;
						if (!spend(w, count)) break;
						double r = s.radius * (t + 1) / duration;
						for (int i = 0; i < count; i++) {
							double a = Math.PI * 2 * i / count;
							spawn(w, bx + Math.cos(a) * r, by + 0.1, bz + Math.sin(a) * r, data());
						}
						break;
					}
					default: {
						if (t >= duration) { cancel(); break; }
						if (t % interval != 0) break;
						if (!spend(w, count)) break;
						for (int i = 0; i < count; i++) {
							double x, y, z;
							switch (s.shape) {
								case "halo": {
									// a small ring above the head (Height ~2.2, Radius ~0.45)
									double a = Math.PI * 2 * i / count;
									x = Math.cos(a) * s.radius; z = Math.sin(a) * s.radius; y = s.height;
									break;
								}
								case "ring": {
									double a = Math.PI * 2 * i / count;
									x = Math.cos(a) * s.radius; z = Math.sin(a) * s.radius; y = s.height;
									break;
								}
								case "column": {
									x = 0; z = 0; y = s.bottom + (s.top - s.bottom) * i / Math.max(1, count - 1);
									break;
								}
								case "sphere": {
									double u = rnd.nextDouble() * 2 - 1, a = rnd.nextDouble() * Math.PI * 2, q = Math.sqrt(1 - u * u);
									x = q * Math.cos(a) * s.radius; z = q * Math.sin(a) * s.radius; y = s.height + u * s.radius;
									break;
								}
								default: { // burst: random points inside a ball
									double u = rnd.nextDouble() * 2 - 1, a = rnd.nextDouble() * Math.PI * 2, q = Math.sqrt(1 - u * u);
									double r = s.radius * Math.cbrt(rnd.nextDouble());
									x = q * Math.cos(a) * r; z = q * Math.sin(a) * r; y = s.height + u * r;
								}
							}
							spawn(w, bx + x, by + y, bz + z, data());
						}
					}
				}
				t++;
			}
		}.runTaskTimer(RunicUniverse.getInstance(), Math.max(0, s.delay), 1);
	}
}
