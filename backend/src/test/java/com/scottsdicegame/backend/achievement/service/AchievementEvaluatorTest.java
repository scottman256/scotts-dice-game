package com.scottsdicegame.backend.achievement.service;

import com.scottsdicegame.backend.achievement.catalog.AchievementCatalog;
import com.scottsdicegame.backend.achievement.model.AchievementDefinition;
import com.scottsdicegame.backend.achievement.model.AchievementUnlock;
import com.scottsdicegame.backend.score.entity.GameScore;
import com.scottsdicegame.backend.user.entity.UserAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AchievementEvaluatorTest {

    private final UserAccount user = UserAccount.manual("player", "player", "player@example.com", "encoded-password");

    @Test
    void retroactivelyAwardsMilestonesSupportedByLegacyScoreOnlyHistory() {
        List<GameScore> legacyHistory = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            legacyHistory.add(game(701, Map.of(), null));
        }

        Set<String> keys = keys(AchievementEvaluator.evaluate(legacyHistory, Set.of(), ZoneOffset.UTC));

        assertThat(keys).contains(
                "first-game",
                "games-10",
                "score-500",
                "score-600",
                "score-700",
                "ten-scores-500",
                "points-5000"
        );
        assertThat(keys).doesNotContain(
                "first-five-kind",
                "first-roll-five-kind",
                "points-10000",
                "points-25000",
                "golden-game",
                "baseball-game",
                "triple-crown",
                "world-traveler-game",
                "holiday-wonder",
                "deep-sea-game",
                "roll-call",
                "days-25",
                "days-50",
                "days-100",
                "days-250",
                "days-365",
                "new-years-day",
                "grand-master"
        );
    }

    @Test
    void evaluatesEveryCatalogAchievementAndNeverAwardsAnExistingKeyTwice() {
        List<GameScore> history = new ArrayList<>();
        Instant firstDay = Instant.parse("2026-01-01T12:00:00Z");
        history.add(game(99, detailedScores(), "golden", firstDay));
        history.add(game(1_000, detailedScores(), "baseball", firstDay.plus(1, ChronoUnit.DAYS)));
        history.add(game(1_000, detailedScores(), "world-traveler", firstDay.plus(2, ChronoUnit.DAYS)));
        history.add(game(1_000, detailedScores(), "deep-sea", firstDay.plus(3, ChronoUnit.DAYS)));
        history.add(game(1_000, detailedScores(), "halloween", firstDay.plus(4, ChronoUnit.DAYS)));
        history.add(game(1_000, detailedScores(), "christmas", firstDay.plus(5, ChronoUnit.DAYS)));
        for (int index = 0; index < 995; index++) {
            history.add(game(
                    1_000,
                    detailedScores(),
                    "classic",
                    firstDay.plus(index + 6L, ChronoUnit.DAYS)
            ));
        }

        List<AchievementUnlock> unlocks = AchievementEvaluator.evaluate(history, Set.of("first-game"), ZoneOffset.UTC);
        Set<String> keys = keys(unlocks);

        assertThat(AchievementCatalog.DEFINITIONS).hasSize(36);
        assertThat(AchievementCatalog.DISPLAY_CAPACITY).isEqualTo(36);
        assertThat(keys).hasSize(35).doesNotContain("first-game");
        assertThat(keys).containsAll(AchievementCatalog.DEFINITIONS.stream()
                .map(AchievementDefinition::key)
                .filter(key -> !key.equals("first-game"))
                .toList());
        assertQualifyingGame(unlocks, "grand-master", history.get(1000));
    }

    @Test
    void cumulativePointMilestonesUnlockOnTheirHistoricalCrossingGames() {
        List<GameScore> history = new ArrayList<>();
        for (int index = 0; index < 50; index++) {
            history.add(game(500, Map.of(), "classic"));
        }

        List<AchievementUnlock> unlocks = AchievementEvaluator.evaluate(history, Set.of(), ZoneOffset.UTC);

        assertThat(unlocks)
                .filteredOn(unlock -> unlock.definition().key().equals("points-5000"))
                .singleElement()
                .extracting(AchievementUnlock::qualifyingGame)
                .isSameAs(history.get(9));
        assertThat(unlocks)
                .filteredOn(unlock -> unlock.definition().key().equals("points-10000"))
                .singleElement()
                .extracting(AchievementUnlock::qualifyingGame)
                .isSameAs(history.get(19));
        assertThat(unlocks)
                .filteredOn(unlock -> unlock.definition().key().equals("points-25000"))
                .singleElement()
                .extracting(AchievementUnlock::qualifyingGame)
                .isSameAs(history.get(49));
    }

    @Test
    void tripleCrownRequiresAllThreeFiveKindScoresInTheSameGame() {
        List<GameScore> splitAcrossGames = List.of(
                game(300, Map.of("fiveKind", 75), "classic"),
                game(300, Map.of("fiveKindBonus", 150), "classic"),
                game(300, Map.of("firstRollFiveKind", 250), "classic")
        );

        assertThat(keys(AchievementEvaluator.evaluate(splitAcrossGames, Set.of(), ZoneOffset.UTC)))
                .doesNotContain("triple-crown");

        List<GameScore> historyWithTripleCrown = new ArrayList<>(splitAcrossGames);
        historyWithTripleCrown.add(game(675, detailedScores(), "classic"));

        assertThat(keys(AchievementEvaluator.evaluate(historyWithTripleCrown, Set.of(), ZoneOffset.UTC)))
                .contains("triple-crown");
    }

    @Test
    void themeAchievementsReplayHistoryAndHolidayWonderUnlocksOnTheSecondHoliday() {
        GameScore halloween = game(275, Map.of(), "halloween");
        GameScore worldTraveler = game(275, Map.of(), "world-traveler");
        GameScore christmas = game(275, Map.of(), "christmas");

        List<AchievementUnlock> beforeChristmas = AchievementEvaluator.evaluate(
                List.of(halloween, worldTraveler),
                Set.of(),
                ZoneOffset.UTC
        );
        assertThat(keys(beforeChristmas))
                .contains("world-traveler-game")
                .doesNotContain("holiday-wonder");

        List<AchievementUnlock> completeHistory = AchievementEvaluator.evaluate(
                List.of(halloween, worldTraveler, christmas),
                Set.of(),
                ZoneOffset.UTC
        );
        assertThat(keys(completeHistory)).contains("world-traveler-game", "holiday-wonder");
        assertThat(completeHistory.stream()
                .filter(unlock -> unlock.definition().key().equals("holiday-wonder"))
                .findFirst()
                .orElseThrow()
                .qualifyingGame()).isSameAs(christmas);
    }

    @Test
    void rollBeneathTheSurfaceUnlocksOnlyAfterADeepSeaGame() {
        GameScore jungle = game(275, Map.of(), "jungle-adventure");
        GameScore deepSea = game(275, Map.of(), "deep-sea");

        assertThat(keys(AchievementEvaluator.evaluate(List.of(jungle), Set.of(), ZoneOffset.UTC)))
                .doesNotContain("deep-sea-game");
        assertThat(keys(AchievementEvaluator.evaluate(List.of(jungle, deepSea), Set.of(), ZoneOffset.UTC)))
                .contains("deep-sea-game");
    }

    @Test
    void completionDayMilestonesUnlockOnTheirDistinctDayThresholds() {
        Instant firstDay = Instant.parse("2026-02-01T12:00:00Z");
        List<GameScore> history = new ArrayList<>();
        for (int index = 0; index < 365; index++) {
            history.add(game(
                    275,
                    Map.of(),
                    "classic",
                    firstDay.plus(index, ChronoUnit.DAYS)
            ));
        }

        List<GameScore> nineDistinctDays = new ArrayList<>(history.subList(0, 9));
        nineDistinctDays.add(game(275, Map.of(), "classic", firstDay.plus(2, ChronoUnit.HOURS)));

        assertThat(keys(AchievementEvaluator.evaluate(nineDistinctDays, Set.of(), ZoneOffset.UTC)))
                .doesNotContain("roll-call", "days-25", "days-50", "days-100", "days-250", "days-365");

        List<AchievementUnlock> unlocks = AchievementEvaluator.evaluate(history, Set.of(), ZoneOffset.UTC);
        assertQualifyingGame(unlocks, "roll-call", history.get(9));
        assertQualifyingGame(unlocks, "days-25", history.get(24));
        assertQualifyingGame(unlocks, "days-50", history.get(49));
        assertQualifyingGame(unlocks, "days-100", history.get(99));
        assertQualifyingGame(unlocks, "days-250", history.get(249));
        assertQualifyingGame(unlocks, "days-365", history.get(364));
        assertThat(keys(unlocks)).doesNotContain("grand-master");
    }

    @Test
    void grandMasterRequiresEveryPrerequisiteInReplayedGameHistory() {
        Set<String> persistedKeys = AchievementCatalog.DEFINITIONS.stream()
                .map(AchievementDefinition::key)
                .filter(key -> !key.equals("grand-master"))
                .collect(java.util.stream.Collectors.toSet());

        assertThat(keys(AchievementEvaluator.evaluate(
                List.of(game(275, Map.of(), "classic")),
                persistedKeys,
                ZoneOffset.UTC
        ))).doesNotContain("grand-master");
    }

    @Test
    void newYearNewRollUnlocksOnlyOnJanuaryFirst() {
        GameScore beforeNewYear = game(
                275,
                Map.of(),
                "classic",
                Instant.parse("2025-12-31T23:59:59Z")
        );
        GameScore newYearsDay = game(
                275,
                Map.of(),
                "classic",
                Instant.parse("2026-01-01T00:00:00Z")
        );
        GameScore afterNewYear = game(
                275,
                Map.of(),
                "classic",
                Instant.parse("2026-01-02T00:00:00Z")
        );

        assertThat(keys(AchievementEvaluator.evaluate(List.of(beforeNewYear, afterNewYear), Set.of(), ZoneOffset.UTC)))
                .doesNotContain("new-years-day");

        List<AchievementUnlock> unlocks = AchievementEvaluator.evaluate(
                List.of(beforeNewYear, newYearsDay, afterNewYear),
                Set.of(),
                ZoneOffset.UTC
        );
        assertQualifyingGame(unlocks, "new-years-day", newYearsDay);
    }

    @ParameterizedTest
    @CsvSource({
            "America/New_York",
            "Pacific/Pago_Pago",
            "Pacific/Kiritimati",
            "Asia/Kathmandu"
    })
    void newYearNewRollUsesThePlayersLocalJanuaryFirst(String zoneName) {
        ZoneId timeZone = ZoneId.of(zoneName);
        Instant newYear = LocalDate.of(2026, 1, 1).atStartOfDay(timeZone).toInstant();
        Instant januarySecond = LocalDate.of(2026, 1, 2).atStartOfDay(timeZone).toInstant();
        GameScore beforeNewYear = game(275, Map.of(), "classic", newYear.minusNanos(1));
        GameScore newYearsDay = game(275, Map.of(), "classic", newYear);
        GameScore afterNewYear = game(275, Map.of(), "classic", januarySecond);

        assertThat(keys(AchievementEvaluator.evaluate(
                List.of(beforeNewYear, afterNewYear), Set.of(), timeZone
        ))).doesNotContain("new-years-day");

        assertQualifyingGame(AchievementEvaluator.evaluate(
                List.of(beforeNewYear, newYearsDay, afterNewYear), Set.of(), timeZone
        ), "new-years-day", newYearsDay);
    }

    @ParameterizedTest
    @CsvSource({
            "America/New_York",
            "Pacific/Kiritimati",
            "Asia/Kathmandu"
    })
    void completionDaysAdvanceAtLocalMidnightEvenWithinTheSameUtcDay(String zoneName) {
        ZoneId timeZone = ZoneId.of(zoneName);
        List<GameScore> history = firstEightDays(timeZone);
        Instant localMidnight = LocalDate.of(2026, 2, 10).atStartOfDay(timeZone).toInstant();
        GameScore ninthDay = game(275, Map.of(), "classic", localMidnight.minusNanos(1));
        GameScore tenthDay = game(275, Map.of(), "classic", localMidnight);
        history.add(ninthDay);

        assertThat(keys(AchievementEvaluator.evaluate(history, Set.of(), timeZone)))
                .doesNotContain("roll-call");

        history.add(tenthDay);
        assertQualifyingGame(AchievementEvaluator.evaluate(history, Set.of(), timeZone), "roll-call", tenthDay);
        assertThat(keys(AchievementEvaluator.evaluate(history, Set.of(), ZoneOffset.UTC)))
                .doesNotContain("roll-call");
    }

    @ParameterizedTest
    @CsvSource({
            "America/New_York, 2026-03-08",
            "America/New_York, 2026-11-01",
            "Pacific/Kiritimati, 2026-02-10",
            "Asia/Kathmandu, 2026-02-10"
    })
    void oneLocalDayCountsOnceAcrossUtcMidnightAndDaylightSavingChanges(String zoneName, String date) {
        ZoneId timeZone = ZoneId.of(zoneName);
        LocalDate localDay = LocalDate.parse(date);
        List<GameScore> history = firstEightDays(timeZone);
        history.add(game(275, Map.of(), "classic", localDay.atStartOfDay(timeZone).toInstant()));
        history.add(game(275, Map.of(), "classic", localDay.plusDays(1).atStartOfDay(timeZone)
                .toInstant().minusNanos(1)));

        assertThat(keys(AchievementEvaluator.evaluate(history, Set.of(), timeZone)))
                .doesNotContain("roll-call");
        assertThat(keys(AchievementEvaluator.evaluate(history, Set.of(), ZoneOffset.UTC)))
                .contains("roll-call");
    }

    private List<GameScore> firstEightDays(ZoneId timeZone) {
        List<GameScore> history = new ArrayList<>();
        for (int day = 1; day <= 8; day++) {
            history.add(game(275, Map.of(), "classic", LocalDate.of(2026, 2, day)
                    .atTime(12, 0).atZone(timeZone).toInstant()));
        }
        return history;
    }

    private GameScore game(int score, Map<String, Integer> categoryScores, String theme) {
        return new GameScore(UUID.randomUUID(), user, score, false, categoryScores, theme);
    }

    private GameScore game(
            int score,
            Map<String, Integer> categoryScores,
            String theme,
            Instant completedAt
    ) {
        GameScore game = game(score, categoryScores, theme);
        ReflectionTestUtils.setField(game, "completedAt", completedAt);
        return game;
    }

    private static Map<String, Integer> detailedScores() {
        return Map.of(
                "largeStraight", 50,
                "fiveKind", 75,
                "fiveKindBonus", 150,
                "firstRollFiveKind", 250
        );
    }

    private static Set<String> keys(List<AchievementUnlock> unlocks) {
        return unlocks.stream().map(unlock -> unlock.definition().key()).collect(java.util.stream.Collectors.toSet());
    }

    private static void assertQualifyingGame(
            List<AchievementUnlock> unlocks,
            String achievementKey,
            GameScore expectedGame
    ) {
        assertThat(unlocks)
                .filteredOn(unlock -> unlock.definition().key().equals(achievementKey))
                .singleElement()
                .extracting(AchievementUnlock::qualifyingGame)
                .isSameAs(expectedGame);
    }
}
