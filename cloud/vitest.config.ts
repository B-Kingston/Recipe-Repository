import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./wrangler.jsonc" },
      miniflare: {
        bindings: {
          EMAIL_PEPPER: "test-pepper-not-for-production",
          RESEND_API_KEY: "re_test_key",
          RESEND_FROM: "Recipe Repository <noreply@example.test>"
        }
      }
    })
  ],
  test: {
    include: ["test/**/*.test.ts"]
  }
});
