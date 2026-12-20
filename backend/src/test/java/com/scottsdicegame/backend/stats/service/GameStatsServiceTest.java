package com.scottsdicegame.backend.stats.service;

import com.scottsdicegame.backend.achievement.repository.UserAchievementRepository;
import com.scottsdicegame.backend.achievement.service.AchievementService;
import com.scottsdicegame.backend.auth.service.AuthenticationService;
import com.scottsdicegame.backend.score.entity.GameScore;
import com.scottsdicegame.backend.score.model.ScoreCategories;
import com.scottsdicegame.backend.score.repository.GameScoreRepository;
import com.scottsdicegame.backend.stats.dto.GameStatsResponse;
import com.scottsdicegame.backend.user.entity.UserAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GameStatsServiceTest {

    private GameScoreRepository scoreRepository;
    private AuthenticationService authenticationService;
    private UserAchievementRepository achievementRepository;
    private AchievementService achievementService;
    private GameStatsService gameStatsService;
    private UUID userId;

    @BeforeEach
    void setUp() {
        scoreRepository = mock(GameScoreRepository.class);
        authenticationService = mock(AuthenticationService.class);
        achievementRepository = mock(UserAchievementRepository.class);
        achievementService = mock(AchievementService.class);
        gameStatsService = new GameStatsService(
                scoreRepository,
                authenticationService,
                achievementRepository,
                achievementService
        );
        userId = UUID.randomUUID();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"America/New_York", "UTC"})
    void reconcilesCalendarAwardsAndZoneBeforeLoadingAccountStateAndAchievementCount(String zoneName) {
        ZoneId requestedZone = zoneName == null ? null : ZoneId.of(zoneName);
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        user.changeTimeZone(ZoneId.of("Asia/Kathmandu"));
        when(authenticationService.requireUser(userId)).thenReturn(user);
        when(achievementRepository.countByUserId(userId)).thenReturn(7L);
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of());

        GameStatsResponse response = gameStatsService.getForUser(userId, requestedZone);

        assertThat(response.achievementsUnlocked()).isEqualTo(7);
        var calls = inOrder(achievementService, authenticationService, achievementRepository);
        calls.verify(achievementService).reconcileForUser(userId, requestedZone);
        calls.verify(authenticationService).requireUser(userId);
        calls.verify(achievementRepository).countByUserId(userId);
    }

    @Test
    void excludesOrphanedPartialScorecardsFromEveryGameStatistic() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 0, scorecard(Map.of()), "classic", "2026-08-01T12:00:00Z"),
                game(user, 999, Map.of("fiveKind", 75, "fiveKindBonus", 150), "golden", "2026-08-02T12:00:00Z"),
                game(user, 900, Map.of("firstRollFiveKind", 250), "golden", "2026-08-03T12:00:00Z")
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneOffset.UTC);

        assertThat(response.gamesPlayed()).isOne();
        assertThat(response.totalPoints()).isZero();
        assertThat(response.highScore()).isZero();
        assertThat(response.lowScore()).isZero();
        assertThat(response.averageScore()).isZero();
        assertThat(response.medianScore()).isZero();
        assertThat(response.activeDays()).isOne();
        assertThat(response.longestPlayStreak()).isOne();
        assertThat(response.favoriteTheme()).isEqualTo("classic");
        assertThat(response.averageScratchesPerGame()).isEqualTo(19);
        assertThat(response.gamesAtLeast500()).isZero();
        assertThat(response.gamesAtLeast600()).isZero();
        assertThat(response.fiveOfAKindsScored()).isZero();
        assertThat(response.firstRollFiveOfAKinds()).isZero();
        assertThat(response.fiveOfAKindBonuses()).isZero();
    }

    @Test
    void returnsEmptyStatisticsWhenHistoryContainsOnlyIncompleteScorecards() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                new GameScore(UUID.randomUUID(), user, 75, false, Map.of("fiveKind", 75))
        ));

        assertThat(gameStatsService.getForUser(userId, ZoneOffset.UTC)).isEqualTo(GameStatsResponse.empty());
    }

    @Test
    void returnsAnEmptyRecordWhenNoNewDetailedGamesHaveBeenCompleted() {
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of());

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneOffset.UTC);

        assertThat(response).isEqualTo(GameStatsResponse.empty());
        verify(authenticationService).requireUser(userId);
    }

    @Test
    void calculatesScoreDistributionBonusesAndFiveOfAKindCounts() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        Map<String, Integer> firstScores = scorecard(Map.ofEntries(
                Map.entry("ones", 5),
                Map.entry("twos", 10),
                Map.entry("threes", 15),
                Map.entry("fours", 20),
                Map.entry("fives", 25),
                Map.entry("sixes", 30),
                Map.entry("any", 20),
                Map.entry("twoPair", 20),
                Map.entry("largeStraight", 50),
                Map.entry("fiveKindBonus", 150),
                Map.entry("firstRollFiveKind", 250)
        ));
        Map<String, Integer> secondScores = scorecard(Map.ofEntries(
                Map.entry("ones", 5),
                Map.entry("twos", 10),
                Map.entry("threes", 15),
                Map.entry("fours", 20),
                Map.entry("fives", 25),
                Map.entry("any", 25),
                Map.entry("twoPair", 10),
                Map.entry("largeStraight", 50),
                Map.entry("fiveKind", 75)
        ));
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                new GameScore(UUID.randomUUID(), user, 660, true, firstScores),
                new GameScore(UUID.randomUUID(), user, 275, false, secondScores)
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneOffset.UTC);

        assertThat(response.gamesPlayed()).isEqualTo(2);
        assertThat(response.highScore()).isEqualTo(660);
        assertThat(response.lowScore()).isEqualTo(275);
        assertThat(response.averageScore()).isEqualTo(467.5);
        assertThat(response.medianScore()).isEqualTo(467.5);
        assertThat(response.fiveOfAKindsScored()).isEqualTo(3);
        assertThat(response.firstRollFiveOfAKinds()).isOne();
        assertThat(response.firstTopBonuses()).isEqualTo(2);
        assertThat(response.secondTopBonuses()).isEqualTo(1);
        assertThat(response.fiveOfAKindBonuses()).isEqualTo(1);
        assertThat(response.totalPoints()).isEqualTo(935);
    }

    @Test
    void calculatesActivityFavoriteThemeScratchesMilestonesAndAchievementCount() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        Map<String, Integer> scores = scorecard(Map.of("ones", 5));
        when(achievementRepository.countByUserId(userId)).thenReturn(7L);
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 499, scores, "classic", "2026-08-01T12:00:00Z"),
                game(user, 500, scores, "golden", "2026-08-02T12:00:00Z"),
                game(user, 600, scores, "classic", "2026-08-02T18:00:00Z"),
                game(user, 601, scores, "golden", "2026-08-04T12:00:00Z")
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneOffset.UTC);

        assertThat(response.activeDays()).isEqualTo(3);
        assertThat(response.longestPlayStreak()).isEqualTo(2);
        assertThat(response.favoriteTheme()).isEqualTo("golden");
        assertThat(response.averageScratchesPerGame()).isEqualTo(18.0);
        assertThat(response.achievementsUnlocked()).isEqualTo(7);
        assertThat(response.gamesAtLeast500()).isEqualTo(3);
        assertThat(response.gamesAtLeast600()).isEqualTo(2);
    }

    @Test
    void keepsUnlockedAchievementCountWhenThereAreNoTrackedGames() {
        when(achievementRepository.countByUserId(userId)).thenReturn(3L);
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of());

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneOffset.UTC);

        assertThat(response).isEqualTo(GameStatsResponse.empty(3));
    }

    @ParameterizedTest
    @CsvSource({
            "America/New_York, 2026-08-01T23:59:59Z, 2026-08-02T00:00:00Z, 1",
            "America/New_York, 2026-08-02T03:59:59Z, 2026-08-02T04:00:00Z, 2",
            "Asia/Tokyo, 2026-08-01T23:59:59Z, 2026-08-02T00:00:00Z, 1",
            "Asia/Kathmandu, 2026-08-01T18:14:59Z, 2026-08-01T18:15:00Z, 2",
            "Pacific/Kiritimati, 2026-08-01T09:59:59Z, 2026-08-01T10:00:00Z, 2"
    })
    void countsActiveDaysAndStreaksAcrossLocalMidnight(
            String timeZone,
            String firstCompletion,
            String secondCompletion,
            long expectedDays
    ) {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        Map<String, Integer> scores = scorecard(Map.of());
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 0, scores, "classic", firstCompletion),
                game(user, 0, scores, "classic", secondCompletion)
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneId.of(timeZone));

        assertThat(response.gamesPlayed()).isEqualTo(2);
        assertThat(response.activeDays()).isEqualTo(expectedDays);
        assertThat(response.longestPlayStreak()).isEqualTo(expectedDays);
    }

    @ParameterizedTest
    @CsvSource({
            "2026-03-07T05:00:00Z, 2026-03-08T05:00:00Z, 2026-03-09T04:00:00Z",
            "2026-10-31T04:00:00Z, 2026-11-01T04:00:00Z, 2026-11-02T05:00:00Z"
    })
    void countsConsecutiveCalendarDaysAcrossBothDaylightSavingTransitions(
            String firstCompletion,
            String secondCompletion,
            String thirdCompletion
    ) {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        Map<String, Integer> scores = scorecard(Map.of());
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 0, scores, "classic", thirdCompletion),
                game(user, 0, scores, "classic", firstCompletion),
                game(user, 0, scores, "classic", secondCompletion)
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneId.of("America/New_York"));

        assertThat(response.activeDays()).isEqualTo(3);
        assertThat(response.longestPlayStreak()).isEqualTo(3);
    }

    @Test
    void countsTheRepeatedDaylightSavingHourOnlyOnce() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        Map<String, Integer> scores = scorecard(Map.of());
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 0, scores, "classic", "2026-11-01T05:30:00Z"),
                game(user, 0, scores, "classic", "2026-11-01T06:30:00Z")
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneId.of("America/New_York"));

        assertThat(response.gamesPlayed()).isEqualTo(2);
        assertThat(response.activeDays()).isOne();
        assertThat(response.longestPlayStreak()).isOne();
    }

    @Test
    void usesTheSavedAccountTimeZoneWhenTheRequestOmitsIt() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        user.changeTimeZone(ZoneId.of("America/New_York"));
        when(authenticationService.requireUser(userId)).thenReturn(user);
        Map<String, Integer> scores = scorecard(Map.of());
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 0, scores, "classic", "2026-08-01T23:59:59Z"),
                game(user, 0, scores, "classic", "2026-08-02T00:00:00Z")
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, null);

        assertThat(response.activeDays()).isOne();
        assertThat(response.longestPlayStreak()).isOne();
    }

    @Test
    void usesTheRequestedZoneInsteadOfTheSavedAccountZone() {
        UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");
        user.changeTimeZone(ZoneId.of("America/New_York"));
        when(authenticationService.requireUser(userId)).thenReturn(user);
        Map<String, Integer> scores = scorecard(Map.of());
        when(scoreRepository.findStatTrackedByUserId(userId)).thenReturn(List.of(
                game(user, 0, scores, "classic", "2026-08-01T23:59:59Z"),
                game(user, 0, scores, "classic", "2026-08-02T00:00:00Z")
        ));

        GameStatsResponse response = gameStatsService.getForUser(userId, ZoneOffset.UTC);

        assertThat(response.activeDays()).isEqualTo(2);
        assertThat(response.longestPlayStreak()).isEqualTo(2);
    }

    private static GameScore game(
            UserAccount user,
            int total,
            Map<String, Integer> scores,
            String theme,
            String completedAt
    ) {
        GameScore game = new GameScore(UUID.randomUUID(), user, total, false, scores, theme);
        ReflectionTestUtils.setField(game, "completedAt", Instant.parse(completedAt));
        return game;
    }

    private static Map<String, Integer> scorecard(Map<String, Integer> scoredCategories) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        ScoreCategories.ALL.forEach(category -> scores.put(category, 0));
        scores.putAll(scoredCategories);
        return scores;
    }
}
