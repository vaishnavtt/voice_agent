# Provider switching

Gemini is the only conversation adapter. Azure Speech, Supabase, ML Kit Digital Ink and FCM remain the approved choices. The app has no automatic provider fallback.

- Record the failing provider, status, region or model, and observed behavior. Share redacted metadata only.
- Retry only transient Gemini failures within the configured deadline and one-retry limit. When `Retry-After` exceeds the budget, return an unavailable state immediately instead of retrying.
- Any future provider change requires explicit approval for the exact component and data destination. The alternatives in AGENTS.md remain dormant.
- Test the proposed adapter against the existing contract with synthetic Malayalam and English inputs. Check language quality, latency, errors, isolation, access controls, side effects, and rollback before enabling it.
- Record the authorization and measured results in DECISIONS.md and STATUS.md. No subscription, billing upgrade, public deployment, or provider change was made in Phase 1.
