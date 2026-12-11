package com.harsh.exacollab.controller;

import com.harsh.exacollab.dto.AuthResponse;
import com.harsh.exacollab.dto.LoginRequest;
import com.harsh.exacollab.dto.RegisterRequest;
import com.harsh.exacollab.dto.UserResponse;
import com.harsh.exacollab.dto.WsTicketResponse;
import com.harsh.exacollab.entity.User;
import com.harsh.exacollab.repository.UserRepository;
import com.harsh.exacollab.security.AuthenticatedUserPrincipal;
import com.harsh.exacollab.security.JwtService;
import com.harsh.exacollab.security.SecurityUtils;
import com.harsh.exacollab.security.WsTicketService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final WsTicketService wsTicketService;

    public AuthController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            WsTicketService wsTicketService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.wsTicketService = wsTicketService;
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(@Valid @RequestBody RegisterRequest request) {
        String trimmedUsername = request.getUsername().trim();
        String usernameLower = trimmedUsername.toLowerCase(Locale.ROOT);

        if (userRepository.existsByUsernameLower(usernameLower)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "Username is already taken"));
        }

        User user = new User();
        user.setUsername(trimmedUsername);
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        User saved = userRepository.save(user);

        String token = jwtService.generateToken(saved.getId(), saved.getUsername());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new AuthResponse(token, new UserResponse(saved.getId(), saved.getUsername())));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request) {
        String usernameLower = request.getUsername().trim().toLowerCase(Locale.ROOT);
        User user = userRepository.findByUsernameLower(usernameLower).orElse(null);

        if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid username or password"));
        }

        String token = jwtService.generateToken(user.getId(), user.getUsername());
        return ResponseEntity.ok(new AuthResponse(token, new UserResponse(user.getId(), user.getUsername())));
    }

    @GetMapping("/me")
    public ResponseEntity<UserResponse> me(Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        return ResponseEntity.ok(new UserResponse(user.userId(), user.username()));
    }

    @PostMapping("/ws-ticket")
    public ResponseEntity<WsTicketResponse> issueWsTicket(Authentication authentication) {
        AuthenticatedUserPrincipal user = SecurityUtils.requireUser(authentication);
        WsTicketService.WsTicket ticket = wsTicketService.issueTicket(user.userId(), user.username());
        return ResponseEntity.ok(new WsTicketResponse(
                ticket.ticket(),
                ticket.clientId(),
                wsTicketService.getTicketTtlSeconds(),
                new UserResponse(user.userId(), user.username())
        ));
    }
}

