package io.github.runelynx.runicuniverse.fx;

import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * Seasonal RunicFX (Phase 3): an effect can have a yearly date range, "MM-DD" to "MM-DD" (e.g. 10-01 to 11-05 for
 * Halloween, or 12-20 to 01-06 across New Year). Outside it the effect doesn't play for anyone's events and players
 * see when it comes back. Staff can still preview and edit it any time.
 */
public final class FxSeason {

	private FxSeason() {}

	public static boolean seasonal(FxDef d) {
		return d != null && d.seasonFrom != null && !d.seasonFrom.isEmpty() && d.seasonTo != null && !d.seasonTo.isEmpty();
	}

	public static boolean inSeason(FxDef d) {
		if (!seasonal(d)) return true;
		int today = code(LocalDate.now()), from = code(d.seasonFrom), to = code(d.seasonTo);
		if (from < 0 || to < 0) return true; // unreadable dates never hide an effect
		return from <= to ? today >= from && today <= to : today >= from || today <= to;
	}

	/** "Oct 1 to Nov 5" */
	public static String range(FxDef d) {
		return pretty(d.seasonFrom) + " to " + pretty(d.seasonTo);
	}

	/** A lore line for menus, or null for effects without a season. */
	public static String note(FxDef d) {
		if (!seasonal(d)) return null;
		return inSeason(d) ? "&6Seasonal: " + range(d) : "&8Seasonal: back " + pretty(d.seasonFrom);
	}

	/** Checks "MM-DD" and returns it tidied ("3-7" -> "03-07"), or null if it isn't a real date. */
	public static String clean(String s) {
		String[] p = s.trim().split("[-/]");
		if (p.length != 2) return null;
		try {
			int m = Integer.parseInt(p[0]), day = Integer.parseInt(p[1]);
			if (m < 1 || m > 12 || day < 1 || day > Month.of(m).maxLength()) return null;
			return String.format(Locale.ROOT, "%02d-%02d", m, day);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static int code(LocalDate d) {
		return d.getMonthValue() * 100 + d.getDayOfMonth();
	}

	private static int code(String mmdd) {
		String c = clean(mmdd);
		if (c == null) return -1;
		return Integer.parseInt(c.substring(0, 2)) * 100 + Integer.parseInt(c.substring(3));
	}

	private static String pretty(String mmdd) {
		String c = clean(mmdd);
		if (c == null) return mmdd;
		return Month.of(Integer.parseInt(c.substring(0, 2))).getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + Integer.parseInt(c.substring(3));
	}
}
