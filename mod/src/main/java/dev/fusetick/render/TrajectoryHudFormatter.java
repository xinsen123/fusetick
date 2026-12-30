package dev.fusetick.render;

import dev.fusetick.render.TrajectoryData.Category;
import dev.fusetick.render.TrajectoryData.EntityRole;
import dev.fusetick.render.TrajectoryData.HoverHit;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.Vec3d;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java layout and number formatter for the crosshair trajectory hover HUD card
 * and 3D world gizmo label. Free of Minecraft client classes for direct unit testing.
 */
public final class TrajectoryHudFormatter {
	public static final int COLOR_LABEL = 0xFF8B9BB4;
	public static final int COLOR_VALUE_PRIMARY = 0xFFE6EDF3;
	public static final int COLOR_VALUE_TICK = 0xFFF0F9FF;
	public static final int COLOR_VALUE_MUTED = 0xFF94A3B8;
	public static final int COLOR_VALUE_IMPULSE = 0xFFFFCA28;
	public static final int COLOR_VALUE_COLLISION = 0xFFFFEE58;

	private TrajectoryHudFormatter() {}

	public record HudRow(String label, String value, int valueColor) {}

	public record HudCard(
			String title,
			String roleBadge,
			int accentArgb,
			int titleArgb,
			List<HudRow> rows
	) {}

	/**
	 * Formats the 3D floating world gizmo label placed above the hovered trajectory point.
	 */
	public static String format3dLabel(HoverHit hit) {
		if (hit == null) {
			return "";
		}
		if (hit.category() == Category.EXPLOSION_MARKER && hit.emWave() > 0 && hit.emWaveTotal() > 1) {
			return hit.traceKey() + " · GT " + hit.relHitTick() + " · EM #" + hit.emWave() + "/" + hit.emWaveTotal();
		}
		return hit.traceKey() + " · GT " + hit.relHitTick();
	}

	/**
	 * Builds a structured two-column telemetry card model for either {@link HudInfoMode#BRIEF}
	 * or {@link HudInfoMode#DETAIL}, displaying the authoritative discrete GT node coordinates.
	 */
	public static HudCard buildCard(HoverHit hit, HudInfoMode mode) {
		if (hit == null) {
			return null;
		}
		HudInfoMode effectiveMode = mode != null ? mode : HudInfoMode.BRIEF;
		int opaqueAccent = hit.argbColor() | 0xFF000000;
		int readableTitle = ensureReadableOnDark(opaqueAccent);

		if (hit.category() == Category.EXPLOSION_MARKER) {
			return buildExplosionCard(hit, effectiveMode, opaqueAccent, readableTitle);
		}
		return buildEntityCard(hit, effectiveMode, opaqueAccent, readableTitle);
	}

	private static HudCard buildExplosionCard(
			HoverHit hit,
			HudInfoMode mode,
			int opaqueAccent,
			int readableTitle
	) {
		List<HudRow> rows = new ArrayList<>(4);
		Vec3d pos = hit.samplePos() != null ? hit.samplePos() : hit.worldHitPos();
		double radius = hit.explosionRadius() > 0.0 ? hit.explosionRadius() : 4.0;
		String emBrief = formatEmOrderBrief(hit);

		if (mode == HudInfoMode.BRIEF) {
			String badge = hit.emWave() > 0 && hit.emWaveTotal() > 1
					? "爆炸 #" + hit.emWave() + "/" + hit.emWaveTotal() + " ×" + hit.count()
					: "爆炸 ×" + hit.count();
			rows.add(new HudRow("时刻", "GT " + hit.relHitTick(), COLOR_VALUE_TICK));
			if (emBrief != null) {
				rows.add(new HudRow("EM序", emBrief, COLOR_VALUE_IMPULSE));
			}
			rows.add(new HudRow(
					"爆心",
					fmtVecBrief(pos, 2) + "  (r=" + fmtBriefNumber(radius, 1) + ")",
					COLOR_VALUE_PRIMARY
			));
			return new HudCard(hit.traceKey(), badge, opaqueAccent, readableTitle, List.copyOf(rows));
		}

		String badge = hit.emWave() > 0 && hit.emWaveTotal() > 1
				? "爆炸 #" + hit.emWave() + "/" + hit.emWaveTotal() + " ×" + hit.count() + " · 详细"
				: "爆炸 ×" + hit.count() + " · 详细";
		rows.add(new HudRow(
				"时刻",
				"GT " + hit.relHitTick() + "  (世界刻 " + hit.hitTick() + " · 零点 " + hit.baseTick() + ")",
				COLOR_VALUE_TICK
		));
		String emDetail = formatEmOrderDetail(hit);
		if (emDetail != null) {
			rows.add(new HudRow("EM序", emDetail, COLOR_VALUE_IMPULSE));
		}
		rows.add(new HudRow("爆心", fmtVecFixed(pos, 6), COLOR_VALUE_PRIMARY));
		rows.add(new HudRow(
				"参数",
				String.format(Locale.ROOT, "半径 %.4f  ·  距准星 %.2fm", radius, hit.rayDistance()),
				COLOR_VALUE_MUTED
		));
		return new HudCard(hit.traceKey(), badge, opaqueAccent, readableTitle, List.copyOf(rows));
	}

