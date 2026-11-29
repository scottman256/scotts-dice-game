package com.scottsdicegame.backend.achievement.service;

import com.scottsdicegame.backend.achievement.catalog.AchievementCatalog;
import com.scottsdicegame.backend.achievement.dto.AchievementCollectionResponse;
import com.scottsdicegame.backend.achievement.dto.AchievementHintResponse;
import com.scottsdicegame.backend.achievement.entity.UserAchievement;
import com.scottsdicegame.backend.achievement.model.AchievementDefinition;
import com.scottsdicegame.backend.achievement.repository.UserAchievementRepository;
import com.scottsdicegame.backend.score.entity.GameScore;
import com.scottsdicegame.backend.score.model.ScoreCategories;
import com.scottsdicegame.backend.score.repository.GameScoreRepository;
import com.scottsdicegame.backend.user.entity.UserAccount;
import com.scottsdicegame.backend.user.repository.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyList;

class AchievementServiceTest {

    private UserAchievementRepository achievementRepository;
    private GameScoreRepository scoreRepository;
    private UserAccountRepository userRepository;
    private AchievementService achievementService;
    private UUID userId;

    @BeforeEach
    void setUp() {
        achievementRepository = mock(UserAchievementRepository.class);
        scoreRepository = mock(GameScoreRepository.class);
        userRepository = mock(UserAccountRepository.class);
        achievementService = new AchievementService(achievementRepository, scoreRepository, userRepository);
        userId = UUID.randomUUID();

        UserAccount user = mock(UserAccount.class);
        when(user.getId()).thenReturn(userId);
        when(user.getTimeZone()).thenReturn(ZoneId.of("UTC"));
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(scoreRepository.findByUserIdOrderByCompletedAtAscIdAsc(userId)).thenReturn(List.of());
    }

    @Test
    void returnsEveryUnearnedHintInCatalogOrderWithoutLockedTitlesOrImages() {
        AchievementCollectionResponse response = responseForKeys(List.of("first-game", "golden-game"));

        assertThat(response.capacity()).isEqualTo(36);
        assertThat(response.achievements()).extracting(achievement -> achievement.key())
                .containsExactly("first-game", "golden-game");
        assertThat(response.achievements()).extracting(achievement -> achievement.achievedAt())
                .containsExactly(Instant.EPOCH, Instant.EPOCH.plusSeconds(1));
        assertThat(response.lockedAchievements()).hasSize(34);
        assertThat(response.lockedAchievements())
                .extracting(AchievementHintResponse::unlockDescription)
                .startsWith(
                        "Complete 10 games.",
                        "Complete 100 games.",
                        "Complete 500 games.",
                        "Score your first 5 of a kind."
                )
                .contains(
                        "Score 500 total 5 of a kinds.",
                        "Complete games with both the Halloween and Christmas dice."
                )
                .doesNotContain(
                        "Complete your first game.",
                        "Complete a game with the Golden dice."
                );
        assertThat(response.lockedAchievements()).allSatisfy(hint ->
                assertThat(hint.unlockDescription()).isNotBlank());
    }

    @Test
    void revealsTheGrandMasterHintAfterTwentyFiveAchievements() {
        List<String> firstTwentyFiveKeys = AchievementCatalog.DEFINITIONS.stream()
                .limit(25)
                .map(AchievementDefinition::key)
                .toList();

        AchievementCollectionResponse beforeReveal = responseForKeys(firstTwentyFiveKeys.subList(0, 24));
        AchievementCollectionResponse afterReveal = responseForKeys(firstTwentyFiveKeys);

        assertLastHint(beforeReveal, "?????");
        assertLastHint(afterReveal, "Unlocked all 35 other achievements.");
    }

    @Test
    void definesExplicitUnlockCopyForEveryCatalogEntry() {
        assertThat(AchievementCatalog.DEFINITIONS)
                .hasSize(AchievementCatalog.DISPLAY_CAPACITY)
                .allSatisfy(definition -> assertThat(definition.unlockDescription()).isNotBlank());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reconciliationAndRebuildExcludePartialGamesButKeepLegacyAndCompleteGames(boolean rebuild) {
        UserAccount user = userRepository.findByIdForUpdate(userId).orElseThrow();
        Map<String, Integer> completeScores = new LinkedHashMap<>();
        ScoreCategories.ALL.forEach(category -> completeScores.put(category, 0));
        GameScore legacy = new GameScore(UUID.randomUUID(), user, 700, true);
        GameScore partial = new GameScore(UUID.randomUUID(), user, 999, true, Map.of("fiveKind", 75), "golden");
        GameScore complete = new GameScore(UUID.randomUUID(), user, 0, false, completeScores, "deep-sea");
        for (GameScore game : List.of(legacy, partial, complete)) {
            ReflectionTestUtils.setField(game, "completedAt", Instant.parse("2026-02-01T12:00:00Z"));
        }
        when(scoreRepository.findByUserIdOrderByCompletedAtAscIdAsc(userId)).thenReturn(List.of(legacy, partial, complete));
        when(achievementRepository.saveAll(anyList())).thenAnswer(invocation -> {
            List<UserAchievement> awards = invocation.getArgument(0);
            assertThat(awards).extracting(UserAchievement::getAchievementKey)
                    .contains("first-game", "score-500", "score-600", "deep-sea-game")
                    .doesNotContain("golden-game");
            return awards;
        });

        if (rebuild) achievementService.rebuildForUser(userId);
        else achievementService.reconcileForUser(userId, null);

        verify(achievementRepository).saveAll(anyList());
    }

    private AchievementCollectionResponse responseForKeys(List<String> keys) {
        List<UserAchievement> achievements = java.util.stream.IntStream.range(0, keys.size())
                .mapToObj(index -> earnedAchievement(keys.get(index), index))
                .toList();
        when(achievementRepository.findByUserId(userId)).thenReturn(achievements);
        return achievementService.reconcileForUser(userId, null);
    }

    private static UserAchievement earnedAchievement(String key, int index) {
        UserAchievement achievement = mock(UserAchievement.class);
        when(achievement.getAchievementKey()).thenReturn(key);
        when(achievement.getAchievedAt()).thenReturn(Instant.EPOCH.plusSeconds(index));
        return achievement;
    }

    private static void assertLastHint(
            AchievementCollectionResponse response,
            String expectedUnlockDescription
    ) {
        List<AchievementHintResponse> hints = response.lockedAchievements();
        assertThat(hints.get(hints.size() - 1).unlockDescription())
                .isEqualTo(expectedUnlockDescription);
    }
}
