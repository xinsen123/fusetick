package dev.fusetick.client;

import dev.fusetick.network.TntEditPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Optional;

/**
 * Client-side creative empty-hand right-click ray-picker for {@link PrimedTnt}.
 * Respects opaque block occlusion and sends a C2S inspect request to fetch authoritative
 * double-precision server coordinates/velocity before opening {@link TntEditorScreen}.
 */
public final class TntInteractionHelper {
	public static final double INTERACT_REACH = 6.0;
	private static final double HITBOX_INFLATE = 0.06;

	private TntInteractionHelper() {}

	public static boolean tryOpenTntEditor(Minecraft client) {
		if (client == null || client.level == null || client.player == null || client.gui.screen() != null) {
			return false;
		}
		LocalPlayer player = client.player;
		if (!player.isCreative() || !player.getMainHandItem().isEmpty()) {
			return false;
		}
		if (!ClientPlayNetworking.canSend(TntEditPayloads.TntInspectRequest.TYPE)) {
			return false;
		}

		double reach = Math.max(5.0, player.entityInteractionRange());
		PrimedTnt hit = rayPickPrimedTnt(client, reach);
		if (hit == null) {
			return false;
		}
		ClientPlayNetworking.send(new TntEditPayloads.TntInspectRequest(hit.getId()));
		return true;
	}

	public static PrimedTnt rayPickPrimedTnt(Minecraft client, double maxReach) {
		if (client == null || client.level == null) {
			return null;
		}
		Entity cam = client.getCameraEntity();
		if (cam == null) {
			cam = client.player;
		}
		if (cam == null) {
			return null;
		}

		Vec3 eye = cam.getEyePosition(1.0f);
		Vec3 view = cam.getViewVector(1.0f);
		Vec3 end = eye.add(view.scale(maxReach));

		double effectiveMaxDistSq = maxReach * maxReach;
		BlockHitResult blockHit = client.level.clip(new ClipContext(
				eye,
				end,
				ClipContext.Block.OUTLINE,
				ClipContext.Fluid.NONE,
				cam
		));
		if (blockHit != null && blockHit.getType() == HitResult.Type.BLOCK) {
			effectiveMaxDistSq = Math.min(effectiveMaxDistSq, eye.distanceToSqr(blockHit.getLocation()));
		}

		AABB searchBox = new AABB(eye, end).inflate(1.0);
		List<PrimedTnt> candidates = client.level.getEntitiesOfClass(PrimedTnt.class, searchBox, Entity::isAlive);
		PrimedTnt closest = null;
		double bestDistSq = effectiveMaxDistSq;

		for (PrimedTnt tnt : candidates) {
			AABB box = tnt.getBoundingBox().inflate(HITBOX_INFLATE);
			if (box.contains(eye)) {
				return tnt;
			}
			Optional<Vec3> hitPos = box.clip(eye, end);
			if (hitPos.isPresent()) {
				double distSq = eye.distanceToSqr(hitPos.get());
				if (distSq < bestDistSq) {
					bestDistSq = distSq;
					closest = tnt;
				}
			}
		}
		return closest;
	}
}
