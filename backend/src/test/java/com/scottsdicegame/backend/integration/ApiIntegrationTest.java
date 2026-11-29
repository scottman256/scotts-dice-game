package com.scottsdicegame.backend.integration;

import com.scottsdicegame.backend.score.dto.ScoreSubmissionRequest;
import com.scottsdicegame.backend.score.model.ScoreCategories;
import com.scottsdicegame.backend.score.service.ScoreService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:file:./build/test-data/dice-integration-${random.uuid}",
                "spring.h2.console.enabled=false",
                "dice.seed-test-user=true",
                "dice.seed-admin-user=true",
                "dice.admin-password=admin",
                "dice.firebase.project-id="
        }
)
class ApiIntegrationTest {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("\\\"accessToken\\\":\\\"([^\\\"]+)\\\"");
    private static final String SCORECARD_410 = """
            {"ones":5,"twos":10,"threes":15,"fours":20,"fives":25,"sixes":30,"any":20,
             "allEven":0,"allOdd":0,"twoPair":20,"threeKind":0,"fourKind":0,"fullHouse":0,
             "miniStraight":0,"smallStraight":0,"largeStraight":50,"fiveKind":0,
             "fiveKindBonus":150,"firstRollFiveKind":0}
            """;
    private static final String SCORECARD_275 = """
            {"ones":5,"twos":10,"threes":15,"fours":20,"fives":25,"sixes":0,"any":25,
             "allEven":0,"allOdd":0,"twoPair":10,"threeKind":0,"fourKind":0,"fullHouse":0,
             "miniStraight":0,"smallStraight":0,"largeStraight":50,"fiveKind":75,
             "fiveKindBonus":0,"firstRollFiveKind":0}
            """;
    private static final String SCORECARD_675 = """
            {"ones":5,"twos":10,"threes":15,"fours":20,"fives":25,"sixes":0,"any":25,
             "allEven":0,"allOdd":0,"twoPair":10,"threeKind":0,"fourKind":0,"fullHouse":0,
             "miniStraight":0,"smallStraight":0,"largeStraight":50,"fiveKind":75,
             "fiveKindBonus":150,"firstRollFiveKind":250}
            """;

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ScoreService scoreService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void completedScorecardsAreReadableOnlyByTheirOwnerAndDoNotChangeSavedProgress() throws Exception {
        String owner = registerSummaryPlayer();
        String otherPlayer = registerSummaryPlayer();
        var submission = submitSummaryScore(owner, UUID.randomUUID(), 410, "golden", SCORECARD_410);
        String scoreId = extractJsonString(submission.body(), "id");
        var personalScores = objectMapper.readTree(get("/api/scores/me", owner).body());
        assertThat(personalScores.get(0).get("scoreId").asString()).isEqualTo(scoreId);
        String sessionBefore = get("/api/game-session", owner).body();
        String achievementsBefore = get("/api/achievements/me", owner).body();
        String path = "/api/scores/me/" + scoreId;

        var response = get(path, owner);

        assertThat(response.statusCode()).isEqualTo(200);
        var game = objectMapper.readTree(response.body());
        assertThat(game.get("scoreId").asString()).isEqualTo(scoreId);
        assertThat(game.get("score").asInt()).isEqualTo(410);
        assertThat(game.get("theme").asString()).isEqualTo("golden");
        assertThat(game.get("completedAt").asString()).isEqualTo(personalScores.get(0).get("completedAt").asString());
        assertThat(game.get("categoryScores")).isEqualTo(objectMapper.readTree(SCORECARD_410));
        assertThat(game.get("categoryScores").size()).isEqualTo(19);
        assertThat(game.get("scorecardAvailable").asBoolean()).isTrue();
        assertThat(get(path, null).statusCode()).isEqualTo(401);
        var forbidden = get(path, otherPlayer);
        var missing = get("/api/scores/me/" + UUID.randomUUID(), owner);
        assertThat(forbidden.statusCode()).isEqualTo(404);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(forbidden.body()).contains("\"code\":\"SCORE_NOT_FOUND\"").doesNotContain("categoryScores");
        assertThat(missing.body()).contains("\"code\":\"SCORE_NOT_FOUND\"");
        assertThat(get("/api/game-session", owner).body()).isEqualTo(sessionBefore);
        assertThat(get("/api/achievements/me", owner).body()).isEqualTo(achievementsBefore);
        assertThat(objectMapper.readTree(get("/api/scores/me", owner).body())).isEqualTo(personalScores);
    }

    @Test
    void historicalScoresWithoutCategoryDetailsRemainReadable() throws Exception {
        String owner = registerSummaryPlayer();
        var submission = submitSummaryScore(owner, UUID.randomUUID(), 275, "classic", SCORECARD_275);
        String scoreId = extractJsonString(submission.body(), "id");
        // Represent games saved before category scores and themes were recorded.
        jdbcTemplate.update("DELETE FROM completed_game_category_scores WHERE game_score_id = ?", UUID.fromString(scoreId));
        jdbcTemplate.update("UPDATE game_scores SET theme = NULL WHERE id = ?", UUID.fromString(scoreId));

        var response = get("/api/scores/me/" + scoreId, owner);

        assertThat(response.statusCode()).isEqualTo(200);
        var game = objectMapper.readTree(response.body());
        assertThat(game.get("score").asInt()).isEqualTo(275);
        assertThat(game.get("categoryScores").isEmpty()).isTrue();
        assertThat(game.get("theme").isNull()).isTrue();
        assertThat(game.get("scorecardAvailable").asBoolean()).isFalse();
    }

