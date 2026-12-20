# Scott's Dice Game backend

Spring Boot service for local/manual authentication, verified Firebase identities, users, resumable games, theme preferences, completed-game high scores, player statistics, and achievements. It uses a conventional controller/service/repository split, stateless signed access tokens, Spring Data JPA/Hibernate, Flyway migrations, and an automatically started H2 database. Flyway also installs ten non-login system players with initial leaderboard scores from 499 down to 250.

## Java package layout

Java code is grouped by feature under `com.scottsdicegame.backend` (`achievement`, `admin`, `api`, `auth`, `game`, `score`, `stats`, and `user`). Within each feature, use packages named for the role of the code:

- `controller` for HTTP endpoints.
- `service` for application services and their implementation helpers.
- `repository` for Spring Data repositories.
- `entity` for JPA entities and embeddable persistence types.
- `dto` for API request and response types.
- `model` for non-persistent domain types, enums, and scoring rules.
- `catalog` for predefined game, achievement, and leaderboard definitions.
- `event` for application events and their listeners.
- `validation` for reusable input validation and policies.
- `exception` for API exceptions and exception handlers.

Only create role packages when the feature has code for them. For example, score persistence lives in `score.entity.GameScore` and `score.repository.GameScoreRepository`, while its HTTP endpoint lives in `score.controller.ScoreController`. Shared Spring configuration remains in `config`, and the application entry point remains in the base package so component, entity, and repository scanning covers every feature.

Unit tests mirror the package of the class they test under `src/test/java`. Whole-application HTTP/H2 tests live in `com.scottsdicegame.backend.integration`.

## Run without Docker

```powershell
cd backend
.\gradlew.bat bootRun
```

The service listens on `http://localhost:8080`. Local data persists under `backend/data/`; delete that directory only when you intentionally want a fresh local database. The local seed accounts are `test` / `test` with `test@test.com` and administrator `admin` / `admin` with `admin@admin.com`.

After Java changes, stop the running backend with **Ctrl+C** and run `.\gradlew.bat bootRun` again. Building or testing the project does not reload an already-running backend. Vite refreshes frontend changes separately, so leaving the old backend running can cause newly added UI options (such as oldest-first score sorting) to be rejected.

New username accounts require a valid email address and can subsequently sign in with either their username or email. Both identifiers are matched case-insensitively. Email uniqueness is case-insensitive across username, Google, and Facebook accounts. Firebase email claims are validated and refreshed from the identity provider at sign-in; an administrator can update username-account emails, while provider-managed addresses remain read-only.

For the complete Docker deployment, use the root [`compose.yaml`](../compose.yaml) as documented in the [project README](../README.md). It builds this service as a non-root Java 17 container, connects it to the private H2 TCP service, and waits for database health before Spring Boot starts. The backend image is intentionally orchestrated through Compose rather than run alone because its Docker database hostname is provided there.

Important optional environment variables:

- `FIREBASE_PROJECT_ID` — enables verified Google/Facebook login for the matching Firebase project.
- `DICE_ALLOWED_ORIGINS` — comma-separated frontend origins; defaults to the local Vite origins.
- `DICE_JWT_SECRET` — Base64-encoded secret that decodes to at least 32 bytes. Always replace the development default outside local use.
- `DICE_ADMIN_PASSWORD` — password used only when bootstrapping the local administrator; defaults to `admin`. Set a strong value outside local H2 development.
- `DICE_DATABASE_URL`, `DICE_DATABASE_USERNAME`, `DICE_DATABASE_PASSWORD` — override H2 for another JDBC deployment.
- `DICE_SEED_TEST_USER=false`, `DICE_SEED_ADMIN_USER=false`, and `DICE_H2_CONSOLE_ENABLED=false` — disable local-only conveniences outside development. Disable admin seeding after provisioning production administration through your deployment process.

### Access the H2 console

