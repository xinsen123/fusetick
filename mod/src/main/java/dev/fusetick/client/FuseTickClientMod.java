package dev.fusetick.client;

import dev.fusetick.FuseTickMod;
import dev.fusetick.config.FuseTickConfig;
import dev.fusetick.network.TntEditPayloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;

import java.nio.file.Path;

/**
 * Client-only Fabric entrypoint for FuseTick multi-trajectory 3D rendering,
 * crosshair hover HUD overlay, and {@code /ftrender ...} commands.
 */
public final class FuseTickClientMod implements ClientModInitializer {
	private static final Identifier HOVER_HUD_ID =
			Identifier.fromNamespaceAndPath(FuseTickMod.MOD_ID, "trajectory_hover_hud");

	private static TrajectoryRenderer trajectoryRenderer;

	@Override
	public void onInitializeClient() {
		Path fusetickDir = FabricLoader.getInstance().getGameDir().resolve("fusetick");
		Path tracesDir = fusetickDir.resolve("traces");
		Path salvosDir = fusetickDir.resolve("salvos");
		FuseTickConfig config = FuseTickMod.getOrCreateConfig(fusetickDir);
		trajectoryRenderer = new TrajectoryRenderer(tracesDir, salvosDir, config);

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
				FuseTickClientCommand.register(dispatcher, trajectoryRenderer));

		TntEditPayloads.registerPayloadTypes();
		ClientPlayNetworking.registerGlobalReceiver(TntEditPayloads.TntEditorOpen.TYPE, (payload, context) ->
				context.client().execute(() -> {
					if (context.client().gui.screen() == null) {
						context.client().gui.setScreen(new TntEditorScreen(payload));
					}
				}));

		LevelRenderEvents.BEFORE_GIZMOS.register(context -> {
			TrajectoryRenderer r = trajectoryRenderer;
			if (r != null) {
				r.onBeforeGizmos(context);
			}
		});

		HudElementRegistry.attachElementAfter(
				VanillaHudElements.CROSSHAIR,
				HOVER_HUD_ID,
				(gui, deltaTracker) -> {
					TrajectoryRenderer r = trajectoryRenderer;
					if (r != null) {
						r.onExtractHud(gui, deltaTracker);
					}
				}
		);

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			TrajectoryRenderer r = trajectoryRenderer;
			if (r != null) {
				r.onClientTick(client);
			}
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			TrajectoryRenderer r = trajectoryRenderer;
			if (r != null) {
				r.clear();
			}
		});

		FuseTickMod.LOGGER.info("FuseTick client renderer initialized (tracesDir={}).", tracesDir);
	}

	public static TrajectoryRenderer getTrajectoryRenderer() {
		return trajectoryRenderer;
	}
}