	private static String formatEmOrderBrief(HoverHit hit) {
		if (hit.emWave() <= 0) {
			return null;
		}
		StringBuilder sb = new StringBuilder(32);
		sb.append('#').append(hit.emWave());
		if (hit.emWaveTotal() > 1) {
			sb.append('/').append(hit.emWaveTotal());
		}
		if (hit.emOrderStart() > 0) {
			sb.append(" · 颗序 ").append(hit.emOrderStart());
			if (hit.emOrderEnd() > hit.emOrderStart()) {
				sb.append('~').append(hit.emOrderEnd());
			}
		}
		return sb.toString();
	}

	private static String formatEmOrderDetail(HoverHit hit) {
		String base = formatEmOrderBrief(hit);
		if (base == null) {
			return null;
		}
		if (hit.sourceEntityIdMin() != null) {
			if (hit.sourceEntityIdMax() != null && !hit.sourceEntityIdMax().equals(hit.sourceEntityIdMin())) {
				return base + " · 源ID " + hit.sourceEntityIdMin() + "~" + hit.sourceEntityIdMax();
			}
			return base + " · 源ID " + hit.sourceEntityIdMin();
		}
		return base;
	}

	private static HudCard buildEntityCard(
			HoverHit hit,
			HudInfoMode mode,
			int opaqueAccent,
			int readableTitle
	) {
		String roleName = "TNT";
		Vec3d pos = hit.samplePos() != null ? hit.samplePos() : hit.worldHitPos();
		Vec3d vel = hit.velocity() != null ? hit.velocity() : Vec3d.ZERO;
		double speed = vel.length();

		if (mode == HudInfoMode.BRIEF) {
			List<HudRow> rows = new ArrayList<>(3);
			String badge = roleName + " ×" + hit.count();

			StringBuilder gtText = new StringBuilder(40);
			gtText.append("GT ").append(hit.relHitTick());
			if (hit.relHitTick() == hit.relSpawnTick()) {
				gtText.append("  (生成)");
			} else {
				gtText.append("  (生于 GT ").append(hit.relSpawnTick()).append(')');
			}
			if (hit.fuse() != null && hit.fuse() >= 0) {
				gtText.append(" · 引信 ").append(hit.fuse());
			}
			if (hit.impulseDv() != null) {
				gtText.append(" · 冲量");
			}
			if (hit.collisionAxes() != null && !hit.collisionAxes().isEmpty()) {
				gtText.append(" · 碰[").append(hit.collisionAxes()).append(']');
			}
			rows.add(new HudRow("时刻", gtText.toString(), COLOR_VALUE_TICK));
			rows.add(new HudRow("位置", fmtVecBrief(pos, 2), COLOR_VALUE_PRIMARY));

			if (speed < 1e-4) {
				rows.add(new HudRow("动量", "静止  (0, 0, 0)", COLOR_VALUE_MUTED));
			} else {
				String momText = fmtBriefNumber(speed, 2) + " b/gt  (" + fmtVecBrief(vel, 2) + ")";
				rows.add(new HudRow("动量", momText, COLOR_VALUE_PRIMARY));
			}
			return new HudCard(hit.traceKey(), badge, opaqueAccent, readableTitle, List.copyOf(rows));
		}

		// DETAIL mode: full 6-decimal discrete GT node coordinates & momentum + displacement + impulse/collision rows
		List<HudRow> rows = new ArrayList<>(6);
		String badge = roleName + " ×" + hit.count() + " · 详细";

		StringBuilder gtDetail = new StringBuilder(64);
		gtDetail.append("GT ").append(hit.relHitTick())
				.append("  (生于 GT ").append(hit.relSpawnTick());
		if (hit.fuse() != null && hit.fuse() >= 0) {
			gtDetail.append(" · 引信 ").append(hit.fuse());
		}
		gtDetail.append(" · 世界刻 ").append(hit.hitTick()).append(')');
		rows.add(new HudRow("时刻", gtDetail.toString(), COLOR_VALUE_TICK));

		rows.add(new HudRow("位置", fmtVecFixed(pos, 6), COLOR_VALUE_PRIMARY));

		Vec3d origin = hit.originPos() != null ? hit.originPos() : pos;
		Vec3d delta = pos.sub(origin);
		rows.add(new HudRow(
				"位移",
				String.format(
						Locale.ROOT,
						"Δ(%+.4f, %+.4f, %+.4f)  ·  距准星 %.2fm",
						cleanZero(delta.x(), 1e-8),
						cleanZero(delta.y(), 1e-8),
						cleanZero(delta.z(), 1e-8),
						hit.rayDistance()
				),
				COLOR_VALUE_MUTED
		));

		rows.add(new HudRow(
				"动量",
				String.format(
						Locale.ROOT,
						"(%+.6f, %+.6f, %+.6f)  |v|=%.6f",
						cleanZero(vel.x(), 1e-9),
						cleanZero(vel.y(), 1e-9),
						cleanZero(vel.z(), 1e-9),
						cleanZero(speed, 1e-9)
				),
				speed < 1e-6 ? COLOR_VALUE_MUTED : COLOR_VALUE_PRIMARY
		));

		if (hit.impulseDv() != null) {
			Vec3d dv = hit.impulseDv();
			rows.add(new HudRow(
					"冲量",
					String.format(
							Locale.ROOT,
							"dv(%+.6f, %+.6f, %+.6f)",
							cleanZero(dv.x(), 1e-9),
							cleanZero(dv.y(), 1e-9),
							cleanZero(dv.z(), 1e-9)
					),
					COLOR_VALUE_IMPULSE
			));
		}

		if (hit.collisionAxes() != null && !hit.collisionAxes().isEmpty()) {
			rows.add(new HudRow(
					"碰撞",
					String.format(
							Locale.ROOT,
							"阻挡轴 [%s]  ·  视线偏差 %.3fm",
							hit.collisionAxes(),
							hit.perpendicularError()
					),
					COLOR_VALUE_COLLISION
			));
		}

		return new HudCard(hit.traceKey(), badge, opaqueAccent, readableTitle, List.copyOf(rows));
	}

