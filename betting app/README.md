# Pace

A React race-betting demo with a small Core Java API. The wallet and bets use demo credits only; the server keeps its data in memory and resets when it restarts.
Three seeded demo profiles can place bets in one shared race pool; they are not authenticated accounts.

## Run locally

Requires Node.js and Java 17 or newer.

1. In a terminal, start the Java API from the project root:

   ```powershell
   npm run backend
   ```

2. In a second terminal, start the React app:

   ```powershell
   npm install
   npm run dev
   ```

   Open the Vite URL shown in the terminal. Vite proxies `/api` requests to the Java API on port 8080.
   Keep both terminals running. If the API was not started when the page loaded, select **Retry connection** after starting it.

## Demo rules

- Each race has 2–8 participants. Switch between the three demo players to place bets from separate wallets into the same pool.
- The Java API debits the stake when the bet is placed and randomly selects the winner when the race starts.
- Each player can place one bet per race. A winning bet gets its original stake back, plus a proportional share of the 80% pool bonus. The remaining 20% is retained.
- No real-money deposits, withdrawals, or payouts are supported.
