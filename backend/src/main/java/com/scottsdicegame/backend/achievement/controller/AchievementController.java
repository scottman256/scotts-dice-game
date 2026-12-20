package com.scottsdicegame.backend.achievement.controller;

import com.scottsdicegame.backend.achievement.dto.AchievementCollectionResponse;
import com.scottsdicegame.backend.achievement.service.AchievementService;
import com.scottsdicegame.backend.auth.service.AuthenticationService;
import com.scottsdicegame.backend.api.validation.RequestTimeZone;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/achievements")
public class AchievementController {

    private final AchievementService achievementService;

    public AchievementController(AchievementService achievementService) {
        this.achievementService = achievementService;
    }

    @GetMapping("/me")
    AchievementCollectionResponse getMine(
            Authentication authentication,
            @RequestHeader(value = RequestTimeZone.HEADER, required = false) String timeZone
    ) {
        return achievementService.reconcileForUser(userId(authentication), RequestTimeZone.parse(timeZone));
    }

    private static UUID userId(Authentication authentication) {
        return AuthenticationService.parseUserId(authentication.getName());
    }
}
