package dev.fusetick.mixin;

import dev.fusetick.FuseTickMod;
import dev.fusetick.trace.TraceSession;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PrimedTnt.class)
public abstract class PrimedTntMixin {

	@Inject(method = "tick", at = @At("HEAD"))
	private void fusetick$onTickPre(CallbackInfo ci) {
		TraceSession session = FuseTickMod.getActiveTraceSession();
		if (session == null) return;
		PrimedTnt self = (PrimedTnt) (Object) this;
		if (!(self.level() instanceof ServerLevel serverLevel)) return;
		Vec3 vel = self.getDeltaMovement();
		session.recordTickPre(
				serverLevel.getGameTime(),
				self.getId(),
				self.getStringUUID(),
				self.getX(), self.getY(), self.getZ(),
				vel.x, vel.y, vel.z,
				self.getFuse()
		);
	}
}
