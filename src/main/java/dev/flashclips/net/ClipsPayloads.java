package dev.flashclips.net;

import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.UUID;

/**
 * What the Clips mod on a server and the Clips mod on a player's client say to each other.
 *
 * Server -> client: {@link Hello} when the player joins (this server spots kills for you, and whether it
 * collects kill clips), {@link Kill} whenever the player kills another player.
 * Client -> server: the saved kill clip, in {@link UploadStart}, {@link UploadPart}s and {@link UploadEnd}.
 * Plain vanilla clients and servers never see any of this.
 */
public final class ClipsPayloads {
    /** Bytes of video per upload packet (serverbound custom payloads are capped at 32767 bytes). */
    public static final int PART_BYTES = 30_000;

    private ClipsPayloads() {}

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("clips", path);
    }

    public record Hello(boolean collect, int partsPerTick) implements CustomPacketPayload {
        public static final Type<Hello> TYPE = new Type<>(id("hello"));
        public static final StreamCodec<ByteBuf, Hello> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, Hello::collect,
                ByteBufCodecs.VAR_INT, Hello::partsPerTick,
                Hello::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** You killed victim; token lets you upload the clip of it once. */
    public record Kill(UUID victim, String victimName, int token) implements CustomPacketPayload {
        public static final Type<Kill> TYPE = new Type<>(id("kill"));
        public static final StreamCodec<ByteBuf, Kill> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Kill::victim,
                ByteBufCodecs.stringUtf8(64), Kill::victimName,
                ByteBufCodecs.INT, Kill::token,
                Kill::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UploadStart(int token, long size, String extension) implements CustomPacketPayload {
        public static final Type<UploadStart> TYPE = new Type<>(id("upload_start"));
        public static final StreamCodec<ByteBuf, UploadStart> CODEC = StreamCodec.composite(
                ByteBufCodecs.INT, UploadStart::token,
                ByteBufCodecs.VAR_LONG, UploadStart::size,
                ByteBufCodecs.stringUtf8(8), UploadStart::extension,
                UploadStart::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UploadPart(int token, byte[] data) implements CustomPacketPayload {
        public static final Type<UploadPart> TYPE = new Type<>(id("upload_part"));
        public static final StreamCodec<ByteBuf, UploadPart> CODEC = StreamCodec.composite(
                ByteBufCodecs.INT, UploadPart::token,
                ByteBufCodecs.byteArray(PART_BYTES), UploadPart::data,
                UploadPart::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UploadEnd(int token) implements CustomPacketPayload {
        public static final Type<UploadEnd> TYPE = new Type<>(id("upload_end"));
        public static final StreamCodec<ByteBuf, UploadEnd> CODEC = ByteBufCodecs.INT.map(UploadEnd::new, UploadEnd::token);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Both sides, from the common entrypoint. */
    public static void register() {
        //? if >=26.1 {
        var toClient = PayloadTypeRegistry.clientboundPlay();
        var toServer = PayloadTypeRegistry.serverboundPlay();
        //?} else {
        /*var toClient = PayloadTypeRegistry.playS2C();
        var toServer = PayloadTypeRegistry.playC2S();
        *///?}
        toClient.register(Hello.TYPE, Hello.CODEC);
        toClient.register(Kill.TYPE, Kill.CODEC);
        toServer.register(UploadStart.TYPE, UploadStart.CODEC);
        toServer.register(UploadPart.TYPE, UploadPart.CODEC);
        toServer.register(UploadEnd.TYPE, UploadEnd.CODEC);
    }
}
