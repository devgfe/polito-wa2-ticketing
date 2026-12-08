import { defineConfig } from "@playwright/test";

// The tests share one database, loaded once by run.sh: they run one at a time.
export default defineConfig({
  testDir: "src",
  workers: 1,
  fullyParallel: false,
  reporter: "list",
  use: {
    baseURL: process.env.FRONTEND ?? "http://localhost:5173",   // for the UI tests, when the frontend has the flows
  },
});