# Provider switching

Gemini, Supabase, ML Kit Digital Ink and FCM retain their roles. The team lead authorized Faster-Whisper and native Android TTS because Azure subscription activation was blocked. The opt-in MMS fallback processes audio on the backend computer under CC BY-NC 4.0. No unofficial Edge-TTS dependency is active.

Default selectors are `SPEECH_STT_PROVIDER=faster_whisper` and `SPEECH_TTS_PROVIDER=android`. Setting `SPEECH_TTS_PROVIDER=mms` enables a local backend fallback for phones missing a suitable downloaded voice. To roll back a server adapter to Azure, obtain explicit approval for Azure processing, install `requirements-azure.txt`, set the relevant selector to `azure`, supply the Azure credential pair privately, and restart. Android still tries its downloaded exact-locale offline voice first. See [SETUP.md](SETUP.md) for model preparation and live smoke commands.

- Record the failing provider, status, region or model, and observed behavior. Share redacted metadata only.
- Retry only transient Gemini failures within the configured deadline and one-retry limit. When `Retry-After` exceeds the budget, return an unavailable state immediately instead of retrying.
- Any future provider change requires explicit approval for the exact component and data destination.
- Test the proposed adapter against the existing contract with synthetic Malayalam and English inputs. Check language quality, latency, errors, isolation, access controls, side effects, and rollback before enabling it.
- Record the authorization and measured results in DECISIONS.md and STATUS.md. No subscription, billing upgrade, public deployment, or provider change was made in Phase 1.
