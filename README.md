# Elder Companion

Android-first hackathon prototype for **Age with Dignity**. Phase 1 implements an English/Malayalam typed conversation with an AI companion. Sign in with a Supabase test account. FastAPI verifies the access token with Supabase, sends bounded conversation context to Gemini, validates the reply, and returns it to the app.

The app labels Talk, Write, Reminders and Help as unavailable in this build. The model has no action execution capability. Use fictional data in demos. The app discloses that text and recent turns leave the device.

- [Setup and provider checks](docs/SETUP.md)
- [Team work allocation and integration](docs/TEAM_WORK_ALLOCATION.md)
- [Current status and test evidence](docs/STATUS.md)
- [API contract](docs/API_CONTRACT.md)
- [Project decisions](docs/DECISIONS.md)
- [Provider switching policy](docs/PROVIDER_SWITCHING.md)
- [Governing project specification](AGENTS.md)
