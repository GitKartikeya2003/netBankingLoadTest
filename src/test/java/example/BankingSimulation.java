package example;

import io.gatling.javaapi.core.FeederBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.http.HttpProtocolBuilder;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static io.gatling.javaapi.core.CoreDsl.csv;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.pause;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.repeat;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import static io.gatling.javaapi.core.CoreDsl.constantConcurrentUsers;
import static io.gatling.javaapi.core.CoreDsl.rampConcurrentUsers;

public class BankingSimulation extends io.gatling.javaapi.core.Simulation {

    private static final String BASE_URL = prop("baseUrl", "http://localhost:8080");
    private static final String LOGIN_URL = "/auth/login";
    private static final String TRANSFER_URL = "/api/transaction";
    private static final String FETCH_ACCOUNTS_URL = "/api/fetch-all-accounts";

    // private static final int USERS = intProp("users", 1000);
    private static final int USERS = intProp("users", 100);
    private static final int RAMP_SECONDS = intProp("rampSeconds", 300);
    private static final int TRANSACTIONS_PER_USER = intProp("transactionsPerUser", 1);

    private static final String TX_PIN = prop("txPin", "1234");
    private static final String PASSWORD = prop("password", "Password@123");

    private static final double MIN_AMOUNT = doubleProp("minAmount", 100.0);
    private static final double MAX_AMOUNT = doubleProp("maxAmount", 5000.0);

    private static final List<String> ACCOUNT_NUMBERS = loadAccountNumbers();
    private static final FeederBuilder.FileBased<String> USERS_FEEDER = csv("accounts.csv").circular();

    HttpProtocolBuilder httpProtocol = http
            .baseUrl(BASE_URL)
            .acceptHeader("application/json")
            .contentTypeHeader("application/json")
            .shareConnections();

    ScenarioBuilder bankingScenario = scenario("NetBanking 1000 User Transfer Load Test")
            .feed(USERS_FEEDER)
            .exec(http("Login")
                    .post(LOGIN_URL)
                    .body(StringBody(session -> """
                            {
                              "email": "%s",
                              "password": "%s"
                            }
                            """.formatted(session.getString("email"), PASSWORD)))
                    .check(status().is(200))
                    .check(jsonPath("$.token").saveAs("jwtToken")))
            .exitHereIfFailed()
            .exec(http("Fetch Account")
                    .get(FETCH_ACCOUNTS_URL)
                    .header("Authorization", session -> "Bearer " + session.getString("jwtToken"))
                    .check(status().is(200))
                    .check(jsonPath("$[0].accountNo").saveAs("fromAccount")))
            .exitHereIfFailed()
            .pause(Duration.ofMillis(300), Duration.ofMillis(800))
            .repeat(TRANSACTIONS_PER_USER, "transferNumber").on(
                    exec(session -> {
                        String fromAccount = session.getString("fromAccount");
                        String toAccount;
                        do {
                            int toIdx = ThreadLocalRandom.current().nextInt(ACCOUNT_NUMBERS.size());
                            toAccount = ACCOUNT_NUMBERS.get(toIdx);
                        } while (toAccount.equals(fromAccount));

                        double raw = MIN_AMOUNT
                                + ThreadLocalRandom.current().nextDouble() * (MAX_AMOUNT - MIN_AMOUNT);
                        double amount = Math.round(raw * 100.0) / 100.0;

                        return session
                                .set("toAccount", toAccount)
                                .set("amount", amount);
                    })
                            .exec(http("Transfer")
                                    .post(TRANSFER_URL)
                                    .header("Authorization",
                                            session -> "Bearer " + session.getString("jwtToken"))
                                    .header("X-transaction-Pin", TX_PIN)
                                    .body(StringBody(session -> """
                                            {
                                              "from_accountNumber": "%s",
                                              "to_AccountNumber": "%s",
                                              "amount": %.2f
                                            }
                                            """.formatted(
                                            session.getString("fromAccount"),
                                            session.getString("toAccount"),
                                            session.getDouble("amount"))))
                                    .check(status().in(200, 400, 422, 423)))
                            .pause(Duration.ofMillis(200), Duration.ofMillis(600))
            );

    //    {
//        if (USERS > ACCOUNT_NUMBERS.size()) {
//            throw new IllegalArgumentException(
//                    "Requested users=" + USERS + " but accounts.csv only has "
//                            + ACCOUNT_NUMBERS.size() + " accounts.");
//        }
//
//        setUp(
//                bankingScenario.injectOpen(
//                        rampUsers(USERS).during(Duration.ofSeconds(RAMP_SECONDS))
//                )
//        )
//                .protocols(httpProtocol)
//                .assertions(
//                        global().successfulRequests().percent().gte(95.0),
//                        global().responseTime().percentile(95).lte(2000)
//                );
//    }
    {
        if (ACCOUNT_NUMBERS.size() < USERS) {
            throw new IllegalArgumentException(
                    "Need at least " + USERS + " accounts in accounts.csv for "
                            + USERS + " concurrent users. Found only "
                            + ACCOUNT_NUMBERS.size() + "."
            );
        }

        setUp(
                bankingScenario.injectClosed(

                        // Ramp from 0 to 100 concurrent users
                        rampConcurrentUsers(0)
                                .to(USERS)
                                .during(Duration.ofSeconds(RAMP_SECONDS)),

                        // Keep 100 concurrent users active for 5 minutes
                        constantConcurrentUsers(USERS)
                                .during(Duration.ofMinutes(5))
                )
        )
                .protocols(httpProtocol)
                .assertions(
                        global().successfulRequests().percent().gte(95.0),
                        global().responseTime().percentile(95).lte(2000)
                );
    }

    private static List<String> loadAccountNumbers() {
        InputStream stream = BankingSimulation.class.getClassLoader()
                .getResourceAsStream("accounts.csv");
        if (stream == null) {
            throw new IllegalStateException("Missing src/test/resources/accounts.csv. Run SeedAccounts first.");
        }

        List<String> accounts = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            while ((line = reader.readLine()) != null) {
                String[] columns = line.split(",", -1);
                if (columns.length >= 3 && !columns[2].isBlank()) {
                    accounts.add(columns[2].trim());
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not read accounts.csv", e);
        }

        if (accounts.size() < 2) {
            throw new IllegalStateException("accounts.csv needs at least 2 accounts for transfers.");
        }
        return accounts;
    }

    private static String prop(String name, String defaultValue) {
        return System.getProperty(name, defaultValue);
    }

    private static int intProp(String name, int defaultValue) {
        return Integer.parseInt(prop(name, String.valueOf(defaultValue)));
    }

    private static double doubleProp(String name, double defaultValue) {
        return Double.parseDouble(prop(name, String.valueOf(defaultValue)));
    }
}
