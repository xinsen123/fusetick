package dev.fusetick.mixin.client;

import dev.fusetick.client.TntInteractionHelper;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts creative empty-hand right-click when aiming at a live {@code PrimedTnt}
 * so players can open the FuseTick TNT editor popup without triggering blocks behind it.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftClientMixin {
	@Shadow
	private int rightClickDelay;

	@Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
	private void fusetick$onStartUseItem(CallbackInfo ci) {
		Minecraft self = (Minecraft) (Object) this;
		if (TntInteractionHelper.tryOpenTntEditor(self)) {
			this.rightClickDelay = 4;
			ci.cancel();
		}
	}
}
