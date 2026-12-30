package dev.fusetick.network;

import dev.fusetick.tnt.TntManipulator;
import dev.fusetick.ui.FuseTickChat;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side receiver for creative TNT entity inspection &amp; editing packets.
 */
public final class TntEditServerHandler {
	private static final double MAX_EDIT_DISTANCE_SQ = 10.0 * 10.0;
	private static final long CLONE_COOLDOWN_MS = 250L;
	private static final ConcurrentHashMap<UUID, Long> LAST_CLONE_MS = new ConcurrentHashMap<>();

	private TntEditServerHandler() {}

	public static void registerServerReceivers() {
		ServerPlayNetworking.registerGlobalReceiver(TntEditPayloads.TntInspectRequest.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			context.server().execute(() -> handleInspect(player, payload.entityId()));
		});

		ServerPlayNetworking.registerGlobalReceiver(TntEditPayloads.TntEditAction.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			context.server().execute(() -> handleAction(player, payload));
		});

		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler != null && handler.player != null) {
				LAST_CLONE_MS.remove(handler.player.getUUID());
			}
		});
	}

	public static void clearCooldowns() {
		LAST_CLONE_MS.clear();
	}

	private static void handleInspect(ServerPlayer player, int entityId) {
		if (!player.isCreative()) {
			return;
		}
		ServerLevel level = (ServerLevel) player.level();
		Entity entity = level.getEntity(entityId);
		if (!(entity instanceof PrimedTnt tnt) || !tnt.isAlive()) {
			player.sendSystemMessage(FuseTickChat.error("目标 TNT 实体已不存在或已引爆。"));
			return;
		}
		if (player.distanceToSqr(tnt) > MAX_EDIT_DISTANCE_SQ) {
			player.sendSystemMessage(FuseTickChat.error("目标 TNT 超出交互距离限制（10 格）。"));
			return;
		}
		List<PrimedTnt> stacked = TntManipulator.findStackedTnts(level, tnt);
		Vec3 vel = tnt.getDeltaMovement();
		ServerPlayNetworking.send(player, new TntEditPayloads.TntEditorOpen(
				tnt.getId(),
				tnt.getX(), tnt.getY(), tnt.getZ(),
				vel.x, vel.y, vel.z,
				tnt.getFuse(),
				stacked.size()
		));
	}

	private static void handleAction(ServerPlayer player, TntEditPayloads.TntEditAction payload) {
		if (!player.isCreative()) {
			player.sendSystemMessage(FuseTickChat.error("仅创造模式允许直接编辑 TNT 实体。"));
			return;
		}
		ServerLevel level = (ServerLevel) player.level();
		Entity entity = level.getEntity(payload.entityId());
		if (!(entity instanceof PrimedTnt tnt) || !tnt.isAlive()) {
			player.sendSystemMessage(FuseTickChat.error("目标 TNT 实体已不存在或已引爆。"));
			return;
		}
		if (player.distanceToSqr(tnt) > MAX_EDIT_DISTANCE_SQ) {
			player.sendSystemMessage(FuseTickChat.error("目标 TNT 超出交互距离限制（10 格）。"));
			return;
		}

		try {
			List<PrimedTnt> targets = payload.applyToStack()
					? TntManipulator.findStackedTnts(level, tnt)
					: List.of(tnt);

			switch (payload.action()) {
				case TntEditPayloads.ACTION_APPLY -> {
					int updated = TntManipulator.applyEdit(
							targets,
							payload.x(), payload.y(), payload.z(),
							payload.vx(), payload.vy(), payload.vz(),
							payload.fuse()
					);
					player.sendSystemMessage(FuseTickChat.prefix()
							.append(Component.literal("Updated ").withStyle(ChatFormatting.GREEN))
							.append(Component.literal("TNT ×" + updated).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
							.append(Component.literal("  "))
							.append(FuseTickChat.kv("pos", fmtVec(payload.x(), payload.y(), payload.z()), ChatFormatting.WHITE))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("vel", fmtVec(payload.vx(), payload.vy(), payload.vz()), ChatFormatting.YELLOW))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("fuse", String.valueOf(payload.fuse()), ChatFormatting.GOLD)));
				}
				case TntEditPayloads.ACTION_CLONE -> {
					if (payload.cloneCount() < TntManipulator.MIN_COUNT
							|| payload.cloneCount() > TntManipulator.MAX_GUI_CLONE_COUNT) {
						player.sendSystemMessage(FuseTickChat.error(
								"GUI 克隆数量需在 [" + TntManipulator.MIN_COUNT + ", "
										+ TntManipulator.MAX_GUI_CLONE_COUNT + "] 范围内。"));
						return;
					}
					long nowMs = System.currentTimeMillis();
					UUID playerId = player.getUUID();
					Long prevMs = LAST_CLONE_MS.get(playerId);
					if (prevMs != null && (nowMs - prevMs) < CLONE_COOLDOWN_MS) {
						player.sendSystemMessage(FuseTickChat.error("克隆操作过于频繁，请稍后再试。"));
						return;
					}
					LAST_CLONE_MS.put(playerId, nowMs);
					List<PrimedTnt> spawned = TntManipulator.spawnTnts(
							level,
							payload.cloneCount(),
							payload.x(), payload.y(), payload.z(),
							payload.vx(), payload.vy(), payload.vz(),
							payload.fuse()
					);
					player.sendSystemMessage(FuseTickChat.prefix()
							.append(Component.literal("Cloned ").withStyle(ChatFormatting.GREEN))
							.append(Component.literal("+" + spawned.size() + " TNT").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
							.append(Component.literal("  "))
							.append(FuseTickChat.kv("pos", fmtVec(payload.x(), payload.y(), payload.z()), ChatFormatting.WHITE))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("vel", fmtVec(payload.vx(), payload.vy(), payload.vz()), ChatFormatting.YELLOW))
							.append(FuseTickChat.sep())
							.append(FuseTickChat.kv("fuse", String.valueOf(payload.fuse()), ChatFormatting.GOLD)));
				}
				case TntEditPayloads.ACTION_DELETE -> {
					int removed = 0;
					for (PrimedTnt target : targets) {
						if (target.isAlive()) {
							target.discard();
							removed++;
						}
					}
					player.sendSystemMessage(FuseTickChat.prefix()
							.append(Component.literal("Removed ").withStyle(ChatFormatting.GRAY))
							.append(Component.literal("TNT ×" + removed).withStyle(ChatFormatting.RED, ChatFormatting.BOLD)));
				}
				default -> player.sendSystemMessage(FuseTickChat.error("Unknown TNT edit action: " + payload.action()));
			}
		} catch (Exception e) {
			String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
			player.sendSystemMessage(FuseTickChat.error(msg));
		}
	}

	private static String fmtVec(double x, double y, double z) {
		return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", x, y, z);
	}
}
