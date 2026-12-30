package dev.fusetick.network;

import dev.fusetick.FuseTickMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Custom C2S / S2C payloads for creative right-click {@code PrimedTnt} inspection and editing.
 */
public final class TntEditPayloads {
	private static volatile boolean registered = false;

	private TntEditPayloads() {}

	public static final int ACTION_APPLY = 0;
	public static final int ACTION_CLONE = 1;
	public static final int ACTION_DELETE = 2;

	/** C2S: client right-clicked a PrimedTnt and asks server for authoritative double-precision state. */
	public record TntInspectRequest(int entityId) implements CustomPacketPayload {
		public static final Type<TntInspectRequest> TYPE =
				new Type<>(Identifier.fromNamespaceAndPath(FuseTickMod.MOD_ID, "tnt_inspect_req"));

		public static final StreamCodec<RegistryFriendlyByteBuf, TntInspectRequest> CODEC =
				StreamCodec.of(
						(buf, msg) -> buf.writeVarInt(msg.entityId()),
						buf -> new TntInspectRequest(buf.readVarInt())
				);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** S2C: server sends authoritative PrimedTnt double-precision state so client can open the editor GUI. */
	public record TntEditorOpen(
			int entityId,
			double x, double y, double z,
			double vx, double vy, double vz,
			int fuse,
			int stackedCount
	) implements CustomPacketPayload {
		public static final Type<TntEditorOpen> TYPE =
				new Type<>(Identifier.fromNamespaceAndPath(FuseTickMod.MOD_ID, "tnt_editor_open"));

		public static final StreamCodec<RegistryFriendlyByteBuf, TntEditorOpen> CODEC =
				StreamCodec.of(
						(buf, msg) -> {
							buf.writeVarInt(msg.entityId());
							buf.writeDouble(msg.x());
							buf.writeDouble(msg.y());
							buf.writeDouble(msg.z());
							buf.writeDouble(msg.vx());
							buf.writeDouble(msg.vy());
							buf.writeDouble(msg.vz());
							buf.writeVarInt(msg.fuse());
							buf.writeVarInt(msg.stackedCount());
						},
						buf -> new TntEditorOpen(
								buf.readVarInt(),
								buf.readDouble(), buf.readDouble(), buf.readDouble(),
								buf.readDouble(), buf.readDouble(), buf.readDouble(),
								buf.readVarInt(),
								buf.readVarInt()
						)
				);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** C2S: client submits apply / clone / delete action from the TNT editor GUI. */
	public record TntEditAction(
			int action,
			int entityId,
			double x, double y, double z,
			double vx, double vy, double vz,
			int fuse,
			int cloneCount,
			boolean applyToStack
	) implements CustomPacketPayload {
		public static final Type<TntEditAction> TYPE =
				new Type<>(Identifier.fromNamespaceAndPath(FuseTickMod.MOD_ID, "tnt_edit_action"));

		public static final StreamCodec<RegistryFriendlyByteBuf, TntEditAction> CODEC =
				StreamCodec.of(
						(buf, msg) -> {
							buf.writeVarInt(msg.action());
							buf.writeVarInt(msg.entityId());
							buf.writeDouble(msg.x());
							buf.writeDouble(msg.y());
							buf.writeDouble(msg.z());
							buf.writeDouble(msg.vx());
							buf.writeDouble(msg.vy());
							buf.writeDouble(msg.vz());
							buf.writeVarInt(msg.fuse());
							buf.writeVarInt(msg.cloneCount());
							buf.writeBoolean(msg.applyToStack());
						},
						buf -> new TntEditAction(
								buf.readVarInt(),
								buf.readVarInt(),
								buf.readDouble(), buf.readDouble(), buf.readDouble(),
								buf.readDouble(), buf.readDouble(), buf.readDouble(),
								buf.readVarInt(),
								buf.readVarInt(),
								buf.readBoolean()
						)
				);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public static synchronized void registerPayloadTypes() {
		if (registered) {
			return;
		}
		PayloadTypeRegistry.serverboundPlay().register(TntInspectRequest.TYPE, TntInspectRequest.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(TntEditAction.TYPE, TntEditAction.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(TntEditorOpen.TYPE, TntEditorOpen.CODEC);
		registered = true;
	}
}
