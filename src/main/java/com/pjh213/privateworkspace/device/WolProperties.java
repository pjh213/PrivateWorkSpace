package com.pjh213.privateworkspace.device;

import java.util.HexFormat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("wol")
record WolProperties(@DefaultValue("") String mac, String host, Integer port) {

	WolProperties {
		if (!mac.isEmpty()) {
			mac = mac.replace('-', ':');
			byte[] address = HexFormat.ofDelimiter(":").parseHex(mac);
			if (address.length != 6 || (address[0] & 1) != 0 || mac.equals("00:00:00:00:00:00")) {
				throw new IllegalArgumentException("Expected a unicast MAC address");
			}
		}
		if (host != null || port != null) {
			if (mac.isEmpty() || host == null || host.isBlank() || port == null || port < 1 || port > 65535) {
				throw new IllegalArgumentException("Set WOL_MAC, WOL_HOST and a valid WOL_PORT for status checks");
			}
		}
	}
}
