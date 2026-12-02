# Member 1 status

**Azure Speech backend implemented on `feature/ai-companion`.** The authenticated transcription and synthesis endpoints support `ml-IN` and `en-IN`. Synthesis returns WAV audio, word timings and any viseme events emitted by Azure. See the [API contract](API_CONTRACT.md).

The backend suite passed 51 tests, including 22 Azure Speech tests with mocked network and synthesis responses. The pinned Azure Speech SDK imports on the Windows development environment.

Live speech quality, regional voice availability and emitted timings require an Azure Speech resource key and region plus a Supabase test account. See [setup and smoke commands](SETUP.md#azure-speech-recognition-and-synthesis).
