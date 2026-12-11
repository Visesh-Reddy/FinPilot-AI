import com.sun.net.httpserver.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

public final class FinPilot {
    private static final List<String> CATEGORIES = List.of(
        "Income", "Housing", "Food", "Transport", "Shopping", "Health", "Utilities", "Other");
    private static final Path DATA = Path.of(System.getenv().getOrDefault("FINPILOT_DATA", "data"), "ledger.tsv");
    private static final Path WEB = Path.of("web").toAbsolutePath();
    private static final Object LOCK = new Object();
    private static Ledger ledger;

    record Entry(UUID id, LocalDate date, String category, BigDecimal amount, String note) {
        Map<String, Object> json() {
            return Map.of("id", id.toString(), "date", date.toString(), "category", category,
                "amount", amount, "note", note);
        }
    }

    record Ledger(List<Entry> entries, Map<String, BigDecimal> budgets) {}

    public static void main(String[] args) throws IOException {
        ledger = Files.exists(DATA) ? load() : seed();
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        String host = System.getenv().getOrDefault("FINPILOT_HOST", "127.0.0.1");
        var server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.createContext("/", FinPilot::handle);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        System.out.printf("FinPilot AI listening at http://localhost:%d%n", server.getAddress().getPort());
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                route(exchange);
            } catch (IllegalArgumentException | DateTimeException ex) {
                sendJson(exchange, 400, Map.of("error", "Check the date, category, amount and description."));
            } catch (Exception ex) {
                System.err.println(ex.getClass().getSimpleName() + ": " + ex.getMessage());
                sendJson(exchange, 500, Map.of("error", "FinPilot could not complete that request."));
            }
        }
    }

    private static void route(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (path.equals("/api/health") && method.equals("GET")) {
            sendJson(exchange, 200, Map.of("status", "ok"));
            return;
        }
        if (path.equals("/api/ledger") && method.equals("GET")) {
            synchronized (LOCK) {
                sendJson(exchange, 200, Map.of("entries", ledger.entries.stream().map(Entry::json).toList(),
                    "budgets", ledger.budgets, "categories", CATEGORIES, "month", YearMonth.now().toString()));
            }
            return;
        }
        if (path.equals("/api/transactions") && method.equals("POST")) {
            var form = form(exchange);
            String category = form.get("category");
            String note = form.getOrDefault("note", "").strip();
            if (category == null || !CATEGORIES.contains(category) || note.isEmpty() || note.length() > 120 ||
                !form.containsKey("date")) throw new IllegalArgumentException();
            String id = form.getOrDefault("id", "");
            var entry = new Entry(id.isEmpty() ? UUID.randomUUID() : UUID.fromString(id),
                LocalDate.parse(form.get("date")), category, money(form.get("amount"), false), note);
            synchronized (LOCK) {
                var entries = new ArrayList<>(ledger.entries);
                if (!id.isEmpty() && !entries.removeIf(row -> row.id.equals(entry.id))) {
                    sendJson(exchange, 404, Map.of("error", "Transaction no longer exists."));
                    return;
                }
                entries.add(entry);
                commit(new Ledger(entries, ledger.budgets));
            }
            sendJson(exchange, id.isEmpty() ? 201 : 200, entry.json());
            return;
        }
        if (path.equals("/api/transactions") && method.equals("DELETE")) {
            UUID id = UUID.fromString(form(exchange).getOrDefault("id", ""));
            synchronized (LOCK) {
                var entries = new ArrayList<>(ledger.entries);
                if (!entries.removeIf(row -> row.id.equals(id))) {
                    sendJson(exchange, 404, Map.of("error", "Transaction no longer exists."));
                    return;
                }
                commit(new Ledger(entries, ledger.budgets));
            }
            sendJson(exchange, 200, Map.of("deleted", true));
            return;
        }
        if (path.equals("/api/budgets") && method.equals("POST")) {
            var form = form(exchange);
            var month = YearMonth.parse(form.getOrDefault("month", ""));
            var amount = money(form.get("amount"), true);
            synchronized (LOCK) {
                var budgets = new TreeMap<>(ledger.budgets);
                budgets.put(month.toString(), amount);
                commit(new Ledger(ledger.entries, budgets));
            }
            sendJson(exchange, 200, Map.of("month", month.toString(), "amount", amount));
            return;
        }
        if (path.equals("/api/insights") && method.equals("GET")) {
            var month = YearMonth.parse(decode(exchange.getRequestURI().getRawQuery()).replaceFirst("^month=", ""));
            Ledger snapshot;
            synchronized (LOCK) {
                snapshot = ledger;
            }
            sendJson(exchange, 200, insights(snapshot, month));
            return;
        }
        if (method.equals("GET") && Set.of("/", "/styles.css", "/app.js").contains(path)) {
            String filename = path.equals("/") ? "index.html" : path.substring(1);
            String type = switch (filename) {
                case "styles.css" -> "text/css";
                case "app.js" -> "text/javascript";
                default -> "text/html";
            };
            send(exchange, 200, type, Files.readAllBytes(WEB.resolve(filename)));
            return;
        }
        sendJson(exchange, 404, Map.of("error", "Route not found."));
    }

    private static Map<String, String> form(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.equalsIgnoreCase("application/x-www-form-urlencoded"))
            throw new IllegalArgumentException();
        byte[] bytes = exchange.getRequestBody().readNBytes(8193);
        if (bytes.length > 8192) throw new IllegalArgumentException();
        var values = new HashMap<String, String>();
        for (String pair : new String(bytes, StandardCharsets.UTF_8).split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) values.put(decode(parts[0]), decode(parts[1]));
        }
        return values;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static BigDecimal money(String value, boolean allowZero) {
        if (value == null || !value.matches("\\d{1,9}(\\.\\d{1,2})?")) throw new IllegalArgumentException();
        BigDecimal amount = new BigDecimal(value).setScale(2);
        if (!allowZero && amount.signum() == 0) throw new IllegalArgumentException();
        return amount;
    }

    private static Ledger seed() throws IOException {
        var month = YearMonth.now();
        if (!Boolean.parseBoolean(System.getenv().getOrDefault("FINPILOT_DEMO", "true"))) {
            var empty = new Ledger(List.of(), Map.of());
            commit(empty);
            return empty;
        }
        var entries = List.of(sample(month, 1, "Income", "65000", "Monthly salary"),
            sample(month, 2, "Housing", "16000", "Apartment rent"),
            sample(month, 3, "Food", "2400", "Groceries"),
            sample(month, 4, "Transport", "1700", "Fuel"),
            sample(month, 5, "Utilities", "3150", "Electricity and internet"),
            sample(month, 6, "Shopping", "4299", "Office chair"),
            sample(month, 7, "Food", "1100", "Dinner out"),
            sample(month, 8, "Health", "1800", "Gym membership"));
        var demo = new Ledger(entries, Map.of(month.toString(), new BigDecimal("40000")));
        commit(demo);
        return demo;
    }

    private static Entry sample(YearMonth month, int day, String category, String amount, String note) {
        return new Entry(UUID.randomUUID(), month.atDay(Math.min(day, LocalDate.now().getDayOfMonth())),
            category, new BigDecimal(amount), note);
    }

    private static Ledger load() throws IOException {
        var entries = new ArrayList<Entry>();
        var budgets = new TreeMap<String, BigDecimal>();
        for (String line : Files.readAllLines(DATA)) {
            String[] parts = line.split("\t", -1);
            switch (parts[0]) {
                case "B" -> budgets.put(parts[1], new BigDecimal(parts[2]));
                case "T" -> entries.add(new Entry(UUID.fromString(parts[1]), LocalDate.parse(parts[2]),
                    parts[3], new BigDecimal(parts[4]),
                    new String(Base64.getDecoder().decode(parts[5]), StandardCharsets.UTF_8)));
                default -> throw new IOException("Unrecognized ledger record");
            }
        }
        return new Ledger(entries, budgets);
    }

    private static void commit(Ledger next) throws IOException {
        Files.createDirectories(DATA.getParent());
        Path staged = Files.createTempFile(DATA.getParent(), "ledger-", ".tmp");
        try {
            var lines = new ArrayList<String>();
            next.budgets.forEach((month, amount) -> lines.add(String.join("\t", "B", month, amount.toPlainString())));
            for (Entry entry : next.entries) {
                lines.add(String.join("\t", "T", entry.id.toString(), entry.date.toString(), entry.category,
                    entry.amount.toPlainString(), Base64.getEncoder().encodeToString(
                        entry.note.getBytes(StandardCharsets.UTF_8))));
            }
            Files.write(staged, lines);
            Files.move(staged, DATA, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            ledger = next;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static Map<String, String> insights(Ledger snapshot, YearMonth month) {
        var totals = new TreeMap<String, BigDecimal>();
        for (Entry entry : snapshot.entries) {
            if (YearMonth.from(entry.date).equals(month))
                totals.merge(entry.category, entry.amount, BigDecimal::add);
        }
        var income = totals.getOrDefault("Income", BigDecimal.ZERO);
        totals.remove("Income");
        var spend = totals.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        var largest = totals.entrySet().stream().max(Map.Entry.comparingByValue());
        var budget = snapshot.budgets.getOrDefault(month.toString(), BigDecimal.ZERO);
        String summary = "Income was ₹" + income + " and spending was ₹" + spend + ".";
        if (largest.isPresent()) summary += " Your largest spending category was " + largest.get().getKey() + ".";
        if (budget.signum() > 0) {
            var remaining = budget.subtract(spend);
            summary += remaining.signum() < 0 ? " You went ₹" + remaining.abs() + " over budget."
                : " You have ₹" + remaining + " left in your budget.";
        }
        String endpoint = System.getenv("OLLAMA_URL");
        if (endpoint != null && !endpoint.isBlank() && (income.signum() > 0 || spend.signum() > 0)) {
            try {
                return Map.of("source", "Ollama", "summary", ollama(endpoint, month, income, totals, budget));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalArgumentException ex) {
                System.err.println("Ollama summary unavailable: " + ex.getClass().getSimpleName());
            }
        }
        return Map.of("source", "Rule-based", "summary", summary);
    }

    private static String ollama(String endpoint, YearMonth month, BigDecimal income,
                                Map<String, BigDecimal> totals, BigDecimal budget)
            throws IOException, InterruptedException {
        String prompt = "Summarize this user's monthly ledger in two short sentences in English. "
            + "Amounts are INR. Report only patterns supported by the numbers. "
            + "Month " + month + ", income " + income + ", expense totals " + totals + ", budget " + budget + ".";
        var payload = Map.of("model", System.getenv().getOrDefault("OLLAMA_MODEL", "llama3.2:3b"),
            "prompt", prompt, "stream", false, "options", Map.of("num_predict", 140));
        var request = HttpRequest.newBuilder(URI.create(endpoint.replaceFirst("/+$", "") + "/api/generate"))
            .header("Content-Type", "application/json").timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(json(payload))).build();
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("Generation failed");
        String answer = JsonString.field(response.body(), "response");
        if (answer.isBlank()) throw new IOException("Empty generation");
        return answer;
    }

    private static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        send(exchange, status, "application/json", json(value).getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] bytes) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", type + "; charset=utf-8");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Cache-Control", "no-store");
        headers.set("Content-Security-Policy", "default-src 'self'; style-src 'self'; "
            + "base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String json(Object value) {
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            var pairs = new StringJoiner(",", "{", "}");
            map.forEach((key, item) -> pairs.add(json(key.toString()) + ":" + json(item)));
            return pairs.toString();
        }
        if (value instanceof Iterable<?> list) {
            var items = new StringJoiner(",", "[", "]");
            list.forEach(item -> items.add(json(item)));
            return items.toString();
        }
        return JsonString.quote(value.toString());
    }
}

