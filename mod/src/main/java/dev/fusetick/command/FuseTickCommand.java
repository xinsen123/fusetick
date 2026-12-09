package dev.fusetick.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.fusetick.FuseTickMod;
import dev.fusetick.bridge.LocalHttpBridge;
import dev.fusetick.sim.BlockScanner;
import dev.fusetick.sim.RegionSnapshotManager;
import dev.fusetick.sim.SalvoPresetStore;
import dev.fusetick.sim.SalvoSimulator;
import dev.fusetick.trace.AutoCaptureController;
import dev.fusetick.trace.TraceManager;
import dev.fusetick.trace.TraceMode;
import dev.fusetick.trace.TraceSession;
import dev.fusetick.trace.TraceSummary;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

public final class FuseTickCommand {
	private FuseTickCommand() {}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("fusetick")
				.then(Commands.literal("status").executes(ctx -> {
					LocalHttpBridge bridge = FuseTickMod.getBridge();
					TraceManager tm = FuseTickMod.getTraceManager();
					RegionSnapshotManager sm = FuseTickMod.getSnapshotManager();
					String bridgeInfo = bridge != null && bridge.isRunning()
							? "127.0.0.1:" + bridge.getPort()
							: "stopped";
					TraceSession active = tm != null ? tm.getActive() : null;
					int snapCount = sm != null ? sm.list().size() : 0;
					ctx.getSource().sendSuccess(() -> Component.literal(
							"[FuseTick] bridge=" + bridgeInfo
									+ " | trace=" + (active != null ? active.getRunId() : "idle")
									+ " | snapshots=" + snapCount), false);
					return 1;
				}))
				.then(Commands.literal("trace")
						.then(Commands.literal("start")
								.executes(ctx -> startTrace(ctx.getSource(), "manual", TraceMode.CLUSTERED))
								.then(Commands.argument("name", StringArgumentType.word())
										.executes(ctx -> startTrace(ctx.getSource(), StringArgumentType.getString(ctx, "name"), TraceMode.CLUSTERED))
										.then(Commands.argument("mode", StringArgumentType.word())
												.suggests((ctx, builder) -> suggestStrings(List.of("clustered", "full"), builder))
												.executes(ctx -> startTrace(
														ctx.getSource(),
														StringArgumentType.getString(ctx, "name"),
														TraceMode.parseOrDefault(StringArgumentType.getString(ctx, "mode")))))))
						.then(Commands.literal("stop").executes(ctx -> {
							TraceManager tm = FuseTickMod.getTraceManager();
							if (tm == null) {
								ctx.getSource().sendFailure(Component.literal("[FuseTick] TraceManager not initialized."));
								return 0;
							}
							TraceSummary summary = tm.stopSession(ctx.getSource().getLevel().getGameTime());
							if (summary == null) {
								ctx.getSource().sendFailure(Component.literal("[FuseTick] No active trace session."));
								return 0;
							}
							ctx.getSource().sendSuccess(() -> Component.literal(
									"[FuseTick] Stopped trace " + summary.runId
											+ " (mode=" + summary.mode
											+ ", events=" + summary.totalEvents + "/" + summary.rawEvents
											+ ", clusters=" + summary.clusters.size()
											+ ", entities=" + summary.entities.size()
											+ ", explosions=" + summary.explosionCount
											+ ", file=" + summary.traceFile + ")"), false);
							return 1;
						}))
						.then(Commands.literal("status").executes(ctx -> reportTraceStatus(ctx.getSource())))
						.then(Commands.literal("auto")
								.executes(ctx -> toggleAutoCapture(ctx.getSource(), null))
								.then(Commands.literal("on").executes(ctx -> toggleAutoCapture(ctx.getSource(), true)))
								.then(Commands.literal("off").executes(ctx -> toggleAutoCapture(ctx.getSource(), false)))
								.then(Commands.literal("config")
										.then(Commands.argument("maxKeep", IntegerArgumentType.integer(1, 100))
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
																ctx.getSource().sendSuccess(() -> Component.literal(
																		"[FuseTick] Saved snapshot '" + info.name()
																				+ "' (" + info.blockCount() + " blocks, "
																				+ info.blockEntityCount() + " blockEntities)"), false);
																return 1;
															} catch (Exception e) {
																ctx.getSource().sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
																return 0;
															}
														})))))
						.then(Commands.literal("restore")
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSnapshots(builder))
										.executes(ctx -> {
											String name = StringArgumentType.getString(ctx, "name");
											try {
												RegionSnapshotManager.RestoreResult res = FuseTickMod.getSnapshotManager()
														.restore(ctx.getSource().getServer(), name, true);
												ctx.getSource().sendSuccess(() -> Component.literal(
														"[FuseTick] Restored '" + res.name() + "' ("
																+ res.blocksRestored() + " blocks, "
																+ res.blockEntitiesRestored() + " blockEntities, cleared "
																+ res.tntCleared() + " TNT)"), false);
												return 1;
											} catch (Exception e) {
												ctx.getSource().sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
												return 0;
											}
										})))
						.then(Commands.literal("delete")
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSnapshotsWithAll(builder))
										.executes(ctx -> {
											String name = StringArgumentType.getString(ctx, "name");
											RegionSnapshotManager sm = FuseTickMod.getSnapshotManager();
											if ("all".equalsIgnoreCase(name)) {
												int count = sm.clear();
												ctx.getSource().sendSuccess(() -> Component.literal(
														"[FuseTick] Cleared all snapshots (" + count + " removed)."), false);
												return 1;
											}
											if (sm.delete(name)) {
												ctx.getSource().sendSuccess(() -> Component.literal(
														"[FuseTick] Deleted snapshot '" + name + "' (" + sm.list().size() + " remaining)."), false);
												return 1;
											}
											ctx.getSource().sendFailure(Component.literal("[FuseTick] Snapshot not found: " + name));
											return 0;
										})))
						.then(Commands.literal("list").executes(ctx -> {
							var list = FuseTickMod.getSnapshotManager().list();
							ctx.getSource().sendSuccess(() -> Component.literal(
									"[FuseTick] Snapshots (" + list.size() + "): "
											+ list.stream().map(RegionSnapshotManager.SnapshotInfo::name).toList()), false);
							return 1;
						})))
				.then(Commands.literal("salvo")
						.then(Commands.literal("delete")
								.then(Commands.argument("name", StringArgumentType.word())
										.suggests((ctx, builder) -> suggestSalvoPresetsWithAll(builder))
										.executes(ctx -> {
											SalvoPresetStore store = FuseTickMod.getPresetStore();
											if (store == null) {
												ctx.getSource().sendFailure(Component.literal("[FuseTick] SalvoPresetStore not initialized."));
												return 0;
											}
											String name = StringArgumentType.getString(ctx, "name");
											try {
												if ("all".equalsIgnoreCase(name)) {
													int count = store.clear();
													ctx.getSource().sendSuccess(() -> Component.literal(
															"[FuseTick] Cleared all salvo presets (" + count + " removed)."), false);
													return 1;
												}
												if (store.delete(name)) {
													ctx.getSource().sendSuccess(() -> Component.literal(
															"[FuseTick] Deleted salvo preset '" + name + "'."), false);
													return 1;
												}
												ctx.getSource().sendFailure(Component.literal("[FuseTick] Salvo preset not found: " + name));
												return 0;
											} catch (Exception e) {
												ctx.getSource().sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
												return 0;
											}
										})))
						.then(Commands.literal("list").executes(ctx -> {
							SalvoPresetStore store = FuseTickMod.getPresetStore();
							if (store == null) {
								ctx.getSource().sendFailure(Component.literal("[FuseTick] SalvoPresetStore not initialized."));
								return 0;
							}
							try {
								var names = store.list();
								ctx.getSource().sendSuccess(() -> Component.literal(
										"[FuseTick] Salvo presets (" + names.size() + "): " + names), false);
								return 1;
							} catch (Exception e) {
								ctx.getSource().sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
								return 0;
							}
						}))
						.then(Commands.literal("run")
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
												ctx.getSource().sendSuccess(() -> Component.literal(
														"[FuseTick] Scanned " + res.volume() + " blocks ("
																+ res.returnedCount() + " non-air, "
																+ res.airCount() + " air)"), false);
												return 1;
											} catch (Exception e) {
												ctx.getSource().sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
												return 0;
											}
										}))))
		);
	}

	private static int runSalvoPreset(CommandSourceStack source, String name, String stepMode) {
		SalvoPresetStore store = FuseTickMod.getPresetStore();
		SalvoSimulator sim = FuseTickMod.getSalvoSimulator();
		if (store == null || sim == null) {
			source.sendFailure(Component.literal("[FuseTick] Salvo simulator not initialized."));
			return 0;
		}
		try {
			SalvoSimulator.SalvoRequest req = store.load(name);
			sim.startFromMainThread(
					source.getServer(),
					req,
					stepMode,
					summary -> source.sendSuccess(() -> Component.literal(
							"[FuseTick] Salvo '" + name + "' done: clusters=" + summary.clusters.size()
									+ ", explosions=" + summary.explosionCount
									+ ", events=" + summary.totalEvents + "/" + summary.rawEvents
									+ ", file=" + summary.traceFile), false),
					err -> source.sendFailure(Component.literal("[FuseTick] Salvo '" + name + "' failed: " + err))
			);
			source.sendSuccess(() -> Component.literal(
					"[FuseTick] Firing salvo preset '" + name + "' (mode=" + stepMode + ")..."), false);
			return 1;
		} catch (Exception e) {
			source.sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
			return 0;
		}
	}

	private static int startTrace(CommandSourceStack source, String name, TraceMode mode) {
		TraceManager tm = FuseTickMod.getTraceManager();
		if (tm == null) {
			source.sendFailure(Component.literal("[FuseTick] TraceManager not initialized."));
			return 0;
		}
		try {
			TraceSession session = tm.startSession(name, mode, source.getLevel().getGameTime(), false);
			source.sendSuccess(() -> Component.literal(
					"[FuseTick] Started trace " + session.getRunId()
							+ " (mode=" + session.getMode().name().toLowerCase() + ") -> " + session.getTraceFile()), false);
			return 1;
		} catch (Exception e) {
			source.sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
			return 0;
		}
	}

	private static int toggleAutoCapture(CommandSourceStack source, Boolean targetState) {
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		if (auto == null) {
			source.sendFailure(Component.literal("[FuseTick] AutoCaptureController not initialized."));
			return 0;
		}
		boolean next = targetState != null ? targetState : !auto.isEnabled();
		AutoCaptureController.Config cfg = auto.setEnabled(next, source.getLevel().getGameTime());
		source.sendSuccess(() -> Component.literal(
				"[FuseTick] Auto-capture -> " + (cfg.enabled() ? "ON (armed)" : "OFF")
						+ " [keep=" + cfg.maxKeep()
						+ ", gap=" + cfg.waveGapGt() + "gt"
						+ ", max=" + cfg.maxDurationGt() + "gt"
						+ ", quietPre=" + cfg.quietPreGt() + "gt]"), false);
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
			source.sendFailure(Component.literal("[FuseTick] AutoCaptureController not initialized."));
			return 0;
		}
		try {
			AutoCaptureController.Config cfg = auto.configure(maxKeep, waveGapGt, maxDurationGt, quietPreGt);
			source.sendSuccess(() -> Component.literal(
					"[FuseTick] Auto-capture config updated [enabled=" + (cfg.enabled() ? "on" : "off")
							+ ", keep=" + cfg.maxKeep()
							+ ", gap=" + cfg.waveGapGt() + "gt"
							+ ", max=" + cfg.maxDurationGt() + "gt"
							+ ", quietPre=" + cfg.quietPreGt() + "gt]"), false);
			return 1;
		} catch (Exception e) {
			source.sendFailure(Component.literal("[FuseTick] " + e.getMessage()));
			return 0;
		}
	}

	private static int reportTraceStatus(CommandSourceStack source) {
		TraceManager tm = FuseTickMod.getTraceManager();
		AutoCaptureController auto = FuseTickMod.getAutoCaptureController();
		TraceSession active = tm != null ? tm.getActive() : null;
		String activeDesc = active != null ? active.getRunId() + " (liveTNT=" + active.getLiveEntityCount() + ")" : "idle";
		if (auto == null) {
			source.sendSuccess(() -> Component.literal("[FuseTick] Trace active=" + activeDesc + " | auto=unavailable"), false);
			return 1;
		}
		AutoCaptureController.Config cfg = auto.getConfig();
		source.sendSuccess(() -> Component.literal(
				"[FuseTick] Trace active=" + activeDesc
						+ " | auto=" + auto.getState().name().toLowerCase()
						+ " [keep=" + cfg.maxKeep()
						+ ", gap=" + cfg.waveGapGt() + "gt"
						+ ", max=" + cfg.maxDurationGt() + "gt"
						+ ", quietPre=" + cfg.quietPreGt() + "gt]"), false);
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
