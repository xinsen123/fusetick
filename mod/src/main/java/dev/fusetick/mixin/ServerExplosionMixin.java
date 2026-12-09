package dev.fusetick.mixin;

import dev.fusetick.FuseTickMod;
import dev.fusetick.trace.TraceSession;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {

	@Shadow @Final private ServerLevel level;
	@Shadow @Final private Vec3 center;
	@Shadow @Final private Entity source;
	@Shadow @Final private float radius;

	@Unique
	private int fusetick$pushedExplosionId = -1;

	@Inject(method = "explode", at = @At("HEAD"))
	private void fusetick$onExplodeStart(CallbackInfoReturnable<Integer> cir) {
		TraceSession session = FuseTickMod.getActiveTraceSession();
		if (session == null) {
			this.fusetick$pushedExplosionId = -1;
			return;
		}
		Integer srcId = this.source != null ? this.source.getId() : null;
		this.fusetick$pushedExplosionId = session.pushExplosion(
				this.level.getGameTime(),
				srcId,
				this.center.x, this.center.y, this.center.z,
				this.radius
		);
	}

	@Inject(method = "explode", at = @At("RETURN"))
	private void fusetick$onExplodeEnd(CallbackInfoReturnable<Integer> cir) {
		int id = this.fusetick$pushedExplosionId;
		this.fusetick$pushedExplosionId = -1;
		if (id < 0) return;
		TraceSession session = FuseTickMod.getActiveTraceSession();
		if (session != null) {
			session.popExplosion(id);
		}
	}
}
