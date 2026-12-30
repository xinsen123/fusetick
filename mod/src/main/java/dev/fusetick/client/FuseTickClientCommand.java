package dev.fusetick.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.fusetick.config.FuseTickConfig;
import dev.fusetick.render.RenderMode;
import dev.fusetick.render.TraceFileResolver;
import dev.fusetick.render.TrajectoryData.ColorPolicy;
import dev.fusetick.render.TrajectoryData.HudInfoMode;
import dev.fusetick.render.TrajectoryData.MultiRenderScene;
import dev.fusetick.render.TrajectoryData.TraceLayerSummary;
import dev.fusetick.ui.FuseTickChat;
import dev.fusetick.ui.FuseTickChat.OptionChoice;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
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
 *   <li>{@code /ftrender clear | mode [tick|axis] | info [brief|detail] | auto [on|off] | status}: inspect or update settings.</li>
 * </ul>
 */
public final class FuseTickClientCommand {
	private static final int MAX_TRACE_SUGGESTIONS = 40;

	private FuseTickClientCommand() {}

	public static void register(
			CommandDispatcher<FabricClientCommandSource> dispatcher,
			TrajectoryRenderer renderer
	) {
		dispatcher.register(attachRenderSubcommands(ClientCommands.literal("ftrender"), renderer));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> attachRenderSubcommands(
			LiteralArgumentBuilder<FabricClientCommandSource> root,
			TrajectoryRenderer renderer
	) {
		return root
				.executes(ctx -> executeStatus(ctx.getSource(), renderer))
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
						.executes(ctx -> showModeCard(ctx.getSource(), renderer))
						.then(ClientCommands.argument("mode", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestModes(builder))
								.executes(ctx -> executeMode(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "mode")))))
				.then(ClientCommands.literal("info")
						.executes(ctx -> showInfoCard(ctx.getSource(), renderer))
						.then(ClientCommands.argument("verbosity", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestInfoModes(builder))
								.executes(ctx -> executeInfoSet(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "verbosity")))))
				.then(ClientCommands.literal("clear")
						.executes(ctx -> {
							renderer.clear();
							ctx.getSource().sendFeedback(FuseTickChat.renderPrefix()
									.append(Component.literal("Cleared all rendered trajectories.").withStyle(ChatFormatting.GRAY)));
							return 1;
						}))
				.then(ClientCommands.literal("auto")
						.executes(ctx -> showAutoCard(ctx.getSource(), renderer))
						.then(ClientCommands.argument("state", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestOnOff(builder))
								.executes(ctx -> executeAuto(
										ctx.getSource(),
										renderer,
										StringArgumentType.getString(ctx, "state")))))
				.then(ClientCommands.literal("em")
						.executes(ctx -> showEmCard(ctx.getSource(), renderer))
						.then(ClientCommands.argument("state", StringArgumentType.word())
								.suggests((ctx, builder) -> suggestOnOff(builder))
								.executes(ctx -> executeEm(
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

	// --- Carpet-style interactive option cards (parameterless queries) ---

	private static int showAutoCard(FabricClientCommandSource source, TrajectoryRenderer renderer) {
		boolean enabled = renderer.isAutoEnabled();
		boolean isDefault = enabled == FuseTickConfig.DEFAULT_RENDER.auto();
		Component extra = Component.literal("Watching: ").withStyle(ChatFormatting.GRAY)
				.append(Component.literal(renderer.getTracesDir().getFileName().toString()).withStyle(ChatFormatting.WHITE))
				.append(Component.literal(" (persisted)").withStyle(ChatFormatting.DARK_GRAY));
		source.sendFeedback(FuseTickChat.optionCard(
				"render.auto",
				"自动监测新轨迹并刷新 3D 渲染（手动 switch/add 时自动暂停）",
				List.of("render", "auto"),
				enabled ? "on" : "off",
				enabled ? ChatFormatting.GREEN : ChatFormatting.RED,
				isDefault,
				List.of(
						new OptionChoice("on", "/ftrender auto on", "开启自动追踪最新轨迹", enabled),
						new OptionChoice("off", "/ftrender auto off", "关闭自动追踪", !enabled)
				),
				extra
		));
		return 1;
	}

	private static int showModeCard(FabricClientCommandSource source, TrajectoryRenderer renderer) {
		RenderMode current = renderer.getMode();
		boolean isDefault = current == FuseTickConfig.DEFAULT_RENDER.mode();
		source.sendFeedback(FuseTickChat.optionCard(
				"render.mode",
				"3D 轨迹连线绘制模式：tick 按逐刻直线连接，axis 按 X/Y/Z 轴向折线分解",
				List.of("render", "display"),
				current.cliName(),
				ChatFormatting.AQUA,
				isDefault,
				List.of(
						new OptionChoice("tick", "/ftrender mode tick", "逐刻直线模式（默认）", current == RenderMode.TICK),
						new OptionChoice("axis", "/ftrender mode axis", "轴向分解折线模式", current == RenderMode.AXIS)
				),
				null
		));
		return 1;
	}

	private static int showInfoCard(FabricClientCommandSource source, TrajectoryRenderer renderer) {
		HudInfoMode current = renderer.getInfoMode();
		boolean isDefault = current == FuseTickConfig.DEFAULT_RENDER.infoMode();
		String detailHint = current == HudInfoMode.BRIEF
				? "brief: 整数/2位小数（相对 GT、坐标与动量概览）"
				: "detail: 6位完整精度（相对 GT + 世界刻、引信、位移、动量、冲量 dv 与碰撞轴）";
		source.sendFeedback(FuseTickChat.optionCard(
				"render.info",
				"准星悬停 HUD 信息面板的显示详略程度",
				List.of("render", "hud"),
				current.cliName(),
				ChatFormatting.AQUA,
				isDefault,
				List.of(
						new OptionChoice("brief", "/ftrender info brief", "切换到简略模式", current == HudInfoMode.BRIEF),
						new OptionChoice("detail", "/ftrender info detail", "切换到详细模式", current == HudInfoMode.DETAIL)
				),
				Component.literal(detailHint).withStyle(ChatFormatting.DARK_GRAY)
		));
		return 1;
	}

	private static int showEmCard(FabricClientCommandSource source, TrajectoryRenderer renderer) {
		boolean enabled = renderer.isEmLabelsEnabled();
		boolean isDefault = enabled == FuseTickConfig.DEFAULT_RENDER.emLabels();
		source.sendFeedback(FuseTickChat.optionCard(
				"render.em",
				"同刻存在 ≥2 批不同位置爆炸时，在爆心上方浮标 #1 #2 … EM 结算顺序",
				List.of("render", "em"),
				enabled ? "on" : "off",
				enabled ? ChatFormatting.GREEN : ChatFormatting.RED,
				isDefault,
				List.of(
						new OptionChoice("on", "/ftrender em on", "开启爆心 EM 顺序浮标", enabled),
						new OptionChoice("off", "/ftrender em off", "关闭爆心 EM 顺序浮标", !enabled)
				),
				Component.literal("单点齐爆自动隐藏浮标；准星悬停 HUD 始终展示完整 EM 颗序").withStyle(ChatFormatting.DARK_GRAY)
		));
		return 1;
	}

	// --- Mutating commands ---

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
			MutableComponent msg = FuseTickChat.renderPrefix()
					.append(Component.literal("Switched ").withStyle(ChatFormatting.GRAY))
					.append(FuseTickChat.coloredDotBadge(summary.traceKey(), summary.displayColor()))
					.append(Component.literal("  "))
					.append(FuseTickChat.kv("colors", String.valueOf(summary.distinctClusterColorCount()), ChatFormatting.AQUA))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("mode", renderer.getMode().cliName(), ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("tracks", String.valueOf(summary.warheadTrackCount() + summary.propellantTrackCount()), ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("explosions", String.valueOf(summary.explosionCount()), ChatFormatting.GOLD))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("lines", String.valueOf(scene != null ? scene.lines().size() : 0), ChatFormatting.GRAY));
			if (wasAuto && !renderer.isAutoEnabled()) {
				msg.append(Component.literal(" "))
						.append(Component.literal("[auto paused]").withStyle(ChatFormatting.YELLOW));
			}
			source.sendFeedback(msg);
			return 1;
		} catch (Exception e) {
			source.sendError(FuseTickChat.renderError(e.getMessage()));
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
					? "multi (" + count + ")"
					: "single";

			MutableComponent msg = FuseTickChat.renderPrefix()
					.append(Component.literal("Added ").withStyle(ChatFormatting.GRAY))
					.append(FuseTickChat.coloredDotBadge(added.traceKey(), added.displayColor()))
					.append(Component.literal("  "))
					.append(FuseTickChat.kv("scheme", schemeDesc, ChatFormatting.AQUA))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("tracks", String.valueOf(added.warheadTrackCount() + added.propellantTrackCount()), ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("explosions", String.valueOf(added.explosionCount()), ChatFormatting.GOLD));
			if (wasAuto && !renderer.isAutoEnabled()) {
				msg.append(Component.literal(" "))
						.append(Component.literal("[auto paused]").withStyle(ChatFormatting.YELLOW));
			}
			source.sendFeedback(msg);
			return 1;
		} catch (Exception e) {
			source.sendError(FuseTickChat.renderError(e.getMessage()));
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
			source.sendError(FuseTickChat.renderError(
					"No loaded trace matched '" + target + "' (loaded: " + renderer.getLoadedTraceKeys() + ")."));
			return 0;
		}
		if ("all".equals(removed) || renderer.getLoadedCount() == 0) {
			source.sendFeedback(FuseTickChat.renderPrefix()
					.append(Component.literal("Deleted ").withStyle(ChatFormatting.GRAY))
					.append(Component.literal(removed).withStyle(ChatFormatting.YELLOW))
					.append(Component.literal(" — no traces remaining.").withStyle(ChatFormatting.DARK_GRAY)));
			return 1;
		}

		MultiRenderScene scene = renderer.getCurrentMultiScene();
		String policyNote = (scene != null && scene.colorPolicy() == ColorPolicy.BY_CLUSTER_GT)
				? "1 left → reverted to spawn-GT colors"
				: renderer.getLoadedCount() + " traces remaining";
		source.sendFeedback(FuseTickChat.renderPrefix()
				.append(Component.literal("Deleted ").withStyle(ChatFormatting.GRAY))
				.append(Component.literal(removed).withStyle(ChatFormatting.YELLOW))
				.append(Component.literal(" (" + policyNote + ")").withStyle(ChatFormatting.DARK_GRAY)));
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
			MutableComponent msg = FuseTickChat.renderPrefix()
					.append(Component.literal("render.mode ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
					.append(Component.literal(newMode.cliName()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
			if (scene != null && !scene.layers().isEmpty()) {
				msg.append(Component.literal("  "))
						.append(FuseTickChat.kv("loaded", String.valueOf(scene.layers().size()), ChatFormatting.WHITE))
						.append(FuseTickChat.sep())
						.append(FuseTickChat.kv("lines", String.valueOf(scene.lines().size()), ChatFormatting.GRAY));
			}
			source.sendFeedback(msg);
			return 1;
		} catch (Exception e) {
			source.sendError(FuseTickChat.renderError(e.getMessage()));
			return 0;
		}
	}

	private static int executeInfoSet(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String rawVerbosity
	) {
		try {
			HudInfoMode updated = renderer.setInfoMode(HudInfoMode.parseStrict(rawVerbosity));
			String desc = updated == HudInfoMode.BRIEF
					? "整数/最多 2 位小数"
					: "6 位完整精度 + 冲量 dv 与碰撞轴";
			source.sendFeedback(FuseTickChat.renderPrefix()
					.append(Component.literal("render.info ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
					.append(Component.literal(updated.cliName()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
					.append(Component.literal(" (" + desc + ")").withStyle(ChatFormatting.GRAY)));
			return 1;
		} catch (Exception e) {
			source.sendError(FuseTickChat.renderError(e.getMessage()));
			return 0;
		}
	}

	private static int executeAuto(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String rawState
	) {
		String s = rawState == null ? "" : rawState.trim().toLowerCase(Locale.ROOT);
		if ("on".equals(s) || "true".equals(s)) {
			renderer.setAutoEnabled(true);
			source.sendFeedback(FuseTickChat.renderPrefix()
					.append(Component.literal("render.auto ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
					.append(FuseTickChat.stateValue("on", true))
					.append(Component.literal("  watching " + renderer.getTracesDir().getFileName()).withStyle(ChatFormatting.GRAY)));
			return 1;
		}
		if ("off".equals(s) || "false".equals(s)) {
			renderer.setAutoEnabled(false);
			source.sendFeedback(FuseTickChat.renderPrefix()
					.append(Component.literal("render.auto ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
					.append(FuseTickChat.stateValue("off", false)));
			return 1;
		}
		source.sendError(FuseTickChat.renderError("Invalid auto state '" + rawState + "' (expected 'on' or 'off')."));
		return 0;
	}

	private static int executeEm(
			FabricClientCommandSource source,
			TrajectoryRenderer renderer,
			String rawState
	) {
		String s = rawState == null ? "" : rawState.trim().toLowerCase(Locale.ROOT);
		if ("on".equals(s) || "true".equals(s)) {
			renderer.setEmLabelsEnabled(true);
			source.sendFeedback(FuseTickChat.renderPrefix()
					.append(Component.literal("render.em ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
					.append(FuseTickChat.stateValue("on", true)));
			return 1;
		}
		if ("off".equals(s) || "false".equals(s)) {
			renderer.setEmLabelsEnabled(false);
			source.sendFeedback(FuseTickChat.renderPrefix()
					.append(Component.literal("render.em ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
					.append(FuseTickChat.stateValue("off", false)));
			return 1;
		}
		source.sendError(FuseTickChat.renderError("Invalid em state '" + rawState + "' (expected 'on' or 'off')."));
		return 0;
	}

	private static int executeStatus(FabricClientCommandSource source, TrajectoryRenderer renderer) {
		MultiRenderScene scene = renderer.getCurrentMultiScene();
		boolean auto = renderer.isAutoEnabled();
		boolean em = renderer.isEmLabelsEnabled();
		RenderMode mode = renderer.getMode();
		HudInfoMode info = renderer.getInfoMode();

		MutableComponent panel = Component.empty();
		panel.append(Component.literal("FuseTick Render").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
				.append(Component.literal("  [settings persisted]").withStyle(ChatFormatting.DARK_GRAY));

		// Settings row with clickable inspection shortcuts
		panel.append(Component.literal("\n"))
				.append(Component.literal("Settings: ").withStyle(ChatFormatting.GRAY))
				.append(FuseTickChat.runButton("mode=" + mode.cliName(), "/ftrender mode", "点击查看或切换连线模式", ChatFormatting.AQUA))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.runButton("info=" + info.cliName(), "/ftrender info", "点击查看或切换 HUD 详略", ChatFormatting.AQUA))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.runButton("auto=" + (auto ? "on" : "off"), "/ftrender auto", "点击查看或切换自动刷新",
						auto ? ChatFormatting.GREEN : ChatFormatting.RED))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.runButton("em=" + (em ? "on" : "off"), "/ftrender em", "点击查看或切换爆心 EM 顺序浮标",
						em ? ChatFormatting.GREEN : ChatFormatting.RED));

		if (scene == null || scene.layers().isEmpty()) {
			panel.append(Component.literal("\n"))
					.append(Component.literal("Loaded: ").withStyle(ChatFormatting.GRAY))
					.append(Component.literal("none").withStyle(ChatFormatting.DARK_GRAY));
			source.sendFeedback(panel);
			return 1;
		}

		String policyLabel = scene.colorPolicy() == ColorPolicy.MONOCHROME_PER_TRACE
				? "multi-monochrome (" + scene.layers().size() + ")"
				: "single-spawn-gt";
		panel.append(Component.literal("\n"))
				.append(Component.literal("Scene: ").withStyle(ChatFormatting.GRAY))
				.append(Component.literal(policyLabel).withStyle(ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("lines", String.valueOf(scene.lines().size()), ChatFormatting.GRAY))
				.append(Component.literal("  "))
				.append(FuseTickChat.runButton("[Clear All]", "/ftrender clear", "清空当前全部 3D 轨迹", ChatFormatting.RED));

		for (TraceLayerSummary layer : scene.layers()) {
			panel.append(Component.literal("\n  "))
					.append(FuseTickChat.coloredDotBadge(layer.traceKey(), layer.displayColor()))
					.append(Component.literal("  "))
					.append(FuseTickChat.kv("tracks", String.valueOf(layer.warheadTrackCount() + layer.propellantTrackCount()), ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("explosions", String.valueOf(layer.explosionCount()), ChatFormatting.GOLD))
					.append(Component.literal(" "))
					.append(FuseTickChat.runButton("[×]", "/ftrender delete " + layer.traceKey(),
							"移除轨迹 " + layer.traceKey(), ChatFormatting.RED));
		}
		source.sendFeedback(panel);
		return 1;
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
