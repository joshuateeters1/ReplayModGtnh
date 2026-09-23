package com.replaymod.core.utils;

import com.replaymod.replaystudio.io.ReplayInputStream;
import com.replaymod.replaystudio.replay.ReplayFile;
import com.replaymod.replaystudio.studio.ReplayStudio;
import com.replaymod.replaystudio.studio.protocol.StudioCodec;
import com.replaymod.replaystudio.studio.protocol.StudioSession;
import org.spacehq.netty.buffer.Unpooled;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;

/**
 * Wraps a {@link ReplayFile} so that its packet data only contains packets which ReplayStudio can decode with the
 * given studio configuration. All other methods are delegated (synchronized on the wrapped file, like ReplayStudio's
 * own users do).
 *
 * ReplayStudio aborts on the first packet it cannot decode, but modded recordings routinely contain such packets:
 * mods register custom packet classes with non-vanilla (e.g. negative) ids, and some append extra bytes to vanilla
 * packets (e.g. S0E spawn object in GTNH). For consumers which only care about specific packets, such as the
 * EntityPositionTracker, skipping those is harmless.
 */
public class DecodableReplayFile {

    public static ReplayFile wrap(ReplayFile replayFile, ReplayStudio studio) {
        return (ReplayFile) Proxy.newProxyInstance(ReplayFile.class.getClassLoader(), new Class[]{ReplayFile.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getPacketData") && method.getParameterCount() == 0) {
                        InputStream raw;
                        synchronized (replayFile) {
                            raw = replayFile.getPacketData();
                        }
                        return new ReplayInputStream(studio, new FilteredPacketStream(raw, studio));
                    }
                    return invoke(replayFile, method, args);
                });
    }

    private static Object invoke(ReplayFile replayFile, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return method.invoke(replayFile, args);
        }
        synchronized (replayFile) {
            try {
                return method.invoke(replayFile, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /**
     * Re-frames the raw packet data (timestamp, length, packet), dropping frames which fail to decode.
     */
    private static class FilteredPacketStream extends InputStream {
        private final DataInputStream in;
        private final StudioCodec codec;
        private InputStream current = new ByteArrayInputStream(new byte[0]);
        private boolean eof;

        FilteredPacketStream(InputStream in, ReplayStudio studio) {
            this.in = new DataInputStream(in);
            this.codec = new StudioCodec(new StudioSession(studio, true));
        }

        @Override
        public int read() throws IOException {
            int b;
            while ((b = current.read()) == -1) {
                if (eof || !nextFrame()) {
                    return -1;
                }
            }
            return b;
        }

        private boolean nextFrame() throws IOException {
            while (true) {
                int timestamp, length;
                byte[] packet;
                try {
                    timestamp = in.readInt();
                    length = in.readInt();
                    packet = new byte[length];
                    in.readFully(packet);
                } catch (EOFException e) {
                    eof = true;
                    return false;
                }
                if (length > 0 && !canDecode(packet)) {
                    continue;
                }
                ByteArrayOutputStream frame = new ByteArrayOutputStream(8 + length);
                DataOutputStream out = new DataOutputStream(frame);
                out.writeInt(timestamp);
                out.writeInt(length);
                out.write(packet);
                current = new ByteArrayInputStream(frame.toByteArray());
                return true;
            }
        }

        private boolean canDecode(byte[] packet) {
            try {
                codec.decode(null, Unpooled.wrappedBuffer(packet), new ArrayList<>());
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
