package com.pjh213.privateworkspace.device;

import java.io.IOException;
import java.util.Arrays;

import com.pjh213.privateworkspace.global.ApiExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DeviceTests {

	private static final String MAC = "02:01:02:03:04:05";
	private static final String WAKE = "/api/devices/main/wake";
	private final DeviceNetwork network = mock(DeviceNetwork.class);
	private final MockMvc mvc = api(new WolProperties(MAC, "localhost", 1234));

	private MockMvc api(WolProperties config) {
		return MockMvcBuilders.standaloneSetup(new DeviceController(new DeviceService(config, network)))
				.setControllerAdvice(new ApiExceptionHandler()).build();
	}

	@Test
	void packetContainsSyncBytesAndSixteenCopies() {
		byte[] bytes = DeviceNetwork.magicPacket(MAC);
		assertEquals(102, bytes.length);
		assertArrayEquals(new byte[]{-1,-1,-1,-1,-1,-1}, Arrays.copyOf(bytes, 6));
		for (int i = 6; i < bytes.length; i += 6) {
			assertArrayEquals(new byte[]{2,1,2,3,4,5}, Arrays.copyOfRange(bytes, i, i + 6));
		}
	}

	@Test
	void checksServerSettings() {
		assertEquals(MAC, new WolProperties(MAC.replace(':', '-'), null, null).mac());
		for (String invalid : new String[]{"bad", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff"}) {
			assertThrows(IllegalArgumentException.class, () -> new WolProperties(invalid, null, null));
		}
		assertThrows(IllegalArgumentException.class, () -> new WolProperties(MAC, "localhost", null));
		assertThrows(IllegalArgumentException.class, () -> new WolProperties(MAC, "localhost", 65536));
	}

	@Test
	void onlyExposesDeviceSummary() throws Exception {
		mvc.perform(get("/api/devices"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].id").value("main"))
				.andExpect(jsonPath("$.data[0].mac").doesNotExist())
				.andExpect(jsonPath("$.data[0].host").doesNotExist());
	}

	@Test
	void disabledByDefaultAndRejectsUnknownDevices() throws Exception {
		MockMvc disabled = api(new WolProperties("", null, null));
		disabled.perform(get("/api/devices")).andExpect(jsonPath("$.data").isEmpty());
		disabled.perform(post(WAKE).header("X-Wake-Request", "true")).andExpect(status().isNotFound());
		mvc.perform(get("/api/devices/other/status")).andExpect(status().isNotFound());
		mvc.perform(post("/api/devices/other/wake").header("X-Wake-Request", "true"))
				.andExpect(status().isNotFound());
		verifyNoInteractions(network);
	}

	@Test
	void onlyReportsOnlineOnSuccessfulProbe() throws Exception {
		String url = "/api/devices/main/status";
		api(new WolProperties(MAC, null, null)).perform(get(url)).andExpect(jsonPath("$.data").value("UNKNOWN"));
		verifyNoInteractions(network);
		when(network.responds("localhost", 1234)).thenReturn(false, true);
		mvc.perform(get(url)).andExpect(jsonPath("$.data").value("UNKNOWN"));
		mvc.perform(get(url)).andExpect(jsonPath("$.data").value("ONLINE"));
	}

	@Test
	void requiresExplicitWakeHeader() throws Exception {
		mvc.perform(post(WAKE)).andExpect(status().isBadRequest());
		mvc.perform(post(WAKE).header("X-Wake-Request", "false")).andExpect(status().isBadRequest());
		verifyNoInteractions(network);
	}

	@Test
	void sendsOnlyToConfiguredDeviceAndBlocksDuplicates() throws Exception {
		mvc.perform(post(WAKE).header("X-Wake-Request", "true").param("mac", "ignored"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data").value("PACKET_SENT"));
		mvc.perform(post(WAKE).header("X-Wake-Request", "true"))
				.andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));
		verify(network).wake(MAC);
	}

	@Test
	void failedSendCanBeRetried() throws Exception {
		doThrow(new IOException()).doNothing().when(network).wake(MAC);
		mvc.perform(post(WAKE).header("X-Wake-Request", "true"))
				.andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error").value("SERVICE_UNAVAILABLE"));
		mvc.perform(post(WAKE).header("X-Wake-Request", "true")).andExpect(status().isOk());
	}
}
