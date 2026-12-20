package com.scottsdicegame.backend.stats.controller;

import com.scottsdicegame.backend.auth.service.AuthenticationService;
import com.scottsdicegame.backend.api.validation.RequestTimeZone;
import com.scottsdicegame.backend.stats.dto.GameStatsResponse;
import com.scottsdicegame.backend.stats.service.GameStatsService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/stats")
public class GameStatsController {

    private final GameStatsService gameStatsService;

    public GameStatsController(GameStatsService gameStatsService) {
        this.gameStatsService = gameStatsService;
    }

    @GetMapping("/me")
    GameStatsResponse getMyStats(
            Authentication authentication,
            @RequestHeader(value = RequestTimeZone.HEADER, required = false) String timeZone
    ) {
        return gameStatsService.getForUser(userId(authentication), RequestTimeZone.parse(timeZone));
    }

    private static UUID userId(Authentication authentication) {
        return AuthenticationService.parseUserId(authentication.getName());
    }
}
