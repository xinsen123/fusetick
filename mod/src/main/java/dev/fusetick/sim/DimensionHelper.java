package dev.fusetick.sim;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

public final class DimensionHelper {
	private DimensionHelper() {}

	public static ServerLevel resolveLevel(MinecraftServer server, String dimensionId) {
		if (dimensionId == null || dimensionId.isBlank() || "minecraft:overworld".equals(dimensionId) || "overworld".equals(dimensionId)) {
			return server.overworld();
		}
		Identifier id = Identifier.tryParse(dimensionId);
		if (id == null) {
			throw new IllegalArgumentException("Invalid dimension identifier: " + dimensionId);
		}
		ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
		ServerLevel level = server.getLevel(key);
		if (level == null) {
			throw new IllegalArgumentException("Dimension not loaded: " + dimensionId);
		}
		return level;
	}
}
