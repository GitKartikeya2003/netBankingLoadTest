package example;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class SeedAccounts {

    private static final String BASE_URL = prop("baseUrl", "http://localhost:8080");
    private static final String REGISTER_URL = BASE_URL + "/auth/register";
    private static final String LOGIN_URL = BASE_URL + "/auth/login";
    private static final String CREATE_ACC_URL = BASE_URL + "/api/createAccount";
    private static final String FETCH_ACC_URL = BASE_URL + "/api/fetch-all-accounts";
    private static final String SET_PIN_URL = BASE_URL + "/api/set-pin";

    private static final int USER_COUNT = intProp("users", 1000);
    private static final double SEED_BALANCE = doubleProp("seedBalance", 50000.0);
    private static final String PASSWORD = prop("password", "Password@123");
    private static final String TX_PIN = prop("txPin", "1234");
    private static final Path ACCOUNTS_CSV = Path.of(
            prop("accountsCsv", "src/test/resources/accounts.csv"));

    public static void main(String[] args) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        List<String> accountRows = new ArrayList<>();

        for (int i = 1; i <= USER_COUNT; i++) {
            String email = "loadtest" + i + "@bank.com";
            String token = registerAndLogin(client, i, email);
            if (token == null) {
                continue;
            }

            String accountNo = fetchAccountNumber(client, token);
            if (accountNo == null || accountNo.isBlank()) {
                if (!createAccount(client, token, i)) {
                    continue;
                }
                accountNo = fetchAccountNumber(client, token);
            }

            if (accountNo == null || accountNo.isBlank()) {
                System.err.println("Could not recover account number for user " + i + " - skipped.");
                continue;
            }

            if (setPin(client, token, accountNo, i)) {
                accountRows.add(i + "," + email + "," + accountNo);
            }
        }

        writeAccountsCsv(accountRows);
        System.out.println("Total accounts seeded: " + accountRows.size());
        System.out.println("Wrote account feeder: " + ACCOUNTS_CSV.toAbsolutePath());
    }

    private static String registerAndLogin(HttpClient client, int userNumber, String email) throws Exception {
        String phone = "90000" + String.format("%05d", userNumber);
        String registerBody = """
                {
                  "fullName": "LoadTest User%d",
                  "email": "%s",
                  "phoneNumber": "%s",
                  "password": "%s",
                  "dateOfBirth": "1990-01-01",
                  "panNumber": "ABCDE%04dF"
                }
                """.formatted(userNumber, email, phone, PASSWORD, userNumber);

        HttpResponse<String> registerRes = client.send(jsonPost(REGISTER_URL, registerBody, null),
                HttpResponse.BodyHandlers.ofString());

        boolean alreadyRegistered = registerRes.statusCode() == 409;
        boolean registeredNow = registerRes.statusCode() == 200 || registerRes.statusCode() == 201;

        if (!registeredNow && !alreadyRegistered) {
            System.err.println("Register failed for user " + userNumber
                    + " (status " + registerRes.statusCode() + "): " + registerRes.body());
            return null;
        }

        String loginBody = """
                {
                  "email": "%s",
                  "password": "%s"
                }
                """.formatted(email, PASSWORD);

        HttpResponse<String> loginRes = client.send(jsonPost(LOGIN_URL, loginBody, null),
                HttpResponse.BodyHandlers.ofString());

        if (loginRes.statusCode() != 200) {
            System.err.println("Login failed for user " + userNumber
                    + " (status " + loginRes.statusCode() + "): " + loginRes.body());
            return null;
        }

        if (!alreadyRegistered && !createAccount(client, extractStringField(loginRes.body(), "token"), userNumber)) {
            return null;
        }

        return extractStringField(loginRes.body(), "token");
    }

    private static boolean createAccount(HttpClient client, String token, int userNumber) throws Exception {
        String createAccBody = """
                {
                  "name": "LoadTest User%d",
                  "balance": %.2f
                }
                """.formatted(userNumber, SEED_BALANCE);

        HttpResponse<String> createAccRes = client.send(jsonPost(CREATE_ACC_URL, createAccBody, token),
                HttpResponse.BodyHandlers.ofString());

        if (createAccRes.statusCode() != 200 && createAccRes.statusCode() != 201) {
            System.err.println("CreateAccount failed for user " + userNumber
                    + " (status " + createAccRes.statusCode() + "): " + createAccRes.body());
            return false;
        }
        return true;
    }

    private static String fetchAccountNumber(HttpClient client, String token) throws Exception {
        HttpRequest fetchReq = HttpRequest.newBuilder()
                .uri(URI.create(FETCH_ACC_URL))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();

        HttpResponse<String> fetchRes = client.send(fetchReq, HttpResponse.BodyHandlers.ofString());
        if (fetchRes.statusCode() != 200) {
            System.err.println("FetchAccounts failed: " + fetchRes.body());
            return null;
        }
        return extractStringField(fetchRes.body(), "accountNo");
    }

    private static boolean setPin(HttpClient client, String token, String accountNo, int userNumber) throws Exception {
        String setPinBody = """
                {
                  "accountNumber": "%s",
                  "pin": "%s"
                }
                """.formatted(accountNo, TX_PIN);

        HttpResponse<String> setPinRes = client.send(jsonPost(SET_PIN_URL, setPinBody, token),
                HttpResponse.BodyHandlers.ofString());

        if (setPinRes.statusCode() != 200) {
            System.err.println("SetPin failed for user " + userNumber + " account " + accountNo
                    + " (status " + setPinRes.statusCode() + "): " + setPinRes.body());
            return false;
        }
        return true;
    }

    private static HttpRequest jsonPost(String url, String body, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));

        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder.build();
    }

    private static void writeAccountsCsv(List<String> accountRows) throws Exception {
        List<String> rows = new ArrayList<>();
        rows.add("userNumber,email,accountNo");
        rows.addAll(accountRows);

        Path parent = ACCOUNTS_CSV.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(ACCOUNTS_CSV, rows, StandardCharsets.UTF_8);
    }

    private static String extractStringField(String json, String key) {
        String search = "\"" + key + "\":\"";
        int start = json.indexOf(search);
        if (start == -1) {
            return null;
        }
        start += search.length();
        int end = json.indexOf("\"", start);
        if (end == -1) {
            return null;
        }
        return json.substring(start, end);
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
