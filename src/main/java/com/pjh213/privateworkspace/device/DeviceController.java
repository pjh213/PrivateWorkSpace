package com.pjh213.privateworkspace.device;

import java.util.List;

import com.pjh213.privateworkspace.global.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/devices")
class DeviceController {

	private final DeviceService service;

	DeviceController(DeviceService service) {
		this.service = service;
	}

	@GetMapping
	ApiResponse<List<DeviceService.Device>> devices() {
		return ApiResponse.ok(service.devices());
	}

	@GetMapping("/{id}/status")
	ApiResponse<DeviceService.Status> status(@PathVariable String id) {
		return ApiResponse.ok(service.status(id));
	}

	@PostMapping("/{id}/wake")
	ApiResponse<String> wake(@PathVariable String id, @RequestHeader("X-Wake-Request") String confirmation) {
		if (!"true".equals(confirmation)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		service.wake(id);
		return ApiResponse.ok("PACKET_SENT");
	}
}