    @Test
    void statusEndpointIsPublicAndReportsAvailableManualAuthentication() throws Exception {
        HttpResponse<String> response = get("/api/public/status", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
        assertThat(response.body()).contains("\"manualAuthEnabled\":true");
        assertThat(response.body()).contains("\"socialAuthEnabled\":false");
        assertThat(response.body()).contains("\"enabledThemes\":[\"classic\"");
    }

    @Test
    void migrationsSeedTenNonLoginLeaderboardPlayersWithTheRequestedScores() throws Exception {
        List<String> names = jdbcTemplate.queryForList("""
                SELECT u.display_name
                FROM game_scores s
                JOIN user_accounts u ON u.id = s.user_id
                WHERE u.auth_provider = 'SYSTEM'
                ORDER BY s.score DESC
                """, String.class);
        List<Integer> scores = jdbcTemplate.queryForList("""
                SELECT s.score
                FROM game_scores s
                JOIN user_accounts u ON u.id = s.user_id
                WHERE u.auth_provider = 'SYSTEM'
                ORDER BY s.score DESC
                """, Integer.class);

        assertThat(names).containsExactly(
                "Sir Rolls-a-Lot",
                "Dicey McDiceface",
                "Pip Zeppelin",
                "Count Rollula",
                "Snake Eyes Malone",
                "Cubert von Chance",
                "The Rolling Scone",
                "Lady Luckbeard",
                "Rollbert Einstein",
                "Pipsqueak Prime"
        );
        assertThat(scores).containsExactly(499, 475, 450, 425, 400, 375, 350, 325, 300, 250);

        Integer credentialCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM user_accounts
                WHERE auth_provider = 'SYSTEM'
                  AND (username IS NOT NULL OR normalized_username IS NOT NULL OR password_hash IS NOT NULL)
                """, Integer.class);
        assertThat(credentialCount).isZero();

        Integer historicalDetailCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM completed_game_category_scores detail
                JOIN game_scores score ON score.id = detail.game_score_id
                JOIN user_accounts user_account ON user_account.id = score.user_id
                WHERE user_account.auth_provider = 'SYSTEM'
                """, Integer.class);
        assertThat(historicalDetailCount).isZero();

        HttpResponse<String> login = post("/api/auth/login", """
                {"username":"Sir Rolls-a-Lot","password":"anything"}
                """, null);
        assertThat(login.statusCode()).isEqualTo(401);
    }

