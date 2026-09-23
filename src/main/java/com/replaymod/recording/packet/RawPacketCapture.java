package com.replaymod.recording.packet;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

/**
 * Captures the raw bytes of each inbound packet frame (packet id followed by payload) on remote connections, so the
 * {@link PacketListener} can record exactly what the server sent instead of re-encoding the decoded packet.
 * Re-encoding received packets is not reliable: Forge's chunk packets (S21/S26) cannot be written after being read
 * (their deflateGate is only set by the server-side constructor, and S26 does not restore maxLen), and mods such as
 * NotEnoughIDs change their wire format.
 *
 * Must be placed directly after the frame splitter. Decoding and the {@link PacketListener} run synchronously on the
 * channel's event loop within {@link #channelRead}, so the captured bytes belong to the packet being handled.
 */
public class RawPacketCapture extends ChannelInboundHandlerAdapter {
    private final PacketListener packetListener;

    public RawPacketCapture(PacketListener packetListener) {
        this.packetListener = packetListener;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (!(msg instanceof ByteBuf)) {
            super.channelRead(ctx, msg);
            return;
        }
        ByteBuf buf = (ByteBuf) msg;
        byte[] bytes = new byte[buf.readableBytes()];
        buf.getBytes(buf.readerIndex(), bytes);
        packetListener.rawPacket = bytes;
        try {
            super.channelRead(ctx, msg);
        } finally {
            packetListener.rawPacket = null;
        }
    }
}
