# Budget AI

_[Versión en español](README.md)_

A personal finance manager. It imports bank statements in CSV, classifies them with
Google Gemini and keeps track of accounts, budgets, savings goals, transfers,
recurring expenses and debts.

![Budget AI screens with made-up data: dashboard, budget, analysis, transactions and assistant](docs/demo.gif)

_The data in the demo is made up._

With a Gemini key it also:

- **Classifies** imported transactions and flags the ones it is unsure about.
- **Answers questions** about your spending: the figures come from the database, not
  from the model.
- **Searches by meaning**: “dinner with friends” finds the restaurant.
- **Answers from your PDFs** (contracts, invoices), citing document and page.
- **Suggests categories** for transactions without one, and saves nothing until you
  confirm.
- Can be queried **from Claude Desktop** ([MCP.md](MCP.md)) or **from another
  website**, such as a Liferay widget ([LIFERAY.md](LIFERAY.md)).

What each feature needs is sent to Google: the text of your transactions, of the
PDFs you upload and of your questions. Without a key nothing goes to Google, and the
rest of the application works the same.

It is a **single-user** application: the whole API sits behind a login, but data is
not separated between users. The interface is available in Catalan, Spanish,
Portuguese and English. The other documents are in Spanish or Catalan.

## Stack

| Layer | Technology |
|---|---|
| Frontend | JavaScript without a framework (ES modules), served by Express |
| Backend | Java 21 + Spring Boot 4.1 + Spring AI 2.0 |
| Database | PostgreSQL 17 with pgvector |
| AI | Google Gemini (`GEMINI_CHAT_MODEL` and `gemini-embedding-001`) |
| Orchestration | Docker Compose |

```mermaid
flowchart LR
    browser["Browser"] --> frontend["Frontend<br/>Express, port 3000"]
    browser -->|"API with session"| backend["Backend<br/>Spring Boot + Spring AI, port 8000"]
    claude["Claude Desktop"] -->|"MCP with its own token<br/>read only"| backend
    liferay["Another website<br/>(Liferay)"] -->|"questions, with its own token"| backend
    backend --> database[("PostgreSQL + pgvector<br/>transactions and indexed texts")]
    backend -->|"classify, answer,<br/>embeddings"| gemini["Gemini"]
```

## Getting started

You need Docker and Docker Compose.

### 1. Create the `.env` file in the root folder

```bash
# Database
DB_HOST=db
DB_NAME=budget_db
DB_USER=your_user
DB_PASSWORD=your_password

# Optional: without a key everything works except the AI features
GEMINI_API_KEY=your_key

# Login (required: the backend does not start without it)
AUTH_USERNAME=your_user
AUTH_PASSWORD=your_password
JWT_SECRET=random_string_of_at_least_32_characters
```

To generate the secret:

```bash
node -e "console.log(require('crypto').randomBytes(48).toString('base64url'))"
```

`.env` is in `.gitignore` and must never be committed.

### 2. Start everything

```bash
docker compose up -d --build
```

### 3. Open `http://localhost:3000`

## Tests

```bash
cd backend-java && ./gradlew test              # unit tests, no Docker
cd backend-java && ./gradlew integrationTest   # integration tests, need Docker
cd frontend && npm ci && npm test
```

They run on every push and pull request. `./gradlew evaluationTest` asks the
assistant ten questions using the real Gemini: it needs Docker and `GEMINI_API_KEY`,
and it spends tokens.

## Updating the schema

The schema is not generated automatically: Hibernate only validates it. A new
installation starts from [`backend-java/init.sql`](backend-java/init.sql); an
existing one runs `scripts/migrate.sh`, which takes a backup first and applies the
missing files in [`backend-java/migrations/`](backend-java/migrations/).

## Known limitations

- **Single user.** There is no users table and no data isolation.
- **Data is not translated.** The categories created by `init.sql` are in Catalan.
