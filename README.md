# NetBanking Gatling Load Tests

This is a separate Gatling Maven project for load testing the Spring Boot
`netBankingBackend` service.

Keep these tests outside the backend project because they:

- create and mutate large test data sets
- run against a deployed/running service instead of in-process unit tests
- produce large Gatling reports under `target/gatling`
- need independent CI/CD timing from normal backend builds

## Test Flow

`BankingSimulation` models 1000 net-banking users by default:

1. Feed one seeded user/account from `src/test/resources/accounts.csv`.
2. Login through `POST /auth/login`.
3. Transfer money through `POST /api/transaction`.
4. Treat `200`, `400`, `422`, and `423` as accepted transaction outcomes.
5. Fail the run if success rate is below 95% or p95 response time is above 2 seconds.

## Start Dependencies

From the backend Docker Compose folder:

```powershell
cd "C:\Spring Personal\netBankingBackend\docker-compose-netBanking"
docker compose up -d postgres redis
```

Start the backend:

```powershell
cd "C:\Spring Personal\netBankingBackend\netBankingBackend"
.\mvnw.cmd spring-boot:run
```

## Seed Accounts

Run this once before the load test, or whenever you reset the database:

```powershell
cd "C:\Spring Personal\netbanking-load-tests"
.\mvnw.cmd test-compile exec:java -Dexec.mainClass=example.SeedAccounts
```

This writes:

```text
src/test/resources/accounts.csv
```

Useful overrides:

```powershell
.\mvnw.cmd test-compile exec:java `
  -Dexec.mainClass=example.SeedAccounts `
  -DbaseUrl=http://localhost:8080 `
  -Dusers=1000 `
  -DseedBalance=50000 `
  -Dpassword=Password@123 `
  -DtxPin=1234
```

## Run Load Test

Default 1000-user run:

```powershell
.\mvnw.cmd gatling:test -Dgatling.simulationClass=example.BankingSimulation
```

Configurable run:

```powershell
.\mvnw.cmd gatling:test `
  -Dgatling.simulationClass=example.BankingSimulation `
  -DbaseUrl=http://localhost:8080 `
  -Dusers=1000 `
  -DrampSeconds=300 `
  -DtransactionsPerUser=1 `
  -DminAmount=100 `
  -DmaxAmount=5000 `
  -Dpassword=Password@123 `
  -DtxPin=1234
```

Reports are generated under:

```text
target/gatling
```

## If You See 404, 401, Or Timeout Errors

Restart the backend after config changes so the Hikari/Tomcat limits are applied.

Regenerate the feeder after every database reset or partial seed run:

```powershell
.\mvnw.cmd test-compile exec:java -Dexec.mainClass=example.SeedAccounts -Dusers=1000
```

Then rerun Gatling. The simulation logs in, fetches the sender account from the
backend, and uses `accounts.csv` as the receiver account pool.

For 1000 users, prefer a gradual ramp first:

```powershell
.\mvnw.cmd gatling:test `
  -Dgatling.simulationClass=example.BankingSimulation `
  -Dusers=1000 `
  -DrampSeconds=300 `
  -DtransactionsPerUser=1
```

Increase `transactionsPerUser` only after the 1000-user, 1-transaction baseline
is stable. For example, `-DtransactionsPerUser=5` means 1000 users will perform
5000 total transfers.

Use a 60-second ramp or high `transactionsPerUser` only as a spike/stress test
after the baseline is stable.

If the report shows `503`, the application reached database capacity. That is a
real load-test finding, not a Gatling script problem.