    @Test
    void seededTestAccountCanLoginAndUseProtectedScoreEndpoints() throws Exception {
        HttpResponse<String> login = post("/api/auth/login", """
                {"identifier":"  TEST@TEST.COM  ","password":"test"}
                """, null);
        assertThat(login.statusCode()).isEqualTo(200);
        String token = extractToken(login.body());

        HttpResponse<String> firstScore = post("/api/scores", """
                {"gameId":"%s","score":410,"theme":"golden","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_410), token);
        assertThat(firstScore.statusCode()).isEqualTo(201);
        assertThat(firstScore.body()).contains("\"newHighScore\":true");

        HttpResponse<String> lowerScore = post("/api/scores", """
                {"gameId":"%s","score":275,"theme":"baseball","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_275), token);
        assertThat(lowerScore.statusCode()).isEqualTo(201);
        assertThat(lowerScore.body()).contains("\"newHighScore\":false");

        HttpResponse<String> personalScores = get("/api/scores/me", token);
        assertThat(personalScores.statusCode()).isEqualTo(200);
        assertThat(personalScores.body()).contains("\"rank\":1", "\"score\":410", "\"playerName\":\"test\"");
        assertThat(personalScores.body().indexOf("\"score\":410"))
                .isLessThan(personalScores.body().indexOf("\"score\":275"));

        HttpResponse<String> leaderboard = get("/api/scores/leaderboard", token);
        assertThat(leaderboard.statusCode()).isEqualTo(200);
        assertThat(leaderboard.body()).contains("\"score\":410");
        assertThat(leaderboard.body().indexOf("\"score\":425"))
                .isLessThan(leaderboard.body().indexOf("\"score\":410"));
        assertThat(leaderboard.body().indexOf("\"score\":410"))
                .isLessThan(leaderboard.body().indexOf("\"score\":400"));

        HttpResponse<String> stats = get("/api/stats/me", token);
        assertThat(stats.statusCode()).isEqualTo(200);
        assertThat(stats.body()).contains(
                "\"gamesPlayed\":2",
                "\"highScore\":410",
                "\"lowScore\":275",
                "\"averageScore\":342.5",
                "\"medianScore\":342.5",
                "\"activeDays\":1",
                "\"longestPlayStreak\":1",
                "\"favoriteTheme\":\"baseball\"",
                "\"averageScratchesPerGame\":9.5",
                "\"achievementsUnlocked\":4",
                "\"gamesAtLeast500\":0",
                "\"gamesAtLeast600\":0",
                "\"fiveOfAKindsScored\":2",
                "\"firstRollFiveOfAKinds\":0",
                "\"firstTopBonuses\":2",
                "\"secondTopBonuses\":1",
                "\"fiveOfAKindBonuses\":1",
                "\"totalPoints\":685"
        );

        HttpResponse<String> achievements = get("/api/achievements/me", token);
        assertThat(achievements.statusCode()).isEqualTo(200);
        assertThat(achievements.body()).contains(
                "\"capacity\":36",
                "\"key\":\"first-game\"",
                "\"key\":\"first-five-kind\"",
                "\"key\":\"golden-game\"",
                "\"key\":\"baseball-game\""
        );
        assertThat(achievements.body().indexOf("\"key\":\"first-game\""))
                .isLessThan(achievements.body().indexOf("\"key\":\"golden-game\""));
        assertThat(achievements.body().indexOf("\"key\":\"golden-game\""))
                .isLessThan(achievements.body().indexOf("\"key\":\"baseball-game\""));

        Integer persistedAchievementCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM user_achievements achievement
                JOIN user_accounts user_account ON user_account.id = achievement.user_id
                WHERE user_account.normalized_username = 'test'
                """,
                Integer.class
        );
        assertThat(persistedAchievementCount).isEqualTo(4);
    }

    @Test
    void compoundAndThemeAchievementsAreReconciledFromCompletedGameHistory() throws Exception {
        String username = "Achiever_" + UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> registration = post("/api/auth/register", """
                {"username":"%s","email":"%s@example.com","password":"DiceGame!2026","passwordConfirmation":"DiceGame!2026"}
                """.formatted(username, username.toLowerCase()), null);
        assertThat(registration.statusCode()).isEqualTo(201);
        String token = extractToken(registration.body());

        assertThat(post("/api/scores", """
                {"gameId":"%s","score":675,"theme":"world-traveler","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_675), token).statusCode()).isEqualTo(201);
        assertThat(post("/api/scores", """
                {"gameId":"%s","score":275,"theme":"halloween","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_275), token).statusCode()).isEqualTo(201);

        HttpResponse<String> beforeChristmas = get("/api/achievements/me", token);
        assertThat(beforeChristmas.body())
                .contains("\"key\":\"triple-crown\"", "\"key\":\"world-traveler-game\"")
                .doesNotContain("\"key\":\"holiday-wonder\"");

        assertThat(post("/api/scores", """
                {"gameId":"%s","score":275,"theme":"christmas","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_275), token).statusCode()).isEqualTo(201);
        assertThat(get("/api/achievements/me", token).body()).contains(
                "\"key\":\"triple-crown\"",
                "\"key\":\"world-traveler-game\"",
                "\"key\":\"holiday-wonder\""
        );

        jdbcTemplate.update("""
                DELETE FROM user_achievements
                WHERE user_id = (
                    SELECT id FROM user_accounts WHERE normalized_username = ?
                )
                """, username.toLowerCase());

        HttpResponse<String> reconciled = get("/api/achievements/me", token);
        assertThat(reconciled.body()).contains(
                "\"key\":\"triple-crown\"",
                "\"key\":\"world-traveler-game\"",
                "\"key\":\"holiday-wonder\""
        );
    }

    @Test
    void authenticatedUsersCanPersistOneGameAndThemeThenDeleteOnlyTheGame() throws Exception {
        HttpResponse<String> login = post("/api/auth/login", """
                {"username":"test","password":"test"}
                """, null);
        String token = extractToken(login.body());

        HttpResponse<String> theme = put("/api/game-session/theme", """
                {"theme":"cosmic-galaxy"}
                """, token);
        assertThat(theme.statusCode()).isEqualTo(200);
        assertThat(theme.body()).contains("\"theme\":\"cosmic-galaxy\"");

        UUID firstGameId = UUID.randomUUID();
        HttpResponse<String> firstSave = put("/api/game-session/game", """
                {
                  "gameId":"%s",
                  "dice":[6,6,3,2,1],
                  "heldDice":[true,true,false,false,false],
                  "rollCount":2,
                  "scores":{"ones":2},
                  "extraRollsUsed":1,
                  "status":"Roll 2 of 3. Hold dice or cash in.",
                  "statusTone":"normal"
                }
                """.formatted(firstGameId), token);
        assertThat(firstSave.statusCode()).isEqualTo(200);
        assertThat(firstSave.body()).contains(
                "\"gameId\":\"" + firstGameId + "\"",
                "\"dice\":[6,6,3,2,1]",
                "\"heldDice\":[true,true,false,false,false]",
                "\"scores\":{\"ones\":2}"
        );

        HttpResponse<String> restored = get("/api/game-session", token);
        assertThat(restored.statusCode()).isEqualTo(200);
        assertThat(restored.body()).contains(
                "\"theme\":\"cosmic-galaxy\"",
                "\"savedGame\":{",
                "\"gameId\":\"" + firstGameId + "\""
        );

        UUID replacementGameId = UUID.randomUUID();
        HttpResponse<String> replacement = put("/api/game-session/game", """
                {
                  "gameId":"%s",
                  "dice":[1,2,3,4,5],
                  "heldDice":[false,false,false,false,false],
                  "rollCount":1,
                  "scores":{},
                  "extraRollsUsed":0,
                  "status":"Roll 1 of 3.",
                  "statusTone":"normal"
                }
                """.formatted(replacementGameId), token);
        assertThat(replacement.statusCode()).isEqualTo(200);

        Integer savedGameCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM saved_games g
                JOIN user_accounts u ON u.id = g.user_id
                WHERE u.normalized_username = 'test'
                """, Integer.class);
        assertThat(savedGameCount).isEqualTo(1);
        assertThat(get("/api/game-session", token).body())
                .contains("\"gameId\":\"" + replacementGameId + "\"")
                .doesNotContain("\"gameId\":\"" + firstGameId + "\"");

        HttpResponse<String> deleted = delete("/api/game-session/game", token);
        assertThat(deleted.statusCode()).isEqualTo(204);
        assertThat(get("/api/game-session", token).body())
                .contains("\"theme\":\"cosmic-galaxy\"", "\"savedGame\":null");
    }

    @Test
    void newestThemesPassApiValidationAndDeepSeaAwardsItsAchievement() throws Exception {
        String username = "ThemePlayer_" + UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> registration = post("/api/auth/register", """
                {"username":"%s","email":"%s@example.com","password":"CandyIce!2026","passwordConfirmation":"CandyIce!2026"}
                """.formatted(username, username.toLowerCase()), null);
        assertThat(registration.statusCode()).isEqualTo(201);
        String token = extractToken(registration.body());

        HttpResponse<String> preference = put("/api/game-session/theme", """
                {"theme":"jungle-adventure"}
                """, token);
        assertThat(preference.statusCode()).isEqualTo(200);
        assertThat(preference.body()).contains("\"theme\":\"jungle-adventure\"");

        HttpResponse<String> score = post("/api/scores", """
                {"gameId":"%s","score":275,"theme":"deep-sea","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_275), token);
        assertThat(score.statusCode()).isEqualTo(201);

        assertThat(get("/api/game-session", token).body())
                .contains("\"theme\":\"jungle-adventure\"");
        assertThat(get("/api/achievements/me", token).body()).contains(
                "\"key\":\"deep-sea-game\"",
                "\"title\":\"Roll Beneath the Surface\""
        );
    }

    @Test
    void registrationRequiresAValidUniqueEmailAndEnforcesAccountRules() throws Exception {
        String username = "Player_" + UUID.randomUUID().toString().substring(0, 8);
        String email = username.toLowerCase() + "@example.com";
        HttpResponse<String> weakPassword = post("/api/auth/register", """
                {"username":"%s","email":"%s","password":"weak","passwordConfirmation":"weak"}
                """.formatted(username, email), null);
        assertThat(weakPassword.statusCode()).isEqualTo(400);
        assertThat(weakPassword.body()).contains("\"code\":\"WEAK_PASSWORD\"");

        HttpResponse<String> missingEmail = post("/api/auth/register", """
                {"username":"MissingEmail","password":"DiceGame!2026","passwordConfirmation":"DiceGame!2026"}
                """, null);
        assertThat(missingEmail.statusCode()).isEqualTo(400);
        assertThat(missingEmail.body()).contains("\"email\":\"Enter an email address.\"");

        HttpResponse<String> invalidEmail = post("/api/auth/register", """
                {"username":"InvalidEmail","email":"not-an-email","password":"DiceGame!2026","passwordConfirmation":"DiceGame!2026"}
                """, null);
        assertThat(invalidEmail.statusCode()).isEqualTo(400);
        assertThat(invalidEmail.body()).contains("\"email\":\"Enter a valid email address.\"");

        String registrationBody = """
                {"username":"%s","email":"%s","password":"DiceGame!2026","passwordConfirmation":"DiceGame!2026"}
                """.formatted(username, email.toUpperCase());
        HttpResponse<String> registered = post("/api/auth/register", registrationBody, null);
        assertThat(registered.statusCode()).isEqualTo(201);
        assertThat(registered.body())
                .contains("\"username\":\"" + username + "\"")
                .contains("\"email\":\"" + email.toUpperCase() + "\"");

        HttpResponse<String> duplicate = post("/api/auth/register", """
                {"username":"%s","email":"different@example.com","password":"Another!Pass2026","passwordConfirmation":"Another!Pass2026"}
                """.formatted(username.toUpperCase()), null);
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("\"code\":\"USERNAME_TAKEN\"");
        assertThat(duplicate.body()).contains("That username is already taken");

        HttpResponse<String> duplicateEmail = post("/api/auth/register", """
                {"username":"DifferentPlayer","email":"%s","password":"Another!Pass2026","passwordConfirmation":"Another!Pass2026"}
                """.formatted(email), null);
        assertThat(duplicateEmail.statusCode()).isEqualTo(409);
        assertThat(duplicateEmail.body()).contains("\"code\":\"EMAIL_TAKEN\"");
    }

    @Test
    void administratorCanManageThemesUsersScoresAndRestoreOriginalGameData() throws Exception {
        HttpResponse<String> adminLogin = post("/api/auth/login", """
                {"username":"admin","password":"admin"}
                """, null);
        assertThat(adminLogin.statusCode()).isEqualTo(200);
        assertThat(adminLogin.body()).contains("\"admin\":true", "\"email\":\"admin@admin.com\"");
        String adminToken = extractToken(adminLogin.body());

        String managedUsername = "Managed_" + UUID.randomUUID().toString().substring(0, 8);
        String managedEmail = managedUsername.toLowerCase() + "@example.com";
        HttpResponse<String> registration = post("/api/auth/register", """
                {"username":"%s","email":"%s","password":"DiceGame!2026","passwordConfirmation":"DiceGame!2026"}
                """.formatted(managedUsername, managedEmail), null);
        String managedToken = extractToken(registration.body());
        String managedUserId = extractJsonString(registration.body(), "id");

        assertThat(get("/api/admin/users", managedToken).statusCode()).isEqualTo(403);
        assertThat(get("/api/admin/users", adminToken).body())
                .contains("\"username\":\"" + managedUsername + "\"")
                .contains("\"email\":\"" + managedEmail + "\"")
                .doesNotContain("Sir Rolls-a-Lot");

        HttpResponse<String> playerScore = post("/api/scores", """
                {"gameId":"%s","score":410,"theme":"golden","categoryScores":%s}
                """.formatted(UUID.randomUUID(), SCORECARD_410), managedToken);
        String playerScoreId = extractJsonString(playerScore.body(), "id");
        assertThat(get("/api/achievements/me", managedToken).body()).contains("\"key\":\"golden-game\"");

        assertThat(delete("/api/admin/scores/" + playerScoreId, adminToken).statusCode()).isEqualTo(204);
        assertThat(get("/api/achievements/me", managedToken).body()).contains("\"achievements\":[]");

        HttpResponse<String> customScore = post("/api/admin/scores", """
                {"playerName":"Fishman","score":999}
                """, adminToken);
        assertThat(customScore.statusCode()).isEqualTo(201);
        String customScoreId = extractJsonString(customScore.body(), "scoreId");
        assertThat(get("/api/scores/leaderboard", adminToken).body())
                .contains("\"playerName\":\"Fishman\"", "\"score\":999");
        assertThat(delete("/api/admin/scores/" + customScoreId, adminToken).statusCode()).isEqualTo(204);
        assertThat(get("/api/scores/leaderboard", adminToken).body()).doesNotContain("Fishman");

        assertThat(put("/api/admin/users/" + managedUserId + "/password", """
                {"password":"ManagedPassword!2026","passwordConfirmation":"ManagedPassword!2026"}
                """, adminToken).statusCode()).isEqualTo(204);
        assertThat(put("/api/admin/users/" + managedUserId + "/email", """
                {"email":"managed.updated@example.com"}
                """, adminToken).statusCode()).isEqualTo(204);
        assertThat(get("/api/admin/users", adminToken).body())
                .contains("\"email\":\"managed.updated@example.com\"");
        assertThat(post("/api/auth/login", """
                {"username":"%s","password":"ManagedPassword!2026"}
                """.formatted(managedUsername), null).statusCode()).isEqualTo(200);
        assertThat(delete("/api/admin/users/" + managedUserId, adminToken).statusCode()).isEqualTo(204);
        assertThat(post("/api/auth/login", """
                {"username":"%s","password":"ManagedPassword!2026"}
                """.formatted(managedUsername), null).statusCode()).isEqualTo(401);

        HttpResponse<String> testLogin = post("/api/auth/login", """
                {"username":"test","password":"test"}
                """, null);
        assertThat(testLogin.body()).contains("\"email\":\"test@test.com\"");
        String testToken = extractToken(testLogin.body());
        assertThat(get("/api/admin/themes", adminToken).body()).contains(
                "\"id\":\"deep-sea\"",
                "\"id\":\"jungle-adventure\""
        );
        assertThat(put("/api/game-session/theme", """
                {"theme":"rainbow"}
                """, testToken).statusCode()).isEqualTo(200);
        assertThat(put("/api/admin/themes/rainbow", """
                {"enabled":false}
                """, adminToken).statusCode()).isEqualTo(200);
        assertThat(get("/api/game-session", testToken).body()).contains("\"theme\":\"classic\"");
        assertThat(put("/api/game-session/theme", """
                {"theme":"rainbow"}
                """, testToken).statusCode()).isEqualTo(400);
        assertThat(put("/api/admin/themes/classic", """
                {"enabled":false}
                """, adminToken).body()).contains("\"code\":\"CLASSIC_THEME_REQUIRED\"");
        assertThat(put("/api/admin/themes/rainbow", """
                {"enabled":true}
                """, adminToken).statusCode()).isEqualTo(200);

        assertThat(delete("/api/admin/scores/10000000-0000-4000-8000-000000000001", adminToken).statusCode())
                .isEqualTo(204);
        assertThat(get("/api/scores/leaderboard", adminToken).body()).doesNotContain("Sir Rolls-a-Lot");
        assertThat(post("/api/admin/scores", """
                {"playerName":"Fishman","score":999}
                """, adminToken).statusCode()).isEqualTo(201);

        HttpResponse<String> reset = post("/api/admin/game-data/reset", "", adminToken);
        assertThat(reset.statusCode()).isEqualTo(200);
        assertThat(reset.body()).contains("\"defaultsRestored\":1");
        assertThat(get("/api/scores/leaderboard", adminToken).body())
                .contains("Sir Rolls-a-Lot")
                .doesNotContain("Fishman");
        assertThat(get("/api/admin/users", adminToken).body()).contains("\"username\":\"admin\"");
    }

    @Test
    void protectedEndpointsRejectGuestRequests() throws Exception {
        HttpResponse<String> response = get("/api/scores/me", null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(get("/api/game-session", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/stats/me", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/achievements/me", null).statusCode()).isEqualTo(401);
    }

    @Test
    void scoreResponsesIncludePersonalRankAndOnlyAwardsEarnedByThatGame() throws Exception {
        String token = registerSummaryPlayer();
        var first = submitSummaryScore(token, UUID.randomUUID(), 410, "golden", SCORECARD_410);
        assertThat(first.body()).contains(
                "\"personalRank\":1", "\"totalGames\":1", "\"tiedRank\":false",
                "\"key\":\"first-game\"", "\"key\":\"golden-game\""
        );

        var lower = submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275);
        assertThat(lower.body()).contains(
                "\"personalRank\":2", "\"totalGames\":2", "\"tiedRank\":false",
                "\"unlockedAchievements\":[]"
        );
        var tied = submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275);
        assertThat(tied.body()).contains(
                "\"personalRank\":2", "\"totalGames\":3", "\"tiedRank\":true",
                "\"newHighScore\":false", "\"unlockedAchievements\":[]"
        );

        UUID bestGameId = UUID.randomUUID();
        var best = submitSummaryScore(token, bestGameId, 675, "classic", SCORECARD_675);
        assertThat(best.body()).contains(
                "\"personalRank\":1", "\"totalGames\":4", "\"newHighScore\":true",
                "\"key\":\"score-500\"", "\"key\":\"score-600\"", "\"key\":\"triple-crown\""
        ).doesNotContain("\"key\":\"first-game\"", "\"key\":\"golden-game\"");
        var retry = submitSummaryScore(token, bestGameId, 675, "classic", SCORECARD_675);
        assertThat(retry.body()).isEqualTo(best.body());

        // A different player's history and awards must not influence this response.
        var otherPlayer = submitSummaryScore(registerSummaryPlayer(), UUID.randomUUID(), 275, "classic", SCORECARD_275);
        assertThat(otherPlayer.body()).contains(
                "\"personalRank\":1", "\"totalGames\":1", "\"tiedRank\":false", "\"key\":\"first-game\""
        );
    }

    @Test
    void retroactivelyReconciledAwardsAreNotAnnouncedForTheWrongGame() throws Exception {
        String token = registerSummaryPlayer();
        UUID firstGameId = UUID.randomUUID();
        submitSummaryScore(token, firstGameId, 410, "golden", SCORECARD_410);
        jdbcTemplate.update("""
                DELETE FROM user_achievements
                WHERE user_id = (SELECT user_id FROM game_scores WHERE game_id = ?)
                """, firstGameId);

        var next = submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275);
        assertThat(next.body()).contains("\"unlockedAchievements\":[]", "\"totalGames\":2");
        assertThat(get("/api/achievements/me", token).body())
                .contains("\"key\":\"first-game\"", "\"key\":\"golden-game\"");
    }

    @Test
    void concurrentRetriesSaveOneGameAndReturnTheSameAwardsAndRanking() throws Exception {
        String token = registerSummaryPlayer();
        UUID gameId = UUID.randomUUID();
        HttpRequest request = HttpRequest.newBuilder(uri("/api/scores"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"gameId":"%s","score":410,"theme":"golden","categoryScores":%s}
                        """.formatted(gameId, SCORECARD_410)))
                .build();
        var first = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        assertThat(first.join().statusCode()).isEqualTo(201);
        assertThat(second.join().statusCode()).isEqualTo(201);
        assertThat(first.join().body()).isEqualTo(second.join().body())
                .contains("\"personalRank\":1", "\"totalGames\":1", "\"key\":\"first-game\"");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM game_scores WHERE game_id = ?", Integer.class, gameId
        )).isEqualTo(1);
    }

    @Test
    void scoreAndAchievementAwardsRollBackTogether() throws Exception {
        String token = registerSummaryPlayer();
        String userId = extractJsonString(get("/api/auth/me", token).body(), "id");
        UUID gameId = UUID.randomUUID();
        Map<String, Integer> categories = new LinkedHashMap<>();
        ScoreCategories.ALL.forEach(category -> categories.put(category, 0));
        var request = new ScoreSubmissionRequest(gameId, 0, "classic", categories);
        var transaction = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var result = scoreService.submit(UUID.fromString(userId), request, null);
            assertThat(result.unlockedAchievements()).isNotEmpty();
            throw new IllegalStateException("Rollback the completed game");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Rollback the completed game");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM game_scores WHERE game_id = ?", Integer.class, gameId
        )).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_achievements WHERE user_id = ?", Integer.class, UUID.fromString(userId)
        )).isZero();
    }

    private String registerSummaryPlayer() throws Exception {
        String username = "Summary_" + UUID.randomUUID().toString().substring(0, 8);
        var response = post("/api/auth/register", """
                {"username":"%s","email":"%s@example.com","password":"DiceGame!2026","passwordConfirmation":"DiceGame!2026"}
                """.formatted(username, username.toLowerCase()), null);
        assertThat(response.statusCode()).isEqualTo(201);
        return extractToken(response.body());
    }

    @Test
    void abandonedAndOrphanedIncompleteGamesDoNotAffectStatistics() throws Exception {
        String token = registerSummaryPlayer();
        submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275);
        String statsBefore = get("/api/stats/me", token).body();
        String scoresBefore = get("/api/scores/me", token).body();
        String achievementsBefore = get("/api/achievements/me", token).body();
        assertThat(put("/api/game-session/theme", "{\"theme\":\"vegas\"}", token).statusCode()).isEqualTo(200);
        var save = put("/api/game-session/game", """
                {"gameId":"%s","dice":[1,2,3,4,5],"heldDice":[true,false,false,false,false],
                 "rollCount":3,"scores":{"sixes":0,"fiveKind":75},"extraRollsUsed":1,
                 "status":"Choose a category.","statusTone":"normal"}
                """.formatted(UUID.randomUUID()), token);
        assertThat(save.statusCode()).isEqualTo(200);
        assertThat(get("/api/stats/me", token).body()).isEqualTo(statsBefore);
        assertThat(delete("/api/game-session/game", token).statusCode()).isEqualTo(204);
        assertThat(get("/api/game-session", token).body()).contains("\"savedGame\":null", "\"theme\":\"vegas\"");
        assertThat(get("/api/stats/me", token).body()).isEqualTo(statsBefore);
        assertThat(get("/api/scores/me", token).body()).isEqualTo(scoresBefore);
        assertThat(get("/api/achievements/me", token).body()).isEqualTo(achievementsBefore);

        // Represent an older implementation that left a partial scorecard in score history.
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", token).body(), "id"));
        UUID orphanId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO game_scores (id, game_id, user_id, score, new_personal_best, completed_at, theme)
                VALUES (?, ?, ?, 999, false, CURRENT_TIMESTAMP, 'golden')
                """, orphanId, UUID.randomUUID(), userId);
        jdbcTemplate.update("""
                INSERT INTO completed_game_category_scores (game_score_id, category_id, score)
                VALUES (?, 'fiveKind', 75)
                """, orphanId);
        assertThat(get("/api/stats/me", token).body()).isEqualTo(statsBefore);
        assertThat(get("/api/achievements/me", token).body()).isEqualTo(achievementsBefore);
    }

    @Test
    void adminActivityTracksFinishedGamesAndSavedProgressWithoutCountingPartialRecords() throws Exception {
        String admin = extractToken(post("/api/auth/login", "{\"username\":\"admin\",\"password\":\"admin\"}", null).body());
        String player = registerSummaryPlayer();
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", player).body(), "id"));
        var initial = adminUser(admin, userId);
        assertThat(initial.get("gamesPlayed").asInt()).isZero();
        assertThat(initial.get("lastPlayed").isNull()).isTrue();
        assertThat(initial.get("gameInProgress").asBoolean()).isFalse();
        UUID gameId = UUID.randomUUID();
        submitSummaryScore(player, gameId, 275, "classic", SCORECARD_275);
        String completedAt = adminUser(admin, userId).get("lastPlayed").asString();
        UUID partial = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO game_scores (id, game_id, user_id, score, new_personal_best, completed_at) VALUES (?, ?, ?, 999, false, CURRENT_TIMESTAMP)", partial, UUID.randomUUID(), userId);
        jdbcTemplate.update("INSERT INTO completed_game_category_scores (game_score_id, category_id, score) VALUES (?, 'fiveKind', 75)", partial);
        String saved = """
                {"gameId":"%s","dice":[1,2,3,4,5],"heldDice":[false,false,false,false,false],
                 "rollCount":1,"scores":{},"extraRollsUsed":0,"status":"Choose a category.","statusTone":"normal"}
                """.formatted(UUID.randomUUID());
        assertThat(put("/api/game-session/game", saved, player).statusCode()).isEqualTo(200);
        var active = adminUser(admin, userId);
        assertThat(active.get("gamesPlayed").asInt()).isOne();
        assertThat(active.get("gameInProgress").asBoolean()).isTrue();
        assertThat(java.time.Instant.parse(active.get("lastPlayed").asString())).isAfterOrEqualTo(java.time.Instant.parse(completedAt));
        // A completed game's leftover autosave must not look like a game still in progress.
        jdbcTemplate.update("UPDATE saved_games SET game_id = ? WHERE user_id = ?", gameId, userId);
        var stale = adminUser(admin, userId);
        assertThat(stale.get("gameInProgress").asBoolean()).isFalse();
        assertThat(stale.get("lastPlayed").asString()).isEqualTo(completedAt);
        assertThat(get("/api/admin/users/" + userId + "/scores", admin).body()).contains("999", "275");
    }

    @Test
    void adminScoreHistoryIsProtectedPaginatedAndSortedAcrossAllRecords() throws Exception {
        String admin = extractToken(post("/api/auth/login", "{\"username\":\"admin\",\"password\":\"admin\"}", null).body());
        String player = registerSummaryPlayer();
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", player).body(), "id"));
        String path = "/api/admin/users/" + userId + "/scores";
        assertThat(get(path, null).statusCode()).isEqualTo(401);
        assertThat(get(path, player).statusCode()).isEqualTo(403);
        assertThat(get("/api/admin/users/" + UUID.randomUUID() + "/scores", admin).statusCode()).isEqualTo(404);
        assertThat(objectMapper.readTree(get(path, admin).body()).get("totalScores").asInt()).isZero();
        for (int index = 0; index < 55; index++) {
            jdbcTemplate.update("INSERT INTO game_scores (id, game_id, user_id, score, new_personal_best, completed_at) VALUES (?, ?, ?, ?, false, ?)",
                    UUID.randomUUID(), UUID.randomUUID(), userId, index,
                    java.time.OffsetDateTime.parse("2026-01-01T00:00:00Z").plusDays(54 - index));
        }
        var latest = objectMapper.readTree(get(path, admin).body());
        assertThat(latest.get("scores").size()).isEqualTo(50);
        assertThat(latest.get("scores").get(0).get("score").asInt()).isZero();
        assertThat(latest.get("totalPages").asInt()).isEqualTo(2);
        assertThat(latest.get("totalScores").asInt()).isEqualTo(55);
        var next = objectMapper.readTree(get(path + "?page=1", admin).body());
        assertThat(next.get("scores").size()).isEqualTo(5);
        assertThat(next.get("scores").get(4).get("score").asInt()).isEqualTo(54);
        assertThat(objectMapper.readTree(get(path + "?sort=highest", admin).body()).get("scores").get(0).get("score").asInt()).isEqualTo(54);
        assertThat(objectMapper.readTree(get(path + "?sort=lowest", admin).body()).get("scores").get(0).get("score").asInt()).isZero();
        var oldest = objectMapper.readTree(get(path + "?sort=oldest", admin).body());
        assertThat(oldest.get("scores").get(0).get("score").asInt()).isEqualTo(54);
        assertThat(oldest.get("scores").get(49).get("score").asInt()).isEqualTo(5);
        var oldestNextPage = objectMapper.readTree(get(path + "?sort=oldest&page=1", admin).body());
        assertThat(oldestNextPage.get("scores").get(4).get("score").asInt()).isZero();
        assertThat(get(path + "?page=-1", admin).statusCode()).isEqualTo(400);
        assertThat(get(path + "?sort=invalid", admin).statusCode()).isEqualTo(400);
        assertThat(adminUser(admin, userId).get("gamesPlayed").asInt()).isEqualTo(55);
    }

    @Test
    void roleChangesRequireAnAdminAndTakeEffectOnExistingTokens() throws Exception {
        String admin = extractToken(post("/api/auth/login", "{\"username\":\"admin\",\"password\":\"admin\"}", null).body());
        String player = registerSummaryPlayer();
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", player).body(), "id"));
        String path = "/api/admin/users/" + userId + "/role";
        assertThat(put(path, "{\"admin\":true}", null).statusCode()).isEqualTo(401);
        assertThat(put(path, "{\"admin\":true}", player).statusCode()).isEqualTo(403);
        assertThat(put(path, "{}", admin).statusCode()).isEqualTo(400);
        assertThat(put(path, "{\"admin\":null}", admin).statusCode()).isEqualTo(400);
        UUID adminId = UUID.fromString(extractJsonString(get("/api/auth/me", admin).body(), "id"));
        assertThat(put("/api/admin/users/" + adminId + "/role", "{\"admin\":false}", admin).body()).contains("ADMIN_SELF_ROLE_CHANGE");
        assertThat(adminUser(admin, adminId).get("canChangeRole").asBoolean()).isFalse();
        assertThat(put("/api/admin/users/" + UUID.randomUUID() + "/role", "{\"admin\":true}", admin).statusCode()).isEqualTo(404);
        UUID system = jdbcTemplate.queryForObject("SELECT id FROM user_accounts WHERE auth_provider = 'SYSTEM' FETCH FIRST 1 ROW ONLY", UUID.class);
        assertThat(put("/api/admin/users/" + system + "/role", "{\"admin\":true}", admin).statusCode()).isEqualTo(404);
        assertThat(get("/api/admin/users/" + system + "/scores", admin).statusCode()).isEqualTo(404);
        assertThat(put(path, "{\"admin\":true}", admin).statusCode()).isEqualTo(204);
        assertThat(get("/api/admin/users", player).statusCode()).isEqualTo(200);
        assertThat(get("/api/auth/me", player).body()).contains("\"admin\":true");
        String username = extractJsonString(get("/api/auth/me", player).body(), "username");
        String promotedToken = extractToken(post("/api/auth/login", "{\"username\":\"" + username + "\",\"password\":\"DiceGame!2026\"}", null).body());
        assertThat(put(path, "{\"admin\":false}", admin).statusCode()).isEqualTo(204);
        assertThat(get("/api/admin/users", player).statusCode()).isEqualTo(403);
        assertThat(get("/api/admin/users", promotedToken).statusCode()).isEqualTo(403);
        // Social identities retain provider-managed credentials after promotion.
        jdbcTemplate.update("UPDATE user_accounts SET auth_provider = 'GOOGLE', external_subject = ?, username = NULL, normalized_username = NULL, password_hash = NULL WHERE id = ?", UUID.randomUUID().toString(), userId);
        assertThat(put(path, "{\"admin\":true}", admin).statusCode()).isEqualTo(204);
        var social = adminUser(admin, userId);
        assertThat(social.get("admin").asBoolean()).isTrue();
        assertThat(social.get("canChangePassword").asBoolean()).isFalse();
        assertThat(social.get("canChangeEmail").asBoolean()).isFalse();
    }

    @Test
    void concurrentAdminsCannotRevokeEachOther() throws Exception {
        String admin = extractToken(post("/api/auth/login", "{\"username\":\"admin\",\"password\":\"admin\"}", null).body());
        String first = registerSummaryPlayer();
        String second = registerSummaryPlayer();
        String firstPath = "/api/admin/users/" + extractJsonString(get("/api/auth/me", first).body(), "id") + "/role";
        String secondPath = "/api/admin/users/" + extractJsonString(get("/api/auth/me", second).body(), "id") + "/role";
        assertThat(put(firstPath, "{\"admin\":true}", admin).statusCode()).isEqualTo(204);
        assertThat(put(secondPath, "{\"admin\":true}", admin).statusCode()).isEqualTo(204);
        var start = new java.util.concurrent.CountDownLatch(1);
        var a = java.util.concurrent.CompletableFuture.supplyAsync(() -> revokeAfter(start, secondPath, first));
        var b = java.util.concurrent.CompletableFuture.supplyAsync(() -> revokeAfter(start, firstPath, second));
        start.countDown();
        assertThat(List.of(a.get(15, java.util.concurrent.TimeUnit.SECONDS), b.get(15, java.util.concurrent.TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(204, 403);
    }

    private int revokeAfter(java.util.concurrent.CountDownLatch start, String path, String token) {
        try { start.await(); return put(path, "{\"admin\":false}", token).statusCode(); }
        catch (Exception exception) { throw new RuntimeException(exception); }
    }

    private tools.jackson.databind.JsonNode adminUser(String token, UUID userId) throws Exception {
        for (var user : objectMapper.readTree(get("/api/admin/users", token).body())) {
            if (user.get("id").asString().equals(userId.toString())) return user;
        }
        throw new AssertionError("User missing: " + userId);
    }

    private HttpResponse<String> submitSummaryScore(
            String token, UUID gameId, int score, String theme, String categories
    ) throws Exception {
        var response = post("/api/scores", """
                {"gameId":"%s","score":%d,"theme":"%s","categoryScores":%s}
                """.formatted(gameId, score, theme, categories), token);
        assertThat(response.statusCode()).isEqualTo(201);
        return response;
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        authorize(request, token);
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body, String token)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        authorize(request, token);
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> put(String path, String body, String token)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body));
        authorize(request, token);
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(String path, String token)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).DELETE();
        authorize(request, token);
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void authorize(HttpRequest.Builder request, String token) {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static String extractToken(String body) {
        Matcher matcher = TOKEN_PATTERN.matcher(body);
        assertThat(matcher.find()).as("access token in response: %s", body).isTrue();
        return matcher.group(1);
    }

    private static String extractJsonString(String body, String field) {
        Pattern pattern = Pattern.compile("\\\"" + Pattern.quote(field) + "\\\":\\\"([^\\\"]+)\\\"");
        Matcher matcher = pattern.matcher(body);
        assertThat(matcher.find()).as("%s in response: %s", field, body).isTrue();
        return matcher.group(1);
    }

    @Test
    void calendarStatsAndAchievementsUseLocalMidnightAndRememberThePlayersZone() throws Exception {
        String token = registerSummaryPlayer();
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", token).body(), "id"));
        assertThat(jdbcTemplate.queryForObject("SELECT time_zone FROM user_accounts WHERE id = ?", String.class, userId))
                .isEqualTo("UTC");
        UUID first = UUID.fromString(extractJsonString(
                submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275).body(), "id"));
        UUID second = UUID.fromString(extractJsonString(
                submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275).body(), "id"));
        jdbcTemplate.update("UPDATE game_scores SET completed_at = ? WHERE id = ?", "2026-01-01T00:30:00Z", first);
        jdbcTemplate.update("UPDATE game_scores SET completed_at = ? WHERE id = ?", "2026-01-01T05:30:00Z", second);
        jdbcTemplate.update("DELETE FROM user_achievements WHERE user_id = ?", userId);

        var localStats = objectMapper.readTree(getWithTimeZone("/api/stats/me", token, "America/New_York").body());
        assertThat(localStats.get("activeDays").asInt()).isEqualTo(2);
        assertThat(localStats.get("longestPlayStreak").asInt()).isEqualTo(2);
        assertThat(localStats.get("achievementsUnlocked").asInt()).isEqualTo(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_achievements WHERE user_id = ?", Integer.class, userId));
        assertThat(localStats.get("achievementsUnlocked").asInt()).isPositive();
        assertThat(jdbcTemplate.queryForObject("SELECT time_zone FROM user_accounts WHERE id = ?", String.class, userId))
                .isEqualTo("America/New_York");

        var localAchievements = getWithTimeZone("/api/achievements/me", token, "America/New_York");
        assertThat(localAchievements.statusCode()).isEqualTo(200);
        assertThat(localAchievements.body()).contains("\"key\":\"new-years-day\"");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT qualifying_game_score_id FROM user_achievements
                WHERE user_id = ? AND achievement_key = 'new-years-day'
                """, UUID.class, userId)).isEqualTo(second);
        assertThat(objectMapper.readTree(get("/api/stats/me", token).body()).get("activeDays").asInt()).isEqualTo(2);

        var utcStats = objectMapper.readTree(getWithTimeZone("/api/stats/me", token, "UTC").body());
        assertThat(utcStats.get("activeDays").asInt()).isEqualTo(1);

        // Moving zones changes calendar statistics, but does not revoke an earned award.
        assertThat(getWithTimeZone("/api/achievements/me", token, "Pacific/Honolulu").body())
                .isEqualTo(localAchievements.body());
        assertThat(objectMapper.readTree(get("/api/stats/me", token).body()).get("activeDays").asInt()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT completed_at FROM game_scores WHERE id = ?",
                java.time.OffsetDateTime.class, first).toInstant()).isEqualTo(java.time.Instant.parse("2026-01-01T00:30:00Z"));
    }

    @Test
    void submissionsAndAdminRebuildsUseThePlayersZoneAndKeepRetriesIdempotent() throws Exception {
        String token = registerSummaryPlayer();
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", token).body(), "id"));
        UUID historical = UUID.fromString(extractJsonString(
                submitSummaryScore(token, UUID.randomUUID(), 275, "classic", SCORECARD_275).body(), "id"));
        jdbcTemplate.update("UPDATE game_scores SET completed_at = ? WHERE id = ?", "2026-01-02T04:00:00Z", historical);
        jdbcTemplate.update("DELETE FROM user_achievements WHERE user_id = ?", userId);
        UUID gameId = UUID.randomUUID();
        String body = """
                {"gameId":"%s","score":275,"theme":"classic","categoryScores":%s}
                """.formatted(gameId, SCORECARD_275);
        HttpRequest request = HttpRequest.newBuilder(uri("/api/scores"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("X-Time-Zone", "Pacific/Honolulu")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var submitted = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(submitted.statusCode()).isEqualTo(201);
        assertThat(submitted.body()).contains("\"unlockedAchievements\":[]");
        assertThat(httpClient.send(request, HttpResponse.BodyHandlers.ofString()).body()).isEqualTo(submitted.body());
        assertThat(get("/api/achievements/me", token).body()).contains("\"key\":\"new-years-day\"");
        assertThat(jdbcTemplate.queryForObject("SELECT time_zone FROM user_accounts WHERE id = ?", String.class, userId))
                .isEqualTo("Pacific/Honolulu");

        String admin = extractToken(post("/api/auth/login", "{\"username\":\"admin\",\"password\":\"admin\"}", null).body());
        var deletion = HttpRequest.newBuilder(uri("/api/admin/scores/" + extractJsonString(submitted.body(), "id")))
                .header("Authorization", "Bearer " + admin)
                .header("X-Time-Zone", "Asia/Tokyo").DELETE().build();
        assertThat(httpClient.send(deletion, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
        assertThat(get("/api/achievements/me", token).body()).contains("\"key\":\"new-years-day\"");
        assertThat(jdbcTemplate.queryForObject("SELECT time_zone FROM user_accounts WHERE id = ?", String.class, userId))
                .isEqualTo("Pacific/Honolulu");
    }

    @Test
    void invalidTimeZonesReturnAnActionableErrorWithoutSavingScoresOrChangingPreferences() throws Exception {
        String token = registerSummaryPlayer();
        UUID userId = UUID.fromString(extractJsonString(get("/api/auth/me", token).body(), "id"));
        for (String path : List.of("/api/stats/me", "/api/achievements/me")) {
            var response = getWithTimeZone(path, token, "America/Invalid");
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).contains("\"code\":\"INVALID_TIME_ZONE\"");
        }
        HttpRequest request = HttpRequest.newBuilder(uri("/api/scores"))
                .header("Authorization", "Bearer " + token)
                .header("X-Time-Zone", "America/Invalid")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"gameId":"%s","score":275,"theme":"classic","categoryScores":%s}
                        """.formatted(UUID.randomUUID(), SCORECARD_275))).build();
        var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"INVALID_TIME_ZONE\"");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM game_scores WHERE user_id = ?", Integer.class, userId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT time_zone FROM user_accounts WHERE id = ?", String.class, userId)).isEqualTo("UTC");
    }

    @Test
    void browserCorsPreflightsAllowTheTimeZoneHeader() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/api/stats/me"))
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization,x-time-zone")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
        var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Headers").orElseThrow().toLowerCase())
                .contains("authorization", "x-time-zone");
    }

    private HttpResponse<String> getWithTimeZone(String path, String token, String timeZone)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).header("X-Time-Zone", timeZone).GET();
        authorize(request, token);
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
