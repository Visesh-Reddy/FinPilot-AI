# FinPilot AI

FinPilot AI is a personal finance dashboard for tracking income, expenses, and monthly budgets in Indian rupees. It starts with fictional transactions and runs locally with Java 21. An optional Ollama integration summarizes monthly totals.

## Run locally

From the repository root on Windows PowerShell:

```powershell
javac -encoding UTF-8 -d build src/JsonString.java src/FinPilot.java
java -cp build FinPilot
```

Open [http://localhost:8080](http://localhost:8080). On first launch, the app creates `data/ledger.tsv`. To start with an empty ledger, set `FINPILOT_DEMO=false` before the first launch, or choose a fresh directory with `FINPILOT_DATA`.

With Docker, run `docker compose up --build` and open the same URL. Compose stores the ledger in a named volume.

## Explore the dashboard

1. Select a reporting month to see income, spending, net cash flow, budget progress, and spending by category.
2. Create, edit, or delete a transaction. Choose **Income** for deposits or an expense category for spending.
3. Set a monthly spending limit, or enter zero to clear it.
4. Filter transactions by category and export the current selection to CSV.
5. Generate a monthly summary. The dashboard identifies whether Ollama or the built-in rules produced it.

## Optional Ollama integration

Run an Ollama model locally and set these variables before starting Java:

```powershell
ollama pull llama3.2:3b
$env:OLLAMA_URL = 'http://localhost:11434'
$env:OLLAMA_MODEL = 'llama3.2:3b'
java -cp build FinPilot
```

With Docker Compose, set `OLLAMA_URL=http://host.docker.internal:11434` and make sure the container can reach your Ollama service. Summaries send the reporting month, total income, category totals, and budget to the configured endpoint. The app uses the rule-based summary if the model is unavailable or the month has no transactions.

## Architecture

- **Browser** · Responsive HTML and CSS, native dialogs, and vanilla JavaScript. The UI calls same-origin HTTP endpoints and uses integer paise for dashboard calculations.
- **Java 21** · The JDK HTTP server serves the UI and handles validation, transaction and budget changes, and optional Ollama calls. Monetary values use `BigDecimal` on the server.
- **Storage** · A single Java process serializes writes and atomically replaces the local ledger. This is a single-user portfolio app with no sign-in. Run one process per ledger and keep the app bound to localhost.

| Method and path | Behavior |
| --- | --- |
| GET /api/health | Server health |
| GET /api/ledger | Entries, categories, budget limits and current month |
| POST /api/transactions | Create an entry or update the entry identified by `id` |
| DELETE /api/transactions | Delete the entry identified by `id` |
| POST /api/budgets | Set the spending limit for `month` |
| GET /api/insights?month=YYYY-MM | Return a summary and its source |

Mutation requests use `application/x-www-form-urlencoded`. Transaction fields are `date`, `note`, `category`, `amount` and optional `id`. Budget fields are `month` and `amount`.

## Verify

Run `node tests/smoke.mjs` from the repository root with Java 21 and Node.js 20 or later. The smoke test compiles the app and uses a fresh ledger to check static files, validation, transaction lifecycle, budgets, summaries, and persistence after restart.

