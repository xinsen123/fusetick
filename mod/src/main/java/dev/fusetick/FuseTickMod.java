package dev.fusetick;

import dev.fusetick.bridge.LocalHttpBridge;
import dev.fusetick.command.FuseTickCommand;
import dev.fusetick.config.FuseTickConfig;
import dev.fusetick.network.TntEditPayloads;
import dev.fusetick.network.TntEditServerHandler;
import dev.fusetick.sim.RegionSnapshotManager;
import dev.fusetick.sim.SalvoPresetStore;
import dev.fusetick.sim.SalvoSimulator;
import dev.fusetick.trace.AutoCaptureController;
import dev.fusetick.trace.TraceManager;
import dev.fusetick.trace.TraceSession;
import dev.fusetick.ui.FuseTickChat;
import net.minecraft.ChatFormatting;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;

public class FuseTickMod implements ModInitializer {
	public static final String MOD_ID = "fusetick";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static volatile FuseTickConfig config;
	private static volatile TraceManager traceManager;
	private static volatile AutoCaptureController autoCaptureController;
	private static volatile RegionSnapshotManager snapshotManager;
	private static volatile SalvoPresetStore presetStore;
	private static volatile SalvoSimulator salvoSimulator;
	private static volatile LocalHttpBridge httpBridge;

	@Override
	public void onInitialize() {
		Path gameDir = FabricLoader.getInstance().getGameDir();
		Path fusetickDir = gameDir.resolve("fusetick");
		FuseTickConfig cfg = getOrCreateConfig(fusetickDir);
		traceManager = new TraceManager(fusetickDir.resolve("traces"));
		autoCaptureController = new AutoCaptureController(traceManager, cfg);
		snapshotManager = new RegionSnapshotManager();
		presetStore = new SalvoPresetStore(fusetickDir.resolve("salvos"));
		salvoSimulator = new SalvoSimulator(traceManager, snapshotManager);

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				FuseTickCommand.register(dispatcher));

