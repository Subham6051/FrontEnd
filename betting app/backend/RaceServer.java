import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RaceServer {
    private static final RaceService service = new RaceService();

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/", RaceServer::handle);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        System.out.println("Race API listening on http://localhost:" + port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        String userId = exchange.getRequestHeaders().getFirst("X-User-Id");
        if (userId == null) userId = "demo-1";
        try {
            if (path.equals("/api/state") && method.equals("GET")) {
                respond(exchange, 200, service.stateJson(userId));
            } else if (path.equals("/api/races") && method.equals("POST")) {
                int count = integerField(readBody(exchange), "participants");
                respond(exchange, 201, service.createRace(count, userId));
            } else if (path.equals("/api/bets") && method.equals("POST")) {
                String body = readBody(exchange);
                respond(exchange, 200, service.placeBet(userId, stringField(body, "participantId"), decimalField(body, "amount")));
            } else if (path.equals("/api/races/start") && method.equals("POST")) {
                respond(exchange, 200, service.startRace(userId));
            } else if (path.equals("/api/races/finish") && method.equals("POST")) {
                respond(exchange, 200, service.finishRace(userId));
            } else {
                respond(exchange, 404, "{\"error\":\"Endpoint not found.\"}");
            }
        } catch (IllegalArgumentException error) {
            respond(exchange, 400, jsonError(error.getMessage()));
        } catch (IllegalStateException error) {
            respond(exchange, 409, jsonError(error.getMessage()));
        } finally {
            exchange.close();
        }
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static int integerField(String body, String field) {
        Matcher matcher = Pattern.compile("\"" + field + "\"\\s*:\\s*(\\d+)(?![\\d.])").matcher(body);
        if (!matcher.find()) throw new IllegalArgumentException("A valid participant count is required.");
        return Integer.parseInt(matcher.group(1));
    }

    private static String stringField(String body, String field) {
        Matcher matcher = Pattern.compile("\"" + field + "\"\\s*:\\s*\"([^\"]+)\"").matcher(body);
        if (!matcher.find()) throw new IllegalArgumentException("A participant must be selected.");
        return matcher.group(1);
    }

    private static BigDecimal decimalField(String body, String field) {
        Matcher matcher = Pattern.compile("\"" + field + "\"\\s*:\\s*(-?\\d+(?:\\.\\d{1,2})?)(?![\\d.])").matcher(body);
        if (!matcher.find()) throw new IllegalArgumentException("A valid bet amount is required.");
        return new BigDecimal(matcher.group(1)).setScale(2, RoundingMode.UNNECESSARY);
    }

    private static String jsonError(String message) {
        return "{\"error\":\"" + escape(message) + "\"}";
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final class RaceService {
        private static final String[] NAMES = {
                "Comet", "Juniper", "Copper", "Bluebell", "Dash", "Marigold", "Rocket", "Clover"
        };
        private static final String[] COLORS = {
                "#ef7d63", "#6ea5e8", "#e7b857", "#a68adb", "#58ae8a", "#e17da4", "#64b9c5", "#a5b958"
        };
        private static final BigDecimal PAYOUT_RATE = new BigDecimal("0.80");
        private static final BigDecimal STARTING_WALLET = new BigDecimal("500.00");
        private final SecureRandom random = new SecureRandom();
        private final Map<String, Player> players = new LinkedHashMap<>();
        private Race race;

        private RaceService() {
            players.put("demo-1", new Player("demo-1", "Alex"));
            players.put("demo-2", new Player("demo-2", "Sam"));
            players.put("demo-3", new Player("demo-3", "Jordan"));
        }

        synchronized String stateJson(String userId) {
            return state(userId);
        }

        synchronized String createRace(int count, String userId) {
            Player currentPlayer = player(userId);
            if (count < 2 || count > NAMES.length) {
                throw new IllegalArgumentException("Choose between 2 and 8 participants.");
            }
            if (race != null && (race.status.equals("RACING") || (race.status.equals("BETTING") && !race.bets.isEmpty()))) {
                throw new IllegalStateException("Finish the current race before creating another one.");
            }
            race = new Race(count);
            return state(currentPlayer.id);
        }

        synchronized String placeBet(String userId, String participantId, BigDecimal amount) {
            Player currentPlayer = player(userId);
            requireRace("BETTING");
            if (race.betFor(currentPlayer.id) != null) throw new IllegalStateException("This player has already placed a bet in this race.");
            if (race.participants.stream().noneMatch(runner -> runner.id.equals(participantId))) {
                throw new IllegalArgumentException("That participant is not in this race.");
            }
            if (amount.signum() <= 0) throw new IllegalArgumentException("Your bet must be greater than zero.");
            if (amount.compareTo(currentPlayer.wallet) > 0) throw new IllegalArgumentException("Your bet is larger than your wallet balance.");
            currentPlayer.wallet = currentPlayer.wallet.subtract(amount);
            race.bets.add(new Bet(currentPlayer.id, participantId, amount));
            race.totalPool = race.totalPool.add(amount);
            return state(currentPlayer.id);
        }

        synchronized String startRace(String userId) {
            Player currentPlayer = player(userId);
            requireRace("BETTING");
            if (race.bets.isEmpty()) throw new IllegalStateException("At least one player must place a bet before starting the race.");
            race.winnerId = race.participants.get(random.nextInt(race.participants.size())).id;
            race.status = "RACING";
            return state(currentPlayer.id);
        }

        synchronized String finishRace(String userId) {
            Player currentPlayer = player(userId);
            requireRace("RACING");
            race.status = "FINISHED";
            BigDecimal winningStake = race.bets.stream()
                    .filter(bet -> bet.participantId.equals(race.winnerId))
                    .map(bet -> bet.amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (winningStake.signum() > 0) {
                BigDecimal bonusPool = race.totalPool.multiply(PAYOUT_RATE);
                for (Bet bet : race.bets) {
                    if (!bet.participantId.equals(race.winnerId)) continue;
                    bet.bonus = bonusPool.multiply(bet.amount).divide(winningStake, 2, RoundingMode.DOWN);
                    bet.payout = bet.amount.add(bet.bonus);
                    Player winner = player(bet.userId);
                    winner.wallet = winner.wallet.add(bet.payout);
                }
            }
            return state(currentPlayer.id);
        }

        private Player player(String userId) {
            Player player = players.get(userId);
            if (player == null) throw new IllegalArgumentException("Choose a valid demo player.");
            return player;
        }

        private void requireRace(String expectedStatus) {
            if (race == null) throw new IllegalStateException("Create a race before placing a bet.");
            if (!race.status.equals(expectedStatus)) {
                throw new IllegalStateException(expectedStatus.equals("BETTING")
                        ? "This race is no longer accepting bets."
                        : "The race has not started yet.");
            }
        }

        private String state(String userId) {
            Player currentPlayer = player(userId);
            StringBuilder usersJson = new StringBuilder("[");
            boolean first = true;
            for (Player player : players.values()) {
                if (!first) usersJson.append(',');
                first = false;
                usersJson.append("{\"id\":\"").append(player.id).append("\",\"name\":\"").append(player.name).append("\"}");
            }
            usersJson.append(']');
            return "{\"wallet\":" + currentPlayer.wallet.toPlainString()
                    + ",\"userId\":\"" + currentPlayer.id
                    + "\",\"users\":" + usersJson
                    + ",\"race\":" + (race == null ? "null" : race.toJson(userId)) + "}";
        }

        private static final class Player {
            private final String id;
            private final String name;
            private BigDecimal wallet = STARTING_WALLET;

            private Player(String id, String name) {
                this.id = id;
                this.name = name;
            }
        }

        private static final class Race {
            private final String id = UUID.randomUUID().toString();
            private final List<Runner> participants = new ArrayList<>();
            private final List<Bet> bets = new ArrayList<>();
            private String status = "BETTING";
            private String winnerId;
            private BigDecimal totalPool = new BigDecimal("0.00");

            private Race(int count) {
                for (int i = 0; i < count; i++) {
                    participants.add(new Runner("runner-" + (i + 1), NAMES[i], COLORS[i]));
                }
            }

            private Bet betFor(String userId) {
                return bets.stream().filter(bet -> bet.userId.equals(userId)).findFirst().orElse(null);
            }

            private BigDecimal potentialBonus(String userId) {
                Bet ownBet = betFor(userId);
                if (ownBet == null) return BigDecimal.ZERO.setScale(2);
                BigDecimal sameRunnerStake = bets.stream()
                        .filter(bet -> bet.participantId.equals(ownBet.participantId))
                        .map(bet -> bet.amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                return totalPool.multiply(PAYOUT_RATE).multiply(ownBet.amount)
                        .divide(sameRunnerStake, 2, RoundingMode.DOWN);
            }

            private String toJson(String userId) {
                StringBuilder json = new StringBuilder("{\"id\":\"").append(id)
                        .append("\",\"status\":\"").append(status)
                        .append("\",\"participants\":[");
                for (int i = 0; i < participants.size(); i++) {
                    if (i > 0) json.append(',');
                    json.append(participants.get(i).toJson());
                }
                json.append("],\"totalPool\":").append(totalPool.toPlainString())
                        .append(",\"totalBets\":").append(bets.size())
                        .append(",\"potentialBonus\":").append(potentialBonus(userId).toPlainString())
                        .append(",\"winnerId\":").append(winnerId == null ? "null" : "\"" + winnerId + "\"")
                        .append(",\"bet\":").append(betFor(userId) == null ? "null" : betFor(userId).toJson()).append('}');
                return json.toString();
            }
        }

        private static final class Runner {
            private final String id;
            private final String name;
            private final String color;

            private Runner(String id, String name, String color) {
                this.id = id;
                this.name = name;
                this.color = color;
            }

            private String toJson() {
                return "{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"color\":\"" + color + "\"}";
            }
        }

        private static final class Bet {
            private final String userId;
            private final String participantId;
            private final BigDecimal amount;
            private BigDecimal bonus = BigDecimal.ZERO.setScale(2);
            private BigDecimal payout = BigDecimal.ZERO.setScale(2);

            private Bet(String userId, String participantId, BigDecimal amount) {
                this.userId = userId;
                this.participantId = participantId;
                this.amount = amount;
            }

            private String toJson() {
                return "{\"participantId\":\"" + participantId + "\",\"amount\":" + amount.toPlainString()
                        + ",\"bonus\":" + bonus.toPlainString() + ",\"payout\":" + payout.toPlainString() + "}";
            }
        }
    }
}
