declare global {
  namespace Cloudflare {
    interface Env {
      IDENTITY: DurableObjectNamespace;
      ACCOUNT: DurableObjectNamespace;
      LIMITER: DurableObjectNamespace;
      BLOBS: R2Bucket;
      // Secrets, set with `wrangler secret put` (never committed).
      EMAIL_PEPPER?: string;
      RESEND_API_KEY?: string;
      RESEND_FROM?: string;
      TURNSTILE_SECRET?: string;
    }
  }
}

export type Env = Cloudflare.Env;