	/**
	 * Formats a floating-point value up to {@code maxDecimals} places, stripping trailing zeros
	 * so exact integers display cleanly without decimal noise (e.g. {@code 160.00 -> "160"}, {@code -159.50 -> "-159.5"}).
	 */
	public static String fmtBriefNumber(double value, int maxDecimals) {
		if (!Double.isFinite(value)) {
			return "0";
		}
		double threshold = Math.pow(10.0, -(maxDecimals + 1));
		if (Math.abs(value) < threshold) {
			return "0";
		}
		BigDecimal bd = BigDecimal.valueOf(value)
				.setScale(maxDecimals, RoundingMode.HALF_UP)
				.stripTrailingZeros();
		if (bd.compareTo(BigDecimal.ZERO) == 0) {
			return "0";
		}
		return bd.toPlainString();
	}

	public static String fmtVecBrief(Vec3d v, int maxDecimals) {
		if (v == null) {
			return "0, 0, 0";
		}
		return fmtBriefNumber(v.x(), maxDecimals)
				+ ", " + fmtBriefNumber(v.y(), maxDecimals)
				+ ", " + fmtBriefNumber(v.z(), maxDecimals);
	}

	public static String fmtVecFixed(Vec3d v, int decimals) {
		if (v == null) {
			return "(0, 0, 0)";
		}
		String fmt = "(%." + decimals + "f, %." + decimals + "f, %." + decimals + "f)";
		return String.format(
				Locale.ROOT,
				fmt,
				cleanZero(v.x(), 1e-9),
				cleanZero(v.y(), 1e-9),
				cleanZero(v.z(), 1e-9)
		);
	}

	public static int ensureReadableOnDark(int argb) {
		int r = (argb >> 16) & 0xFF;
		int g = (argb >> 8) & 0xFF;
		int b = argb & 0xFF;
		double luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
		if (luma >= 105.0) {
			return 0xFF000000 | (r << 16) | (g << 8) | b;
		}
		int nr = Math.min(255, r + (255 - r) * 45 / 100);
		int ng = Math.min(255, g + (255 - g) * 45 / 100);
		int nb = Math.min(255, b + (255 - b) * 45 / 100);
		return 0xFF000000 | (nr << 16) | (ng << 8) | nb;
	}

	private static double cleanZero(double v, double eps) {
		return (!Double.isFinite(v) || Math.abs(v) < eps) ? 0.0 : v;
	}
}
