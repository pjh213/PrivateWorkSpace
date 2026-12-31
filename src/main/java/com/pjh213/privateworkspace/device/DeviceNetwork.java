package com.pjh213.privateworkspace.device;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HexFormat;

import org.springframework.stereotype.Component;

@Component
class DeviceNetwork {

	static byte[] magicPacket(String mac) {
		return HexFormat.of().parseHex("ff".repeat(6) + mac.replace(":", "").repeat(16));
	}

	void wake(String mac) throws IOException {
		byte[] payload = magicPacket(mac);
		try (DatagramSocket socket = new DatagramSocket()) {
			socket.setBroadcast(true);
			socket.send(new DatagramPacket(payload, payload.length, InetAddress.getByName("255.255.255.255"), 9));
		}
	}

	boolean responds(String host, int port) {
		try (Socket socket = new Socket()) {
			socket.connect(new InetSocketAddress(host, port), 1000);
			return true;
		} catch (IOException unavailable) {
			return false;
		}
	}
}
