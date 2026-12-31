package com.pjh213.privateworkspace.device;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@EnableConfigurationProperties(WolProperties.class)
class DeviceService {

	record Device(String id, String name) {}
	enum Status { ONLINE, UNKNOWN }

	private static final Device MAIN = new Device("main", "Main PC");
	private final WolProperties config;
	private final DeviceNetwork network;
	private Long lastSentNanos;

	DeviceService(WolProperties config, DeviceNetwork network) {
		this.config = config;
		this.network = network;
	}

	List<Device> devices() {
		return config.mac().isEmpty() ? List.of() : List.of(MAIN);
	}

	Status status(String id) {
		requireRegistered(id);
		return config.host() != null && network.responds(config.host(), config.port())
				? Status.ONLINE : Status.UNKNOWN;
	}

	synchronized void wake(String id) {
		requireRegistered(id);
		if (lastSentNanos != null && System.nanoTime() - lastSentNanos < TimeUnit.SECONDS.toNanos(30)) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		}
		try {
			network.wake(config.mac());
			lastSentNanos = System.nanoTime();
		} catch (IOException failure) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, null, failure);
		}
	}

	private void requireRegistered(String id) {
		if (config.mac().isEmpty() || !MAIN.id().equals(id)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}
}