With the backend running, open [http://localhost:8080/h2-console/](http://localhost:8080/h2-console/). If `SERVER_PORT` or the Compose `BACKEND_PORT` is set, replace `8080` with that port.

When the backend runs directly, connect with:

- **Driver Class:** `org.h2.Driver`
- **JDBC URL:** `jdbc:h2:file:./data/dicegame`
- **User Name:** `sa`
- **Password:** leave blank

The database file is stored at `backend/data/dicegame.mv.db`. If the relative JDBC URL does not resolve as expected, use the absolute form `jdbc:h2:file:C:/path/to/dice-app/backend/data/dicegame`. Do not include the `.mv.db` extension.

When the application runs through Docker Compose, use:

- **Driver Class:** `org.h2.Driver`
- **JDBC URL:** `jdbc:h2:tcp://database:9092/dicegame`
- **User Name:** `sa`
- **Password:** leave blank

The console initially displays H2's sample URL, `jdbc:h2:~/test`. Replace it with the appropriate application JDBC URL above; the sample points to a different database.

The console is enabled by default for local development. Set `DICE_H2_CONSOLE_ENABLED=false` outside development, and restart the backend after changing this setting. The H2 console is not intended to be exposed publicly.

## API

The [Bruno API collection](bruno/README.md) in `backend/bruno` includes every application endpoint, editable example bodies, response checks, and separate player/admin authentication. Open that folder in Bruno, copy `.env.example` to the Git-ignored `.env`, select **Local**, and run the login requests. It includes the existing unauthenticated `GET /api/public/status` health check.

Public endpoints:

- `GET /api/public/status`
- `POST /api/auth/register`
- `POST /api/auth/login`
- `POST /api/auth/firebase`

`POST /api/auth/login` accepts `identifier` (a username or email address) and `password`. The legacy `username` request property remains accepted for existing clients.

Bearer-token endpoints:

- `GET /api/auth/me`
- `POST /api/scores`
- `GET /api/scores/me`
- `GET /api/scores/me/{scoreId}`
- `GET /api/scores/leaderboard`
- `GET /api/stats/me`
- `GET /api/achievements/me`
- `GET /api/game-session`
- `PUT /api/game-session/theme`
- `PUT /api/game-session/game`
- `DELETE /api/game-session/game`

Administrator-role endpoints:

- `GET /api/admin/themes` and `PUT /api/admin/themes/{themeId}`
- `GET /api/admin/users`, `PUT /api/admin/users/{userId}/password`, `PUT /api/admin/users/{userId}/email`, and `DELETE /api/admin/users/{userId}`
- `GET /api/admin/users/{userId}/scores?page=0&sort=newest` (50 entries per page; sort: `newest`, `oldest`, `highest`, or `lowest`)
- `PUT /api/admin/users/{userId}/role` with `{ "admin": true }` or `{ "admin": false }`
- `POST /api/admin/scores`, `DELETE /api/admin/scores/{scoreId}`, and `POST /api/admin/game-data/reset`

The admin user list adds `gamesPlayed`, `lastPlayed`, `gameInProgress`, and `canChangeRole`, using bulk activity queries rather than per-user history requests. Counts include finished 19-category games and historical score-only entries; partial scorecards are excluded. Last played is the later of a finished game's timestamp and resumable progress activity. Empty saves and leftover saves for already-submitted games are not marked in progress. The history endpoint includes every stored score entry for review, with deterministic date/ID tie-breaking and bounded pages.

Admin authorization checks the current database role on every request rather than trusting an old token's role. Role changes and account deletion lock the requesting and target accounts in a consistent order and recheck authorization inside the transaction. Self-demotion and self-deletion are forbidden, preventing concurrent administrators from removing each other's access and leaving no admin. System identities cannot be promoted; migration V11 permits Google and Facebook administrators while retaining provider-managed credentials.

Each user can have one resumable game. Dice and in-progress category scores are stored in normalized child tables, while theme preferences remain available after a saved game is completed or deleted. New score submissions preserve their completed scorecard and completion theme. Stats exclude older score-only games, while the achievement engine replays all available history and can retroactively award milestones supported by the stored facts. Earned achievement keys and their qualifying games are persisted; definitions remain in a versionable catalog so future achievements can evaluate old data without one-off database backfills.

Game statistics require a complete, valid 19-category scorecard. Saved in-progress games and legacy partial scorecards are excluded. Achievement replay also excludes partial scorecards, while retaining support for older score-only entries. Starting over deletes only the player's resumable game through `DELETE /api/game-session/game`; it does not submit a score or alter completed game history.

`GET /api/scores/me/{scoreId}` retrieves the signed-in player's completed game, including `scoreId`, `score`, `completedAt`, `theme`, `categoryScores`, and `scorecardAvailable`. Missing scores and scores owned by another player both return `404 SCORE_NOT_FOUND`. Older entries without a full scorecard return `scorecardAvailable: false`; their final score remains available. Reading a past game does not modify current progress, preferences, or achievements, and its recorded theme remains available even if that theme is disabled for new games.

Classic is permanently available. Disabling another theme changes affected saved preferences to Classic and prevents new saves or completed games from using the disabled theme. Deleting a player's score rebuilds that player's achievements from the remaining completed-game history. A full game-data reset removes player scores, stats, achievements, and saved games without deleting accounts, then restores any missing original fictional leaderboard entries.

`POST /api/scores` returns `personalRank`, `totalGames`, `tiedRank`, and `unlockedAchievements` alongside the existing score fields. Rank is one plus the number of this player's saved scores strictly greater than the submitted score; ties share a rank, and the total includes the submitted game and older score-only games. Awards include only achievements whose persisted qualifying game is the submitted game, not milestones backfilled from earlier games. Score persistence and achievement reconciliation share one transaction, with a per-player lock serializing submissions. Retrying the same game ID returns its existing score and awards without counting or awarding it twice; ranking reflects the player's current history.

### Player time zones

The browser sends its current IANA time zone (for example, `America/New_York`) in `X-Time-Zone`. `POST /api/scores`, `GET /api/achievements/me`, and `GET /api/stats/me` use that zone to evaluate historical games by local calendar day, including daylight-saving transitions. This applies to active-day counts, longest play streaks, distinct-day achievements, and New Year's Day. Stored timestamps, chronological sorting, and token expiration remain UTC instants.

Score submissions, achievement reconciliation, and statistics requests remember the player's zone while holding the existing player lock. Statistics reconcile achievements first so the unlocked count reflects the same local calendar. Requests without the header use the saved zone; accounts without a detected zone start with UTC. Invalid headers return `400 INVALID_TIME_ZONE`. Normal zone changes preserve earned awards. When an administrator deletes a score, the achievement rebuild uses the player's saved zone rather than the administrator's zone. Migration V12 adds the zone preference to existing accounts.

## Tests and package

Run all unit and real HTTP/H2 integration tests with:

```powershell
.\gradlew.bat test
```

Run the same suite and enforce the 90% line-coverage requirement with:

```powershell
.\gradlew.bat check
```

JaCoCo writes its HTML report to `backend/build/reports/jacoco/test/html/`. The pull-request CI workflow uses `check`, so a test or coverage failure fails the backend status check.

Create the executable Spring Boot JAR with:

```powershell
.\gradlew.bat build
```

The packaged service is written under `backend/build/libs/`.
