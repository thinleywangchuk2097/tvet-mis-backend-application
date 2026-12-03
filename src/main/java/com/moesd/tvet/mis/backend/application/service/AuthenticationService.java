package com.moesd.tvet.mis.backend.application.service;

import org.springframework.http.ResponseEntity;
import com.moesd.tvet.mis.backend.application.dto.AuthenticationRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public interface AuthenticationService {
	
	
	ResponseEntity<?> authenticate(AuthenticationRequest request, HttpServletRequest httpRequest);
	
	ResponseEntity<?> authByBhutanNDI(AuthenticationRequest request);
	

	void refreshToken(HttpServletRequest request, HttpServletResponse response);
}