		TntEditPayloads.registerPayloadTypes();
		TntEditServerHandler.registerServerReceivers();

		ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
			if (!(entity instanceof PrimedTnt tnt)) return;
			AutoCaptureController auto = autoCaptureController;
			if (auto != null && tnt.tickCount == 0 && world.isPositionEntityTicking(tnt.blockPosition())) {
				AutoCaptureController.CaptureEvent ev = auto.onTntSpawn(world.getGameTime(), tnt.getId());
				if (ev != null) {
					broadcastCaptureEvent(world.getServer(), ev);
				}
			}
			TraceSession session = getActiveTraceSession();
			if (session == null) return;
			Vec3 vel = tnt.getDeltaMovement();
			session.recordSpawn(
					world.getGameTime(),
					tnt.getId(),
					tnt.getStringUUID(),
					tnt.getX(), tnt.getY(), tnt.getZ(),
					vel.x, vel.y, vel.z,
					tnt.getFuse()
			);
		});

		ServerTickEvents.END_SERVER_TICK.register(server -> {
			SalvoSimulator sim = salvoSimulator;
			if (sim != null) {
				sim.onEndServerTick(server);
			}
			AutoCaptureController auto = autoCaptureController;
			if (auto != null) {
				long tick = server.overworld().getGameTime();
				AutoCaptureController.CaptureEvent ev = auto.onEndServerTick(tick);
				if (ev != null) {
					broadcastCaptureEvent(server, ev);
				}
			}
		});

		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			try {
				Path userBridge = Path.of(System.getProperty("user.home"), ".fusetick", "bridge.json");
				Path gameBridge = fusetickDir.resolve("bridge.json");
				LocalHttpBridge bridge = new LocalHttpBridge(
						server, traceManager, snapshotManager, salvoSimulator, presetStore,
						List.of(gameBridge, userBridge)
				);
				bridge.start(LocalHttpBridge.DEFAULT_PORT);
				httpBridge = bridge;
			} catch (Exception e) {
				LOGGER.error("Failed to start FuseTick HTTP bridge", e);
			}
		});

		ServerLifecycleEvents.SERVER_STOPPING.register(server -> shutdownRuntime());
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> shutdownRuntime());

		LOGGER.info("FuseTick initialized (gameDir={}).", gameDir);
	}

	private static synchronized void shutdownRuntime() {
		if (salvoSimulator != null) {
			salvoSimulator.onServerStopping();
		}
		if (httpBridge != null) {
			httpBridge.stop();
			httpBridge = null;
		}
		if (autoCaptureController != null) {
			autoCaptureController.resetRuntimeState();
		}
		if (traceManager != null) {
			traceManager.shutdown();
		}
		if (snapshotManager != null) {
			snapshotManager.clear();
		}
		TntEditServerHandler.clearCooldowns();
	}

	/** Hot-path accessor used by Mixins; null when idle. */
	public static TraceSession getActiveTraceSession() {
		TraceManager tm = traceManager;
		return tm != null ? tm.getActive() : null;
	}

	private static void broadcastCaptureEvent(MinecraftServer server, AutoCaptureController.CaptureEvent ev) {
		if (server == null || ev == null) return;
		Component comp = formatCaptureEvent(ev);
		if (comp == null) return;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			player.sendSystemMessage(comp);
		}
	}

	private static Component formatCaptureEvent(AutoCaptureController.CaptureEvent ev) {
		if ("started".equals(ev.kind())) {
			AutoCaptureController auto = autoCaptureController;
			AutoCaptureController.Config cfg = auto != null ? auto.getConfig() : null;
			var msg = FuseTickChat.autoPrefix()
					.append(Component.literal("Capturing ").withStyle(ChatFormatting.GRAY))
					.append(Component.literal(ev.runId()).withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD));
			if (cfg != null) {
				msg.append(Component.literal("  ").withStyle(ChatFormatting.DARK_GRAY))
						.append(FuseTickChat.kv("gap", cfg.waveGapGt() + "gt", ChatFormatting.WHITE))
						.append(FuseTickChat.sep())
						.append(FuseTickChat.kv("max", cfg.maxDurationGt() + "gt", ChatFormatting.WHITE))
						.append(FuseTickChat.sep())
						.append(FuseTickChat.kv("keep", String.valueOf(cfg.maxKeep()), ChatFormatting.WHITE));
			}
			return msg;
		}
		if ("finished".equals(ev.kind()) && ev.summary() != null) {
			var s = ev.summary();
			long span = Math.max(0L, s.endTick - s.baseTick);
			var msg = FuseTickChat.autoPrefix()
					.append(Component.literal("Saved ").withStyle(ChatFormatting.GREEN))
					.append(Component.literal(s.runId).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal("  "))
					.append(FuseTickChat.kv("span", span + "gt", ChatFormatting.AQUA))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("explosions", String.valueOf(s.explosionCount), ChatFormatting.GOLD))
					.append(FuseTickChat.sep())
					.append(FuseTickChat.kv("clusters", String.valueOf(s.clusters.size()), ChatFormatting.WHITE));
			if (s.truncated) {
				msg.append(Component.literal(" [TRUNCATED]").withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
			}
			msg.append(Component.literal(" "))
					.append(FuseTickChat.runButton("[Render]", "/ftrender switch " + s.runId, "点击立即在 3D 视图中切换渲染此轨迹", ChatFormatting.AQUA));
			return msg;
		}
		if ("manual_truncated".equals(ev.kind()) && ev.summary() != null) {
			return FuseTickChat.prefix()
					.append(Component.literal("Manual trace ").withStyle(ChatFormatting.YELLOW))
					.append(Component.literal(ev.summary().runId).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
					.append(Component.literal(" reached maxDurationGt and was auto-stopped.").withStyle(ChatFormatting.GRAY));
		}
		return ev.message() != null ? FuseTickChat.autoPrefix().append(Component.literal(ev.message()).withStyle(ChatFormatting.GRAY)) : null;
	}

	public static synchronized FuseTickConfig getOrCreateConfig(Path fusetickDir) {
		if (config == null) {
			config = new FuseTickConfig(fusetickDir.resolve("config.json"));
		}
		return config;
	}

	public static FuseTickConfig getConfig() { return config; }
	public static TraceManager getTraceManager() { return traceManager; }
	public static AutoCaptureController getAutoCaptureController() { return autoCaptureController; }
	public static RegionSnapshotManager getSnapshotManager() { return snapshotManager; }
	public static SalvoPresetStore getPresetStore() { return presetStore; }
	public static SalvoSimulator getSalvoSimulator() { return salvoSimulator; }
	public static LocalHttpBridge getBridge() { return httpBridge; }
}
