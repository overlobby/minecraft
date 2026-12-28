package com.overlobby.shared;

import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.RawUdpPacket;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatSocket;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.VoiceHostEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartingEvent;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.SocketAddress;
import java.util.Arrays;

/** Simple Voice Chat loads this itself, so nothing happens without it. */
@ForgeVoicechatPlugin
public final class VoicePlugin implements VoicechatPlugin {
    @Override
    public String getPluginId() {
        return "overlobby";
    }

    @Override
    public void registerEvents(EventRegistration events) {
        events.registerEvent(VoiceHostEvent.class, event -> {
            String address = VoicePort.address();
            if (!address.isEmpty() && !playsHere(event)) event.setVoiceHost(address);
        });
        // An opened world's voice chat takes any free port and tells nobody which. A socket knows.
        events.registerEvent(VoicechatServerStartingEvent.class, event -> {
            VoicechatSocket other = event.getSocketImplementation();
            event.setSocketImplementation(new Known(other == null ? new Plain() : other));
        }, -1000);
    }

    private static boolean playsHere(VoiceHostEvent event) {
        try {
            return VoicePort.playsHere(event.getPlayer().getUuid());
        } catch (NoSuchMethodError e) {
            // Voice chat before 2.6.13 doesn't say who it is for.
            return false;
        }
    }

    /** Any socket, whose port we are told. */
    private record Known(VoicechatSocket socket) implements VoicechatSocket {
        @Override
        public void open(int port, String bindAddress) throws Exception {
            socket.open(port, bindAddress);
            VoicePort.listens(socket.getLocalPort());
        }

        @Override
        public RawUdpPacket read() throws Exception {
            return socket.read();
        }

        @Override
        public void send(byte[] data, SocketAddress to) throws Exception {
            socket.send(data, to);
        }

        @Override
        public int getLocalPort() {
            return socket.getLocalPort();
        }

        @Override
        public void close() {
            VoicePort.closed(socket.getLocalPort());
            socket.close();
        }

        @Override
        public boolean isClosed() {
            return socket.isClosed();
        }
    }

    /** What the voice chat mod would use itself. */
    private static final class Plain implements VoicechatSocket {
        private final byte[] buffer = new byte[4096];
        private volatile DatagramSocket socket;

        private record Packet(byte[] getData, long getTimestamp, SocketAddress getSocketAddress)
                implements RawUdpPacket {}

        @Override
        public void open(int port, String bindAddress) throws Exception {
            socket = new DatagramSocket(port, bindAddress.isEmpty() ? null : InetAddress.getByName(bindAddress));
        }

        @Override
        public RawUdpPacket read() throws Exception {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            if (packet.getLength() == buffer.length) throw new ProtocolException("Packet too large");
            byte[] data = Arrays.copyOf(buffer, packet.getLength());
            return new Packet(data, System.currentTimeMillis(), packet.getSocketAddress());
        }

        @Override
        public void send(byte[] data, SocketAddress to) throws Exception {
            if (!isClosed()) socket.send(new DatagramPacket(data, data.length, to));
        }

        @Override
        public int getLocalPort() {
            return socket == null ? -1 : socket.getLocalPort();
        }

        @Override
        public void close() {
            if (socket != null) socket.close();
        }

        @Override
        public boolean isClosed() {
            return socket == null || socket.isClosed();
        }
    }
}
