# aiclient

Recipe-layer work over `llm.Model`: generation, video-evidence cleaning, recipe
chat with read-only/edit/search tools, web-search APIs, validation and source
normalization, matching the Node worker's prompts, tool schemas and errors.

```blood
let input: aiclient.GenerateInput = aiclient.GenerateInput {
    model: "claude-sonnet-5-5",
    prompt: "A quick chickpea salad for two.",
    system_prompt: "You are a recipe assistant.",
    effort: "low",
    label: "Anthropic",
}
let reply: aiwire.GeneratedReply = aiclient.generate(input)?
reply.recipe.title
```

Compiled in `pkg/aiclient/readme_example.blood` and run over a fake `llm.Model`
by `pkg/aiclient/readme_tests.blood`. Provide a provider model layer
(`claude.Api` for Anthropic endpoints, `openai.Chat`/`openai.Responses` for
OpenAI-style endpoints; `aiclient.openai_uses_responses` chooses Responses only
for spec `openai` at the native base, and `openai_options` carries a Fireworks
account id when the model path names it).

Operations:
- `generate` validates a complete recipe and sources; grounded requests need
  verified citations, gap-fill may keep claimed sources after a search.
- `chat` offers read-only notes/version tools, edit tools on a working copy,
  optional hosted or keyed `search_web`, a final `answer` tool and the cook's
  offered change (`ChatOutcome.offer`), cleared when a proposal exists.
- `clean` keeps only known evidence fields and rejects invalid cleaner output.
- `web_search` supports Brave, Exa and Tavily; `hosted_search_answer` asks a
  native search tool once. Errors are redacted.
- Edit and chat tools read JSON numbers like JavaScript (`1.0`, `1e2`, `-0.0`);
  lengths and truncation use UTF-16 code units; `answer_tool` and edit schemas
  match the Node worker (including `offer`, `add_ingredient.name` minLength).
- `Context`-like workflow: generation/chat/clean accept `deadline_ms` and an
  optional cancel token; output validation errors are retryable once by the host.

See `INTEGRATION.md` for wiring the host `aiworker.Worker` layer.
