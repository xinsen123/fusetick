package dev.fusetick.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.fusetick.render.RenderMode;
import dev.fusetick.render.TraceFileResolver;
import dev.fusetick.render.TrajectoryData.ColorPolicy;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.TraceLayerSummary;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Client-side Brigadier commands for FuseTick multi-trajectory visualization:
 * <ul>
 *   <li>{@code /ftrender switch <target> [tick|axis]}: switch to a single trace (GT-cluster multi-color; pauses {@code auto}).</li>
 *   <li>{@code /ftrender add <target>}: overlay an additional trace (2+ traces => 1 monochrome color per trace; pauses {@code auto}).</li>
 *   <li>{@code /ftrender delete <loaded|all>}: remove a loaded trace (auto-reverts to cluster-GT mode when 1 remains).</li>
 *   <li>{@code /ftrender clear | mode | info [brief|detail] | auto [on|off] | status}: manage active scene.</li>
 * </ul>
 */
public final class FuseTickClientCommand {
	private static final int MAX_TRACE_SUGGESTIONS = 40;

	private FuseTickClientCommand() {}

	public static void register(
			CommandDispatcher<FabricClientCommandSource> dispatcher,
			TrajectoryRenderer renderer
	) {
		// Dedicated client-only root "/ftrender" so client Brigadier dispatch never
		// intercepts or blocks server-side "/fusetick ..." subcommands.
		dispatcher.register(attachRenderSubcommands(ClientCommands.literal("ftrender"), renderer));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> attachRenderSubcommands(
			LiteralArgumentBuilder<FabricClientCommandSource> root,
			TrajectoryRenderer renderer
	) {
		return root
				.then(buildSwitchNode("switch", renderer))
				.then(ClientCommands.literal("add")
						.then(ClientCommands.argument("target", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestLoadTargets(renderer, builder))
								.executes(ctx -> executeAdd(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "target")))))
				.then(buildDeleteNode("delete", renderer))
				.then(ClientCommands.literal("mode")
						.then(ClientCommands.argument("mode", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestModes(builder))
								.executes(ctx -> executeMode(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "mode")))))
				.then(ClientCommands.literal("info")
						.executes(ctx -> executeInfoToggle(ctx.getSource(), renderer))
						.then(ClientCommands.argument("verbosity", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestInfoModes(builder))
								.executes(ctx -> executeInfoSet(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "verbosity")))))
				.then(ClientCommands.literal("clear")
						.executes(ctx -> {
							renderer.clear();
							ctx.getSource().sendFeedback(Component.literal("[FuseTick Render] Cleared all rendered trajectories."));
							return 1;
						}))
				.then(ClientCommands.literal("auto")
						.executes(ctx -> executeAuto(
								ctx.getSource(),
								renderer,
								renderer.isAutoEnabled() ? "off" : "on"))
						.then(ClientCommands.argument("state", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestOnOff(builder))
								.executes(ctx -> executeAuto(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "state")))))
				.then(ClientCommands.literal("status")
						.executes(ctx -> executeStatus(ctx.getSource(), renderer)));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> buildSwitchNode(
			String literalName,
			TrajectoryRenderer renderer
	) {
		return ClientCommands.literal(literalName)
				.then(ClientCommands.argument("target", StringArgumentType.word())
						.suggests((ctx, builder) -> suggestLoadTargets(renderer, builder))
						.executes(ctx -> executeSwitch(
								ctx.getSource(),
								renderer,
								StringArgumentType.getString(ctx, "target"),
								null))
						.then(ClientCommands.argument("mode", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestModes(builder))
								.executes(ctx -> executeSwitch(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "target"),
										StringArgumentType.getString(ctx, "mode")))));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> buildDeleteNode(
			String literalName,
			TrajectoryRenderer renderer
	) {
		return ClientCommands.literal(literalName)
				.then(ClientCommands.argument("loaded", StringArgumentType.word())
						.suggests((ctx, builder) -> suggestLoadedTraces(renderer, builder))
						.executes(ctx -> executeDelete(
								ctx.getSource(),
								renderer,
								StringArgumentType.getString(ctx, "loaded"))));
	}

	private static int executeSwitch(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String target,
			String rawMode
	) {
		try {
			boolean wasAuto = renderer.isAutoEnabled();
			RenderMode parsedMode = rawMode != null ? RenderMode.parseStrict(rawMode) : null;
			TraceLayerSummary summary = renderer.switchTrace(target, parsedMode);
			MultiRenderScene scene = renderer.getCurrentMultiScene();
			String autoNote = wasAuto && !renderer.isAutoEnabled() ? ", auto=off" : "";
			MutableComponent msg = Component.literal("[FuseTick Render] Switched to ")
					.append(coloredBadge(summary.traceKey(), summary.displayColor()))
					.append(Component.literal(
							" [single · spawn-GT colors=" + summary.distinctClusterColorCount()
									+ ", mode=" + renderer.getMode().cliName()
									+ ", info=" + renderer.getInfoMode().cliName()
									+ ", tracks=" + (summary.warheadTrackCount() + summary.propellantTrackCount())
									+ ", explosions=" + summary.explosionCount()
									+ ", lines=" + (scene != null ? scene.lines().size() : 0)
									+ autoNote + "]"));
			source.sendFeedback(msg);
			return 1;
		} catch (Exception e) {
			source.sendError(Component.literal("[FuseTick Render] " + e.getMessage()));
			return 0;
		}
	}

	private static int executeAdd(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String target
	) {
		try {
			boolean wasAuto = renderer.isAutoEnabled();
			TraceLayerSummary added = renderer.addTrace(target);
			MultiRenderScene scene = renderer.getCurrentMultiScene();
			int count = scene != null ? scene.layers().size() : 1;
			String schemeDesc = (scene != null && scene.colorPolicy() == ColorPolicy.MONOCHROME_PER_TRACE)
					? "multi · 1 color/trace (" + count + " loaded)"
					: "single · GT-cluster colors=" + added.distinctClusterColorCount();
			String autoNote = wasAuto && !renderer.isAutoEnabled() ? ", auto=off" : "";

			MutableComponent msg = Component.literal("[FuseTick Render] Added ")
					.append(coloredBadge(added.traceKey(), added.displayColor()))
					.append(Component.literal(
							" [" + schemeDesc
									+ ", tracks=" + (added.warheadTrackCount() + added.propellantTrackCount())
									+ ", explosions=" + added.explosionCount()
									+ autoNote + "]"));
			source.sendFeedback(msg);
			return 1;
		} catch (Exception e) {
			source.sendError(Component.literal("[FuseTick Render] " + e.getMessage()));
			return 0;
		}
	}

	private static int executeDelete(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String target
	) {
		String removed = renderer.deleteTrace(target);
		if (removed == null) {
			source.sendError(Component.literal(
					"[FuseTick Render] No loaded trace matched '" + target
							+ "' (loaded: " + renderer.getLoadedTraceKeys() + ")."));
			return 0;
		}
		if ("all".equals(removed) || renderer.getLoadedCount() == 0) {
			source.sendFeedback(Component.literal("[FuseTick Render] Deleted '" + removed + "' — no traces remaining."));
			return 1;
		}

		MultiRenderScene scene = renderer.getCurrentMultiScene();
		String policyNote = (scene != null && scene.colorPolicy() == ColorPolicy.BY_CLUSTER_GT)
				? "1 trace left -> reverted to GT-cluster multi-color"
				: renderer.getLoadedCount() + " traces remaining (monochrome per trace)";
		source.sendFeedback(Component.literal(
				"[FuseTick Render] Deleted '" + removed + "' (" + policyNote + ")."));
		return 1;
	}

	private static int executeMode(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String rawMode
	) {
		try {
			RenderMode newMode = RenderMode.parseStrict(rawMode);
			MultiRenderScene scene = renderer.setMode(newMode);
			if (scene != null && !scene.layers().isEmpty()) {
				source.sendFeedback(Component.literal(
						"[FuseTick Render] Mode -> " + newMode.cliName()
								+ " (loaded=" + scene.layers().size()
								+ ", lines=" + scene.lines().size() + ")"));
			} else {
				source.sendFeedback(Component.literal(
						"[FuseTick Render] Mode -> " + newMode.cliName() + " (no trace loaded yet)."));
			}
			return 1;
		} catch (Exception e) {
			source.sendError(Component.literal("[FuseTick Render] " + e.getMessage()));
			return 0;
		}
	}

	private static int executeInfoToggle(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer
	) {
		HudInfoMode updated = renderer.toggleInfoMode();
		sendInfoFeedback(source, updated);
		return 1;
	}

	private static int executeInfoSet(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String rawVerbosity
	) {
		try {
			HudInfoMode updated = renderer.setInfoMode(HudInfoMode.parseStrict(rawVerbosity));
			sendInfoFeedback(source, updated);
			return 1;
		} catch (Exception e) {
			source.sendError(Component.literal("[FuseTick Render] " + e.getMessage()));
			return 0;
		}
	}

	private static void sendInfoFeedback(FabricClientCommandSource source, HudInfoMode mode) {
		String desc = mode == HudInfoMode.BRIEF
				? "brief (整数/最多 2 位小数：相对 GT 0、坐标与动量概览)"
				: "detail (完整 6 位小数：相对 GT 0 + 世界刻、引信、累计位移、动量、冲量 dv 与碰撞轴)";
		source.sendFeedback(Component.literal("[FuseTick Render] Hover HUD info -> " + desc));
	}

	private static int executeAuto(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String rawState
	) {
		String s = rawState == null ? "" : rawState.trim().toLowerCase(Locale.ROOT);
		if ("on".equals(s) || "true".equals(s)) {
			renderer.setAutoEnabled(true);
			source.sendFeedback(Component.literal(
					"[FuseTick Render] Auto-refresh ON (watching " + renderer.getTracesDir() + ")."));
			return 1;
		}
		if ("off".equals(s) || "false".equals(s)) {
			renderer.setAutoEnabled(false);
			source.sendFeedback(Component.literal("[FuseTick Render] Auto-refresh OFF."));
			return 1;
		}
		source.sendError(Component.literal("[FuseTick Render] Invalid auto state '" + rawState + "' (expected 'on' or 'off')."));
		return 0;
	}

	private static int executeStatus(FabricClientCommandSource source, TrajectoryRenderer renderer) {
		MultiRenderScene scene = renderer.getCurrentMultiScene();
		if (scene == null || scene.layers().isEmpty()) {
			source.sendFeedback(Component.literal(
					"[FuseTick Render] mode=" + renderer.getMode().cliName()
							+ " | info=" + renderer.getInfoMode().cliName()
							+ " | auto=" + (renderer.isAutoEnabled() ? "on" : "off")
							+ " | loaded=none"));
			return 1;
		}

		String policyLabel = scene.colorPolicy() == ColorPolicy.MONOCHROME_PER_TRACE
				? "multi-monochrome (" + scene.layers().size() + " traces)"
				: "single-cluster-gt";
		source.sendFeedback(Component.literal(
				"[FuseTick Render] mode=" + renderer.getMode().cliName()
						+ " | info=" + renderer.getInfoMode().cliName()
						+ " | auto=" + (renderer.isAutoEnabled() ? "on" : "off")
						+ " | scheme=" + policyLabel
						+ " | totalLines=" + scene.lines().size()));

		for (TraceLayerSummary layer : scene.layers()) {
			MutableComponent line = Component.literal("  ")
					.append(coloredBadge(layer.traceKey(), layer.displayColor()))
					.append(Component.literal(" (" + TrajectoryRenderer.formatColorHex(layer.displayColor())
							+ ", tracks=" + (layer.warheadTrackCount() + layer.propellantTrackCount())
							+ ", explosions=" + layer.explosionCount()
							+ ", runId=" + layer.runId() + ")"));
			source.sendFeedback(line);
		}
		return 1;
	}

	private static MutableComponent coloredBadge(String label, int argbColor) {
		int rgb = argbColor & 0xFFFFFF;
		return Component.literal("● " + label).withStyle(style -> style.withColor(rgb));
	}

	private static CompletableFuture<Suggestions> suggestLoadTargets(
			TrajectoryRenderer renderer,
			SuggestionsBuilder builder
	) {
		String remaining = builder.getRemainingLowerCase();
		try {
			List<String> suggestions = TraceFileResolver.collectLoadSuggestions(
					renderer.getTracesDir(),
					renderer.getSalvosDir(),
					remaining,
					MAX_TRACE_SUGGESTIONS
			);
			for (String s : suggestions) {
				builder.suggest(s);
			}
		} catch (Exception ignored) {
			if ("latest".startsWith(remaining)) {
				builder.suggest("latest");
			}
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestLoadedTraces(
			TrajectoryRenderer renderer,
			SuggestionsBuilder builder
	) {
		String remaining = builder.getRemainingLowerCase();
		for (String key : renderer.getLoadedTraceKeys()) {
			if (remaining.isEmpty() || key.toLowerCase(Locale.ROOT).startsWith(remaining)) {
				builder.suggest(key);
			}
		}
		if (renderer.getLoadedCount() > 1 && "all".startsWith(remaining)) {
			builder.suggest("all");
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestModes(SuggestionsBuilder builder) {
		String remaining = builder.getRemainingLowerCase();
		for (String m : List.of("tick", "axis")) {
			if (m.startsWith(remaining)) {
				builder.suggest(m);
			}
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestInfoModes(SuggestionsBuilder builder) {
		String remaining = builder.getRemainingLowerCase();
		for (String m : List.of("brief", "detail")) {
			if (m.startsWith(remaining)) {
				builder.suggest(m);
			}
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestOnOff(SuggestionsBuilder builder) {
		String remaining = builder.getRemainingLowerCase();
		for (String s : List.of("on", "off")) {
			if (s.startsWith(remaining)) {
				builder.suggest(s);
			}
		}
		return builder.buildFuture();
	}
}
