# Whimsy Backend

Spring Boot backend for the **Whimsy** storefront, guest Razorpay checkout, customer accounts, and owner shop management.

> [!IMPORTANT]
> **Never commit real credentials or secrets** (database passwords, Razorpay keys/webhook secrets, or `OWNER_INITIAL_PASSWORD`) to Git. Always pass them via environment variables or keep local overrides in gitignored files such as `application-local.properties`.

---

## 1. Prerequisites

- **Java 21** (JDK 21)
- **MySQL 8.x** (with a database named `whimsy`, or your configured `DB_URL`)
- **Maven** (or use the included Maven Wrapper `.\mvnw.cmd` on Windows / `./mvnw` on macOS/Linux)

---

## 2. Environment Variables

Set these environment variables before running the application:

| Variable | Description | Example / Placeholder |
| --- | --- | --- |
| `DB_URL` | JDBC connection URL for MySQL | `jdbc:mysql://localhost:3306/whimsy` |
| `DB_USERNAME` | MySQL username | `your_db_username` |
| `DB_PASSWORD` | MySQL password | `your_db_password` |
| `RAZORPAY_KEY_ID` | Razorpay API Key ID (`rzp_test_...` locally, `rzp_live_...` in production) | `rzp_test_your_key_id` |
| `RAZORPAY_KEY_SECRET` | Razorpay API Key Secret | `your_razorpay_key_secret` |
| `RAZORPAY_WEBHOOK_SECRET` | Razorpay Webhook Secret (separate from Key Secret) | `your_razorpay_webhook_secret` |
| `OWNER_INITIAL_PASSWORD` | Initial password used once on startup to create the owner account (`shopwithwhimsy@gmail.com`) if it does not exist yet | `your_strong_owner_password` |

Optional cookie overrides (used only when needed):
- `SESSION_COOKIE_SAME_SITE` (default: `none`)
- `SESSION_COOKIE_SECURE` (default: `true`)

---

## 3. Running Locally (Windows PowerShell)

Local HTTP development (`http://localhost:8080` + `http://localhost:8081` or `http://localhost:5173`) requires the **`local`** Spring profile so session cookies work over `http://localhost` (`same-site=lax`, `secure=false` in `src/main/resources/application-local.properties`).

1. Make sure MySQL is running and the `whimsy` database exists:
   ```sql
   CREATE DATABASE IF NOT EXISTS whimsy;
   ```
2. Set your environment variables in PowerShell for the current terminal session:
   ```powershell
   $env:DB_URL="jdbc:mysql://localhost:3306/whimsy"
   $env:DB_USERNAME="your_db_username"
   $env:DB_PASSWORD="your_db_password"
   $env:RAZORPAY_KEY_ID="rzp_test_your_key_id"
   $env:RAZORPAY_KEY_SECRET="your_razorpay_key_secret"
   $env:RAZORPAY_WEBHOOK_SECRET="your_razorpay_webhook_secret"
   $env:OWNER_INITIAL_PASSWORD="your_strong_owner_password"
   ```
3. Start the backend with the `local` profile:
   ```powershell
   .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
   ```
   The API will start at `http://localhost:8080`.

---

## 4. Production Configuration & HTTPS Requirements

- **Do not** enable the `local` profile in production.
- Production defaults in `src/main/resources/application.properties` enforce:
  - `server.servlet.session.cookie.same-site=none`
  - `server.servlet.session.cookie.secure=true`
  - `server.servlet.session.cookie.http-only=true`
- **HTTPS is required in production:** Browsers reject `SameSite=None; Secure` session cookies over plain HTTP, which is required for cross-origin requests from the deployed Vercel frontend (`withCredentials: true`).
- Deploy on a **single backend instance** (or configure shared session storage such as Redis/JDBC) so cart, pending payment verification, and guest order sessions remain consistent across requests.

---

## 5. Razorpay Webhook Setup

To ensure paid orders are still confirmed even if a customer closes their browser before returning from Razorpay Checkout:

1. In the **Razorpay Dashboard** → **Webhooks** → **Add New Webhook**:
   - **Webhook URL:**
     ```text
     https://YOUR_BACKEND_DOMAIN/api/webhooks/razorpay
     ```
   - **Secret:** Set a strong secret and save the exact same value in `RAZORPAY_WEBHOOK_SECRET`.
   - **Active Events:** Select **`payment.captured`**.
2. The backend verifies the `X-Razorpay-Signature` header using HMAC-SHA256 against the raw request body before confirming any order or deducting stock.

---

## 6. Frontend Origins & CORS Configuration

CORS is configured in `src/main/java/com/whimsy/backend/SecurityConfig.java` with `allowCredentials = true` and `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`.

Currently allowed origins:
- `http://localhost:5173`
- `http://127.0.0.1:5173`
- `http://localhost:8081`
- `https://whimsy-frontend-beta.vercel.app`

If you deploy the frontend to a different or custom domain, add that exact `https://...` origin to `corsConfigurationSource()` in `SecurityConfig.java` (and set `VITE_API_BASE_URL` on the frontend to your `https://YOUR_BACKEND_DOMAIN`).

---

## 7. Database Backup & Migration Reminder

- `application.properties` uses `spring.jpa.hibernate.ddl-auto=update`, which automatically adds new columns/tables on startup.
- **Always back up your MySQL database before deploying schema or entity updates**, and verify the target `DB_URL` before starting the app.
- For long-term production growth, consider adopting versioned migrations (Flyway or Liquibase) instead of `ddl-auto=update`.

---

## 8. Running Backend Tests

Run the unit and security/controller test suite (uses mocked repositories and mocked Razorpay HTTP calls, no live MySQL required):

```powershell
.\mvnw.cmd test -Dtest="AdminManagementTests,RazorpayCheckoutTests,OwnerProvisionerTests,OwnerAuthAndSecurityTests"
```

To run the full `.\mvnw.cmd test` (including `WhimsyBackendApplicationTests.contextLoads`), ensure MySQL is running and `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` are set.
