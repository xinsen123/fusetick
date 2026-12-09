package dev.fusetick.mixin;

import dev.fusetick.FuseTickMod;
import dev.fusetick.trace.TraceSession;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public abstract class EntityPhysicsMixin {

	@Unique
	private Vec3 fusetick$posBeforeMove;

	@Inject(method = "move", at = @At("HEAD"))
	private void fusetick$beforeMove(MoverType type, Vec3 movement, CallbackInfo ci) {
		if (FuseTickMod.getActiveTraceSession() == null) return;
		Entity self = (Entity) (Object) this;
		if (self instanceof PrimedTnt && self.level() instanceof ServerLevel) {
			this.fusetick$posBeforeMove = self.position();
		}
	}

	@Inject(method = "move", at = @At("RETURN"))
	private void fusetick$afterMove(MoverType type, Vec3 movement, CallbackInfo ci) {
		Vec3 before = this.fusetick$posBeforeMove;
		this.fusetick$posBeforeMove = null;
		if (before == null) return;

		TraceSession session = FuseTickMod.getActiveTraceSession();
		if (session == null) return;
		Entity self = (Entity) (Object) this;
		if (!(self.level() instanceof ServerLevel serverLevel)) return;

		Vec3 after = self.position();
		double actX = after.x - before.x;
		double actY = after.y - before.y;
		double actZ = after.z - before.z;
		boolean hitX = Math.abs(movement.x - actX) > 1e-9;
		boolean hitY = Math.abs(movement.y - actY) > 1e-9;
		boolean hitZ = Math.abs(movement.z - actZ) > 1e-9;
		Vec3 vel = self.getDeltaMovement();

		session.recordMove(
				serverLevel.getGameTime(),
				self.getId(),
				self.getStringUUID(),
				movement.x, movement.y, movement.z,
				actX, actY, actZ,
				after.x, after.y, after.z,
				vel.x, vel.y, vel.z,
				hitX, hitY, hitZ,
				self.onGround()
		);
	}

	@Inject(method = "setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"))
	private void fusetick$onSetDeltaMovement(Vec3 newVel, CallbackInfo ci) {
		Entity self = (Entity) (Object) this;
		if (!(self instanceof PrimedTnt) || !(self.level() instanceof ServerLevel serverLevel)) return;
		TraceSession session = FuseTickMod.getActiveTraceSession();
		if (session == null) return;
		Integer expId = session.currentExplosionId();
		if (expId == null) return;

		Vec3 oldVel = self.getDeltaMovement();
		double dvx = newVel.x - oldVel.x;
		double dvy = newVel.y - oldVel.y;
		double dvz = newVel.z - oldVel.z;
		if (Math.abs(dvx) < 1e-12 && Math.abs(dvy) < 1e-12 && Math.abs(dvz) < 1e-12) return;

		session.recordImpulse(
				serverLevel.getGameTime(),
				expId,
				self.getId(),
				self.getStringUUID(),
				dvx, dvy, dvz,
				newVel.x, newVel.y, newVel.z,
				null, null
		);
	}

	@Inject(method = "setRemoved", at = @At("HEAD"))
	private void fusetick$onSetRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
		TraceSession session = FuseTickMod.getActiveTraceSession();
		if (session == null) return;
		Entity self = (Entity) (Object) this;
		if (!(self instanceof PrimedTnt tnt)) return;
		if (!(self.level() instanceof ServerLevel serverLevel)) return;
		Vec3 vel = tnt.getDeltaMovement();
		session.recordRemove(
				serverLevel.getGameTime(),
				tnt.getId(),
				tnt.getStringUUID(),
				reason != null ? reason.name() : "UNKNOWN",
				tnt.getX(), tnt.getY(), tnt.getZ(),
				vel.x, vel.y, vel.z,
				tnt.getFuse()
		);
	}
}
