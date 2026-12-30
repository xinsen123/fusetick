package dev.fusetick.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.fusetick.FuseTickMod;
import dev.fusetick.bridge.LocalHttpBridge;
import dev.fusetick.config.FuseTickConfig;
import dev.fusetick.sim.BlockScanner;
import dev.fusetick.sim.RegionSnapshotManager;
import dev.fusetick.sim.SalvoPresetStore;
import dev.fusetick.sim.SalvoSimulator;
import dev.fusetick.tnt.TntManipulator;
import dev.fusetick.trace.AutoCaptureController;
import dev.fusetick.trace.TraceManager;
import dev.fusetick.trace.TraceMode;
import dev.fusetick.trace.TraceSession;
import dev.fusetick.trace.TraceSummary;
import dev.fusetick.ui.FuseTickChat;
import dev.fusetick.ui.FuseTickChat.OptionChoice;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

public final class FuseTickCommand {
	private FuseTickCommand() {}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("fusetick")
				.executes(ctx -> reportOverview(ctx.getSource()))
				.then(Commands.literal("status").executes(ctx -> reportOverview(ctx.getSource())))
				.then(Commands.literal("trace")
						.executes(ctx -> reportTraceStatus(ctx.getSource()))
						.then(Commands.literal("start")
								.requires(FuseTickCommand::isGameMaster)
								.executes(ctx -> startTrace(ctx.getSource(), "manual", TraceMode.CLUSTERED))
								.then(Commands.argument("name", StringArgumentType.word())
										.executes(ctx -> startTrace(ctx.getSource(), StringArgumentType.getString(ctx, "name"), TraceMode.CLUSTERED))
										.then(Commands.argument("mode", StringArgumentType.word())
												.suggests((ctx, builder) -> suggestStrings(List.of("clustered", "full"), builder))
												.executes(ctx -> startTrace(
														ctx.getSource(),
														StringArgumentType.getString(ctx, "name"),
														TraceMode.parseOrDefault(StringArgumentType.getString(ctx, "mode")))))))
						.then(Commands.literal("stop")
								.requires(FuseTickCommand::isGameMaster)
								.executes(ctx -> stopTrace(ctx.getSource())))
						.then(Commands.literal("status").executes(ctx -> reportTraceStatus(ctx.getSource())))
						.then(Commands.literal("auto")
								.executes(ctx -> showAutoCaptureCard(ctx.getSource()))
								.then(Commands.literal("on")
										.requires(FuseTickCommand::isGameMaster)
										.executes(ctx -> setAutoCapture(ctx.getSource(), true)))
								.then(Commands.literal("off")
										.requires(FuseTickCommand::isGameMaster)
										.executes(ctx -> setAutoCapture(ctx.getSource(), false)))
								.then(Commands.literal("config")
										.executes(ctx -> showAutoCaptureConfigCard(ctx.getSource()))
										.then(Commands.argument("maxKeep", IntegerArgumentType.integer(1, 100))
												.requires(FuseTickCommand::isGameMaster)
												.then(Commands.argument("waveGapGt", IntegerArgumentType.integer(1, 1200))
														.then(Commands.argument("maxDurationGt", IntegerArgumentType.integer(20, 12000))
																.executes(ctx -> configureAutoCapture(
																		ctx.getSource(),
																		IntegerArgumentType.getInteger(ctx, "maxKeep"),
																		IntegerArgumentType.getInteger(ctx, "waveGapGt"),
																		IntegerArgumentType.getInteger(ctx, "maxDurationGt"),
																		null))
																.then(Commands.argument("quietPreGt", IntegerArgumentType.integer(0, 1200))
																		.executes(ctx -> configureAutoCapture(
																				ctx.getSource(),
																				IntegerArgumentType.getInteger(ctx, "maxKeep"),
																				IntegerArgumentType.getInteger(ctx, "waveGapGt"),
																				IntegerArgumentType.getInteger(ctx, "maxDurationGt"),
																				IntegerArgumentType.getInteger(ctx, "quietPreGt"))))))))))
				.then(Commands.literal("snapshot")
						.then(Commands.literal("save")
								.requires(FuseTickCommand::isGameMaster)
								.then(Commands.argument("name", StringArgumentType.word())
										.then(Commands.argument("from", BlockPosArgument.blockPos())
												.then(Commands.argument("to", BlockPosArgument.blockPos())
														.executes(ctx -> {
															String name = StringArgumentType.getString(ctx, "name");
															BlockPos from = BlockPosArgument.getBlockPos(ctx, "from");
															BlockPos to = BlockPosArgument.getBlockPos(ctx, "to");
															ServerLevel level = ctx.getSource().getLevel();
															try {
																RegionSnapshotManager.SnapshotInfo info = FuseTickMod.getSnapshotManager().save(
																		level, name,
																		new int[]{from.getX(), from.getY(), from.getZ()},
																		new int[]{to.getX(), to.getY(), to.getZ()});
																ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
																		.append(Component.literal("Saved snapshot ").withStyle(ChatFormatting.GRAY))
																		.append(Component.literal(info.name()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
																		.append(Component.literal("  "))
																		.append(FuseTickChat.kv("blocks", String.valueOf(info.blockCount()), ChatFormatting.WHITE))
																		.append(FuseTickChat.sep())
																		.append(FuseTickChat.kv("blockEntities", String.valueOf(info.blockEntityCount()), ChatFormatting.GRAY)), false);
																return 1;
															} catch (Exception e) {
																ctx.getSource().sendFailure(FuseTickChat.error(e.getMessage()));
																return 0;
															}
														})))))
						.then(Commands.literal("restore")
								.requires(FuseTickCommand::isGameMaster)
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSnapshots(builder))
										.executes(ctx -> {
											String name = StringArgumentType.getString(ctx, "name");
											try {
												RegionSnapshotManager.RestoreResult res = FuseTickMod.getSnapshotManager()
														.restore(ctx.getSource().getServer(), name, true);
												ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
														.append(Component.literal("Restored ").withStyle(ChatFormatting.GREEN))
														.append(Component.literal(res.name()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
														.append(Component.literal("  "))
														.append(FuseTickChat.kv("blocks", String.valueOf(res.blocksRestored()), ChatFormatting.WHITE))
														.append(FuseTickChat.sep())
														.append(FuseTickChat.kv("tntCleared", String.valueOf(res.tntCleared()), ChatFormatting.GOLD)), false);
												return 1;
											} catch (Exception e) {
												ctx.getSource().sendFailure(FuseTickChat.error(e.getMessage()));
												return 0;
											}
										})))
						.then(Commands.literal("delete")
								.requires(FuseTickCommand::isGameMaster)
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSnapshotsWithAll(builder))
										.executes(ctx -> {
											String name = StringArgumentType.getString(ctx, "name");
											RegionSnapshotManager sm = FuseTickMod.getSnapshotManager();
											if ("all".equalsIgnoreCase(name)) {
												int count = sm.clear();
												ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
														.append(Component.literal("Cleared all snapshots ").withStyle(ChatFormatting.GRAY))
														.append(Component.literal("(" + count + " removed)").withStyle(ChatFormatting.YELLOW)), false);
												return 1;
											}
											if (sm.delete(name)) {
												ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
														.append(Component.literal("Deleted snapshot ").withStyle(ChatFormatting.GRAY))
														.append(Component.literal(name).withStyle(ChatFormatting.YELLOW))
														.append(Component.literal(" (" + sm.list().size() + " remaining)").withStyle(ChatFormatting.DARK_GRAY)), false);
												return 1;
											}
											ctx.getSource().sendFailure(FuseTickChat.error("Snapshot not found: " + name));
											return 0;
										})))
						.then(Commands.literal("list").executes(ctx -> {
							var list = FuseTickMod.getSnapshotManager().list();
							ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
									.append(Component.literal("Snapshots (" + list.size() + "): ").withStyle(ChatFormatting.GRAY))
									.append(Component.literal(list.stream().map(RegionSnapshotManager.SnapshotInfo::name).toList().toString())
											.withStyle(ChatFormatting.AQUA)), false);
							return 1;
						})))
				.then(Commands.literal("salvo")
						.then(Commands.literal("delete")
								.requires(FuseTickCommand::isGameMaster)
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSalvoPresetsWithAll(builder))
										.executes(ctx -> {
											SalvoPresetStore store = FuseTickMod.getPresetStore();
											if (store == null) {
												ctx.getSource().sendFailure(FuseTickChat.error("SalvoPresetStore not initialized."));
												return 0;
											}
											String name = StringArgumentType.getString(ctx, "name");
											try {
												if ("all".equalsIgnoreCase(name)) {
													int count = store.clear();
													ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
															.append(Component.literal("Cleared all salvo presets ").withStyle(ChatFormatting.GRAY))
															.append(Component.literal("(" + count + " removed)").withStyle(ChatFormatting.YELLOW)), false);
													return 1;
												}
												if (store.delete(name)) {
													ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
															.append(Component.literal("Deleted salvo preset ").withStyle(ChatFormatting.GRAY))
															.append(Component.literal(name).withStyle(ChatFormatting.YELLOW)), false);
													return 1;
												}
												ctx.getSource().sendFailure(FuseTickChat.error("Salvo preset not found: " + name));
												return 0;
											} catch (Exception e) {
												ctx.getSource().sendFailure(FuseTickChat.error(e.getMessage()));
												return 0;
											}
										})))
						.then(Commands.literal("list").executes(ctx -> {
							SalvoPresetStore store = FuseTickMod.getPresetStore();
							if (store == null) {
								ctx.getSource().sendFailure(FuseTickChat.error("SalvoPresetStore not initialized."));
								return 0;
							}
							try {
								var names = store.list();
								ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
										.append(Component.literal("Salvo presets (" + names.size() + "): ").withStyle(ChatFormatting.GRAY))
										.append(Component.literal(names.toString()).withStyle(ChatFormatting.AQUA)), false);
								return 1;
							} catch (Exception e) {
								ctx.getSource().sendFailure(FuseTickChat.error(e.getMessage()));
								return 0;
							}
						}))
						.then(Commands.literal("run")
								.requires(FuseTickCommand::isGameMaster)
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSalvoPresets(builder))
										.executes(ctx -> runSalvoPreset(ctx.getSource(), StringArgumentType.getString(ctx, "name"), "realtime"))
										.then(Commands.argument("stepMode", StringArgumentType.word())
												.suggests((ctx, builder) -> suggestStrings(List.of("realtime", "sprint"), builder))
												.executes(ctx -> runSalvoPreset(
														ctx.getSource(),
														StringArgumentType.getString(ctx, "name"),
														StringArgumentType.getString(ctx, "stepMode")))))))
				.then(Commands.literal("scan")
						.then(Commands.argument("from", BlockPosArgument.blockPos())
								.then(Commands.argument("to", BlockPosArgument.blockPos())
										.executes(ctx -> {
											BlockPos from = BlockPosArgument.getBlockPos(ctx, "from");
											BlockPos to = BlockPosArgument.getBlockPos(ctx, "to");
											try {
												BlockScanner.ScanResult res = BlockScanner.scan(
														ctx.getSource().getLevel(),
														new int[]{from.getX(), from.getY(), from.getZ()},
														new int[]{to.getX(), to.getY(), to.getZ()},
														false);
												ctx.getSource().sendSuccess(() -> FuseTickChat.prefix()
														.append(Component.literal("Scanned ").withStyle(ChatFormatting.GRAY))
														.append(Component.literal(res.volume() + " blocks").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
														.append(Component.literal("  "))
														.append(FuseTickChat.kv("non-air", String.valueOf(res.returnedCount()), ChatFormatting.AQUA))
														.append(FuseTickChat.sep())
														.append(FuseTickChat.kv("air", String.valueOf(res.airCount()), ChatFormatting.DARK_GRAY)), false);
												return 1;
											} catch (Exception e) {
												ctx.getSource().sendFailure(FuseTickChat.error(e.getMessage()));
												return 0;
											}
										}))))
				.then(Commands.literal("spawn")
						.requires(FuseTickCommand::isGameMaster)
						.executes(ctx -> executeSpawnTnt(
								ctx.getSource(),
								1,
								ctx.getSource().getPosition(),
								0.0, 0.0, 0.0,
								TntManipulator.DEFAULT_FUSE))
						.then(Commands.argument("count", IntegerArgumentType.integer(TntManipulator.MIN_COUNT, TntManipulator.MAX_COUNT))
								.executes(ctx -> executeSpawnTnt(
										ctx.getSource(),
										IntegerArgumentType.getInteger(ctx, "count"),
										ctx.getSource().getPosition(),
										0.0, 0.0, 0.0,
										TntManipulator.DEFAULT_FUSE))
								.then(Commands.argument("pos", Vec3Argument.vec3(false))
										.executes(ctx -> executeSpawnTnt(
												ctx.getSource(),
												IntegerArgumentType.getInteger(ctx, "count"),
												Vec3Argument.getVec3(ctx, "pos"),
												0.0, 0.0, 0.0,
												TntManipulator.DEFAULT_FUSE))
										.then(Commands.argument("vx", DoubleArgumentType.doubleArg(-TntManipulator.MAX_VELOCITY, TntManipulator.MAX_VELOCITY))
												.then(Commands.argument("vy", DoubleArgumentType.doubleArg(-TntManipulator.MAX_VELOCITY, TntManipulator.MAX_VELOCITY))
														.then(Commands.argument("vz", DoubleArgumentType.doubleArg(-TntManipulator.MAX_VELOCITY, TntManipulator.MAX_VELOCITY))
																.executes(ctx -> executeSpawnTnt(
																		ctx.getSource(),
																		IntegerArgumentType.getInteger(ctx, "count"),
																		Vec3Argument.getVec3(ctx, "pos"),
																		DoubleArgumentType.getDouble(ctx, "vx"),
																		DoubleArgumentType.getDouble(ctx, "vy"),
																		DoubleArgumentType.getDouble(ctx, "vz"),
																		TntManipulator.DEFAULT_FUSE))
																.then(Commands.argument("fuse", IntegerArgumentType.integer(TntManipulator.MIN_FUSE, TntManipulator.MAX_FUSE))
																		.executes(ctx -> executeSpawnTnt(
																				ctx.getSource(),
																				IntegerArgumentType.getInteger(ctx, "count"),
																				Vec3Argument.getVec3(ctx, "pos"),
																				DoubleArgumentType.getDouble(ctx, "vx"),
																				DoubleArgumentType.getDouble(ctx, "vy"),
																				DoubleArgumentType.getDouble(ctx, "vz"),
																				IntegerArgumentType.getInteger(ctx, "fuse"))))))))))
		);
	}

	private static boolean isGameMaster(CommandSourceStack source) {
		return source != null && source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	private static int executeSpawnTnt(
			CommandSourceStack source,
			int count,
			Vec3 pos,
			double vx, double vy, double vz,
			int fuse
	) {
		try {
			List<PrimedTnt> spawned = TntManipulator.spawnTnts(
					source.getLevel(),
					count,
					pos.x, pos.y, pos.z,
					vx, vy, vz,
					fuse
			);
			source.sendSuccess(() -> FuseTickChat.prefix()
					.append(Component.literal("Spawned ").withStyle(ChatFormatting.GREEN))
					.append(Component.literal("TNT ×" + spawned.size()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
					.append(Component.literal("  "))
					.append(FuseTickChat.kv("pos", String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", pos.x, pos.y, pos.z), ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("vel", String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", vx, vy, vz), ChatFormatting.YELLOW))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("fuse", String.valueOf(fuse), ChatFormatting.GOLD)), false);
			return spawned.size();
		} catch (Exception e) {
			source.sendFailure(FuseTickChat.error(e.getMessage()));
			return 0;
		}
	}

	private static int reportOverview(CommandSourceStack source) {
		LocalHttpBridge bridge = FuseTickMod.getBridge();
		TraceManager tm = FuseTickMod.getTraceManager();
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		RegionSnapshotManager sm = FuseTickMod.getSnapshotManager();

		boolean bridgeUp = bridge != null && bridge.isRunning();
		TraceSession active = tm != null ? tm.getActive() : null;
		int snapCount = sm != null ? sm.list().size() : 0;
		boolean autoOn = auto != null && auto.isEnabled();

		MutableComponent panel = Component.empty();
		panel.append(Component.literal("FuseTick Status").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
				.append(Component.literal("\n"))
				.append(FuseTickChat.kv("bridge", bridgeUp ? "127.0.0.1:" + bridge.getPort() : "stopped",
						bridgeUp ? ChatFormatting.GREEN : ChatFormatting.RED))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("trace", active != null ? active.getRunId() : "idle",
						active != null ? ChatFormatting.YELLOW : ChatFormatting.GRAY))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("snapshots", String.valueOf(snapCount), ChatFormatting.AQUA))
				.append(Component.literal("\n"))
				.append(Component.literal("Quick: ").withStyle(ChatFormatting.GRAY))
				.append(FuseTickChat.runButton("[trace.auto: " + (autoOn ? "on" : "off") + "]",
						"/fusetick trace auto", "点击查看或切换成品炮自动抓拍", autoOn ? ChatFormatting.GREEN : ChatFormatting.RED))
				.append(Component.literal(" "))
				.append(FuseTickChat.runButton("[Render Status]", "/ftrender status", "查看 3D 渲染状态与设置", ChatFormatting.AQUA));
		source.sendSuccess(() -> panel, false);
		return 1;
	}

	private static int showAutoCaptureCard(CommandSourceStack source) {
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		if (auto == null) {
			source.sendFailure(FuseTickChat.error("AutoCaptureController not initialized."));
			return 0;
		}
		AutoCaptureController.Config cfg = auto.getConfig();
		boolean enabled = cfg.enabled();
		boolean isDefault = enabled == FuseTickConfig.DEFAULT_AUTO_CAPTURE.enabled();
		String runtimeState = auto.getState().name().toLowerCase(Locale.ROOT);

		MutableComponent extra = Component.literal("State: ").withStyle(ChatFormatting.GRAY)
				.append(Component.literal(runtimeState).withStyle(
						auto.getState() == AutoCaptureController.State.RECORDING ? ChatFormatting.YELLOW
								: (enabled ? ChatFormatting.AQUA : ChatFormatting.DARK_GRAY)))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("keep", String.valueOf(cfg.maxKeep()), ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("gap", cfg.waveGapGt() + "gt", ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("max", cfg.maxDurationGt() + "gt", ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("quietPre", cfg.quietPreGt() + "gt", ChatFormatting.WHITE))
				.append(Component.literal(" "))
				.append(FuseTickChat.runButton("[Config]", "/fusetick trace auto config", "查看并修改自动抓拍参数", ChatFormatting.AQUA));

		source.sendSuccess(() -> FuseTickChat.optionCard(
				"trace.auto",
				"自动监测成品炮开炮并录制轨迹，按时间窗合并同发波次并滚动保留最近 N 次",
				List.of("trace", "auto"),
				enabled ? "on" : "off",
				enabled ? ChatFormatting.GREEN : ChatFormatting.RED,
				isDefault,
				List.of(
						new OptionChoice("on", "/fusetick trace auto on", "开启成品炮自动抓拍（ARMED）", enabled),
						new OptionChoice("off", "/fusetick trace auto off", "关闭自动抓拍", !enabled)
				),
				extra
		), false);
		return 1;
	}

	private static int showAutoCaptureConfigCard(CommandSourceStack source) {
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		if (auto == null) {
			source.sendFailure(FuseTickChat.error("AutoCaptureController not initialized."));
			return 0;
		}
		AutoCaptureController.Config cfg = auto.getConfig();
		FuseTickConfig.AutoCaptureSettings def = FuseTickConfig.DEFAULT_AUTO_CAPTURE;
		boolean isDefault = cfg.maxKeep() == def.maxKeep()
				&& cfg.waveGapGt() == def.waveGapGt()
				&& cfg.maxDurationGt() == def.maxDurationGt()
				&& cfg.quietPreGt() == def.quietPreGt();

		String suggestCmd = "/fusetick trace auto config "
				+ cfg.maxKeep() + " " + cfg.waveGapGt() + " " + cfg.maxDurationGt() + " " + cfg.quietPreGt();

		MutableComponent panel = Component.empty();
		panel.append(Component.literal("trace.auto.config").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
				.append(Component.literal("\n"))
				.append(Component.literal("成品炮自动抓拍窗口与滚动保留参数（持久化保存）").withStyle(ChatFormatting.GRAY))
				.append(Component.literal("\n"))
				.append(Component.literal("Tags: ").withStyle(ChatFormatting.GRAY))
				.append(Component.literal("[trace]").withStyle(ChatFormatting.AQUA))
				.append(Component.literal(", ").withStyle(ChatFormatting.GRAY))
				.append(Component.literal("[auto]").withStyle(ChatFormatting.AQUA))
				.append(Component.literal("\n"))
				.append(Component.literal("Current: ").withStyle(ChatFormatting.GRAY))
				.append(FuseTickChat.kv("keep", String.valueOf(cfg.maxKeep()), ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("gap", cfg.waveGapGt() + "gt", ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("max", cfg.maxDurationGt() + "gt", ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("quietPre", cfg.quietPreGt() + "gt", ChatFormatting.WHITE))
				.append(Component.literal(isDefault ? " (default)" : " (modified)")
						.withStyle(isDefault ? ChatFormatting.DARK_GRAY : ChatFormatting.GREEN))
				.append(Component.literal("\n"))
				.append(Component.literal("Action: ").withStyle(ChatFormatting.GRAY))
				.append(FuseTickChat.suggestButton("[Edit Params]", suggestCmd, "点击在聊天栏填入当前参数以便修改", ChatFormatting.YELLOW));
		source.sendSuccess(() -> panel, false);
		return 1;
	}

	private static int stopTrace(CommandSourceStack source) {
		TraceManager tm = FuseTickMod.getTraceManager();
		if (tm == null) {
			source.sendFailure(FuseTickChat.error("TraceManager not initialized."));
			return 0;
		}
		TraceSummary summary = tm.stopSession(source.getLevel().getGameTime());
		if (summary == null) {
			source.sendFailure(FuseTickChat.error("No active trace session."));
			return 0;
		}
		source.sendSuccess(() -> FuseTickChat.prefix()
				.append(Component.literal("Stopped trace ").withStyle(ChatFormatting.GREEN))
				.append(Component.literal(summary.runId).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
				.append(Component.literal("  "))
				.append(FuseTickChat.kv("mode", summary.mode, ChatFormatting.AQUA))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("clusters", String.valueOf(summary.clusters.size()), ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("explosions", String.valueOf(summary.explosionCount), ChatFormatting.GOLD))
				.append(Component.literal(" "))
				.append(FuseTickChat.runButton("[Render]", "/ftrender switch " + summary.runId, "点击立即在 3D 视图中渲染", ChatFormatting.AQUA)), false);
		return 1;
	}

	private static int runSalvoPreset(CommandSourceStack source, String name, String stepMode) {
		SalvoPresetStore store = FuseTickMod.getPresetStore();
		SalvoSimulator sim = FuseTickMod.getSalvoSimulator();
		if (store == null || sim == null) {
			source.sendFailure(FuseTickChat.error("Salvo simulator not initialized."));
			return 0;
		}
		try {
			SalvoSimulator.SalvoRequest req = store.load(name);
			sim.startFromMainThread(
					source.getServer(),
					req,
					stepMode,
					summary -> source.sendSuccess(() -> FuseTickChat.prefix()
							.append(Component.literal("Salvo ").withStyle(ChatFormatting.GREEN))
							.append(Component.literal(name).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
							.append(Component.literal(" done  ").withStyle(ChatFormatting.GRAY))
							.append(FuseTickChat.kv("clusters", String.valueOf(summary.clusters.size()), ChatFormatting.WHITE))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("explosions", String.valueOf(summary.explosionCount), ChatFormatting.GOLD))
							.append(Component.literal(" "))
							.append(FuseTickChat.runButton("[Render]", "/ftrender switch " + summary.runId, "点击渲染本次齐射轨迹", ChatFormatting.AQUA)), false),
					err -> source.sendFailure(FuseTickChat.error("Salvo '" + name + "' failed: " + err))
			);
			source.sendSuccess(() -> FuseTickChat.prefix()
					.append(Component.literal("Firing salvo ").withStyle(ChatFormatting.GRAY))
					.append(Component.literal(name).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
					.append(Component.literal(" (" + stepMode + ")...").withStyle(ChatFormatting.DARK_GRAY)), false);
			return 1;
		} catch (Exception e) {
			source.sendFailure(FuseTickChat.error(e.getMessage()));
			return 0;
		}
	}

	private static int startTrace(CommandSourceStack source, String name, TraceMode mode) {
		TraceManager tm = FuseTickMod.getTraceManager();
		if (tm == null) {
			source.sendFailure(FuseTickChat.error("TraceManager not initialized."));
			return 0;
		}
		try {
			TraceSession session = tm.startSession(name, mode, source.getLevel().getGameTime(), false);
			source.sendSuccess(() -> FuseTickChat.prefix()
					.append(Component.literal("Started trace ").withStyle(ChatFormatting.GREEN))
					.append(Component.literal(session.getRunId()).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("  "))
					.append(FuseTickChat.kv("mode", session.getMode().name().toLowerCase(Locale.ROOT), ChatFormatting.AQUA))
					.append(Component.literal(" "))
					.append(FuseTickChat.runButton("[Stop]", "/fusetick trace stop", "点击停止录制并保存轨迹", ChatFormatting.RED)), false);
			return 1;
		} catch (Exception e) {
			source.sendFailure(FuseTickChat.error(e.getMessage()));
			return 0;
		}
	}

	private static int setAutoCapture(CommandSourceStack source, boolean targetState) {
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		if (auto == null) {
			source.sendFailure(FuseTickChat.error("AutoCaptureController not initialized."));
			return 0;
		}
		AutoCaptureController.Config cfg = auto.setEnabled(targetState, source.getLevel().getGameTime());
		source.sendSuccess(() -> FuseTickChat.prefix()
				.append(Component.literal("trace.auto ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
				.append(Component.literal("→ ").withStyle(ChatFormatting.DARK_GRAY))
				.append(FuseTickChat.stateValue(cfg.enabled() ? "on (armed)" : "off", cfg.enabled()))
				.append(Component.literal("  "))
				.append(FuseTickChat.kv("keep", String.valueOf(cfg.maxKeep()), ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("gap", cfg.waveGapGt() + "gt", ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("max", cfg.maxDurationGt() + "gt", ChatFormatting.WHITE)), false);
		return 1;
	}

	private static int configureAutoCapture(
			CommandSourceStack source,
			int maxKeep,
			int waveGapGt,
			int maxDurationGt,
			Integer quietPreGt
	) {
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		if (auto == null) {
			source.sendFailure(FuseTickChat.error("AutoCaptureController not initialized."));
			return 0;
		}
		try {
			AutoCaptureController.Config cfg = auto.configure(maxKeep, waveGapGt, maxDurationGt, quietPreGt);
			source.sendSuccess(() -> FuseTickChat.prefix()
					.append(Component.literal("trace.auto.config ").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("updated  ").withStyle(ChatFormatting.GREEN))
					.append(FuseTickChat.kv("keep", String.valueOf(cfg.maxKeep()), ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("gap", cfg.waveGapGt() + "gt", ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("max", cfg.maxDurationGt() + "gt", ChatFormatting.WHITE))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("quietPre", cfg.quietPreGt() + "gt", ChatFormatting.WHITE)), false);
			return 1;
		} catch (Exception e) {
			source.sendFailure(FuseTickChat.error(e.getMessage()));
			return 0;
		}
	}

	private static int reportTraceStatus(CommandSourceStack source) {
		TraceManager tm = FuseTickMod.getTraceManager();
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		TraceSession active = tm != null ? tm.getActive() : null;
		String activeDesc = active != null ? active.getRunId() + " (liveTNT=" + active.getLiveEntityCount() + ")" : "idle";
		if (auto == null) {
			source.sendSuccess(() -> FuseTickChat.prefix()
					.append(FuseTickChat.kv("active", activeDesc, active != null ? ChatFormatting.YELLOW : ChatFormatting.GRAY))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("auto", "unavailable", ChatFormatting.DARK_GRAY)), false);
			return 1;
		}
		AutoCaptureController.Config cfg = auto.getConfig();
		source.sendSuccess(() -> FuseTickChat.prefix()
				.append(FuseTickChat.kv("active", activeDesc, active != null ? ChatFormatting.YELLOW : ChatFormatting.GRAY))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.runButton("auto=" + auto.getState().name().toLowerCase(Locale.ROOT),
						"/fusetick trace auto", "点击查看或切换自动抓拍",
						cfg.enabled() ? ChatFormatting.GREEN : ChatFormatting.RED))
				.append(Component.literal("  "))
				.append(FuseTickChat.kv("keep", String.valueOf(cfg.maxKeep()), ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("gap", cfg.waveGapGt() + "gt", ChatFormatting.WHITE))
				.append(FuseTickChat.sep())
				.append(FuseTickChat.kv("max", cfg.maxDurationGt() + "gt", ChatFormatting.WHITE)), false);
		return 1;
	}

	private static CompletableFuture<Suggestions> suggestSalvoPresets(SuggestionsBuilder builder) {
		SalvoPresetStore store = FuseTickMod.getPresetStore();
		if (store != null) {
			try {
				return suggestStrings(store.list(), builder);
			} catch (Exception ignored) {
			}
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestSalvoPresetsWithAll(SuggestionsBuilder builder) {
		SalvoPresetStore store = FuseTickMod.getPresetStore();
		if (store != null) {
			try {
				List<String> names = new java.util.ArrayList<>(store.list());
				if (names.size() > 1) {
					names.add("all");
				}
				return suggestStrings(names, builder);
			} catch (Exception ignored) {
			}
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestSnapshots(SuggestionsBuilder builder) {
		RegionSnapshotManager sm = FuseTickMod.getSnapshotManager();
		if (sm != null) {
			List<String> names = sm.list().stream()
					.map(RegionSnapshotManager.SnapshotInfo::name)
					.toList();
			return suggestStrings(names, builder);
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestSnapshotsWithAll(SuggestionsBuilder builder) {
		RegionSnapshotManager sm = FuseTickMod.getSnapshotManager();
		if (sm != null) {
			List<String> names = new java.util.ArrayList<>(sm.list().stream()
					.map(RegionSnapshotManager.SnapshotInfo::name)
					.toList());
			if (names.size() > 1) {
				names.add("all");
			}
			return suggestStrings(names, builder);
		}
		return builder.buildFuture();
	}

	private static CompletableFuture<Suggestions> suggestStrings(List<String> candidates, SuggestionsBuilder builder) {
		String remaining = builder.getRemainingLowerCase();
		for (String c : candidates) {
			if (c != null && c.toLowerCase(Locale.ROOT).startsWith(remaining)) {
				builder.suggest(c);
			}
		}
		return builder.buildFuture();
	}
}
