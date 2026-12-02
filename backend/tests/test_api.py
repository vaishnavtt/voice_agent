import asyncio
from base64 import urlsafe_b64decode, urlsafe_b64encode
import json
import time
from uuid import uuid4

from fastapi.testclient import TestClient
import httpx
from pydantic import ValidationError
import pytest

from app.config import Settings, get_settings
from app.main import create_app


OWNER = uuid4()
OTHER_OWNER = uuid4()
ISSUER = "https://test.supabase.co/auth/v1"
CONFIG = dict(gemini_api_key="fixture-key", gemini_model="gemini-fixture",
              supabase_url="https://test.supabase.co", supabase_publishable_key="sb_publishable_fixture",
              provider_timeout_seconds=1)
CID = uuid4()
PATH = f"/v1/conversations/{CID}/messages"


def token(owner=OWNER, **overrides):
    claims = dict(iss=ISSUER, sub=str(owner), aud="authenticated",
                  exp=int(time.time()) + 600, role="authenticated")
    claims.update(overrides)
    encoded = urlsafe_b64encode(json.dumps(claims).encode()).decode().rstrip("=")
    return f"Bearer e30.{encoded}.testsignature"


def reply(text="A reply from the provider fixture."):
    return httpx.Response(200, json={"candidates": [{"finishReason": "STOP", "content": {
        "parts": [{"text": json.dumps({"reply_text": text})}]}}]})


@pytest.fixture
def service():
    class Upstream:
        def __init__(self):
            self.auth = []
            self.calls = []
            self.results = []
            self.auth_status = 200
            self.auth_owner = None

        async def handle(self, request):
            if request.url.host == "test.supabase.co":
                self.auth.append(request)
                assert request.url.path == "/auth/v1/user"
                assert request.headers["apikey"] == CONFIG["supabase_publishable_key"]
                claims = request.headers["authorization"].split(".")[1]
                owner = json.loads(urlsafe_b64decode(claims + "=" * (-len(claims) % 4)))["sub"]
                return httpx.Response(self.auth_status, json={"id": self.auth_owner or owner})
            assert request.url.host == "generativelanguage.googleapis.com"
            assert request.url.path.endswith("/gemini-fixture:generateContent")
            assert request.headers["x-goog-api-key"] == CONFIG["gemini_api_key"]
            self.calls.append(json.loads(request.content))
            return self.results.pop(0) if self.results else reply()

    upstream = Upstream()
    with TestClient(create_app(Settings(_env_file=None, **CONFIG), transport=httpx.MockTransport(upstream.handle))) as client:
        yield client, upstream


def send(client, text="Hello", owner=OWNER, locale="en-IN"):
    return client.post(PATH, json=dict(text=text, locale=locale, source="typed"),
                       headers={"Authorization": token(owner)})


def test_input_sources_share_the_same_context(service):
    client, upstream = service
    for source, expected_size in (("voice", 1), ("typed", 3), ("handwriting", 5)):
        response = client.post(PATH, headers={"Authorization": token()},
                               json={"text": "Hello", "locale": "en-IN", "source": source})
        assert response.status_code == 200
        assert len(upstream.calls[-1]["contents"]) == expected_size


def test_health(service):
    client, upstream = service
    response = client.get("/health", headers={"X-Request-ID": "attacker-controlled"})
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}
    assert response.headers["x-request-id"] != "attacker-controlled"
    assert not upstream.auth and not upstream.calls


def test_readiness_requires_auth_and_reports_wiring_only(service):
    client, upstream = service
    assert client.get("/v1/readiness").status_code == 401
    response = client.get("/v1/readiness", headers={"Authorization": token()})
    assert response.status_code == 200
    assert response.headers["cache-control"] == "no-store"
    assert response.json() == {
        "gemini_configured": True, "azure_speech_configured": False,
        "speech_stt_provider": "faster_whisper", "speech_tts_provider": "android",
        "speech_stt_configured": True, "speech_backend_tts_configured": False,
    }
    assert len(upstream.auth) == 1 and not upstream.calls


@pytest.mark.parametrize("field,value", [
    ("gemini_api_key", ""), ("gemini_model", "../bad"), ("supabase_url", "http://test.supabase.co"),
    ("supabase_url", "https://example.com/path"), ("supabase_publishable_key", "sb_secret_example"),
    ("provider_timeout_seconds", 26), ("max_transient_retries", 2),
])
def test_invalid_settings(field, value):
    with pytest.raises(ValidationError):
        Settings(**{**CONFIG, field: value})


def test_startup_fails_safely(monkeypatch):
    monkeypatch.setenv("GEMINI_MODEL", "sensitive-sentinel")
    get_settings.cache_clear()
    with pytest.raises(RuntimeError, match="gemini_model") as exc:
        with TestClient(create_app()):
            pass
    assert "sensitive-sentinel" not in str(exc.value)


@pytest.mark.parametrize("data", [
    {"text": "   "}, {"text": "a" * 2001}, {"locale": "fr-FR"},
    {"source": "unknown"}, {"owner_id": str(OWNER)},
])
def test_invalid_input(service, data):
    client, upstream = service
    response = client.post(PATH, json={"text": "Hi", "locale": "en-IN", "source": "typed", **data})
    assert response.status_code == 422
    assert response.json()["error"]["code"] == "INVALID_INPUT"
    assert not upstream.calls


def test_wire_limit(service):
    client, upstream = service
    response = client.post(PATH, content=b"x" * 16385, headers={"Content-Type": "application/json"})
    assert response.status_code == 413
    assert not upstream.calls


@pytest.mark.parametrize("authorization", [
    {}, {"Authorization": "Bearer arbitrary"},
    {"Authorization": token(iss="https://different.supabase.co/auth/v1")},
    {"Authorization": token(aud="anonymous")}, {"Authorization": token(exp=0)},
    {"Authorization": token(role="service_role")},
])
def test_authentication_required(service, authorization):
    client, upstream = service
    response = client.post(PATH, json=dict(text="Hi", locale="en-IN", source="typed"), headers=authorization)
    assert response.status_code == 401
    assert response.headers["www-authenticate"] == "Bearer"
    assert not upstream.auth and not upstream.calls


def test_signed_looking_forgery_fails_upstream(service):
    client, upstream = service
    upstream.auth_status = 401
    assert send(client).status_code == 401
    assert len(upstream.auth) == 1 and not upstream.calls


def test_identity_must_match_verified_subject(service):
    client, upstream = service
    upstream.auth_owner = str(OTHER_OWNER)
    assert send(client).status_code == 401
    assert len(upstream.auth) == 1 and not upstream.calls


def test_context_and_account_isolation(service):
    client, upstream = service
    first = send(client, "  First message  ")
    assert first.status_code == 200
    assert first.json()["action"] is None
    assert first.json()["request_id"] == first.headers["x-request-id"]
    assert first.headers["cache-control"] == "no-store"
    assert first.json()["conversation_id"] == str(CID)
    second = send(client, "രണ്ടാമത്തെ ചോദ്യം", locale="ml-IN")
    assert second.status_code == 200
    assert second.json()["locale"] == "ml-IN"
    assert [item["role"] for item in upstream.calls[1]["contents"]] == ["user", "model", "user"]
    assert upstream.calls[1]["contents"][0]["parts"] == [{"text": "First message"}]
    assert "Malayalam" in upstream.calls[1]["systemInstruction"]["parts"][0]["text"]
    assert send(client, "Different user", OTHER_OWNER).status_code == 200
    assert len(upstream.calls[2]["contents"]) == 1


def test_transient_retry_then_success(service):
    client, upstream = service
    upstream.results = [httpx.Response(503, headers={"Retry-After": "0"}), reply()]
    assert send(client).status_code == 200
    assert len(upstream.calls) == 2


def test_long_retry_after_and_invalid_output_leave_no_turn(service):
    client, upstream = service
    upstream.results = [httpx.Response(429, headers={"Retry-After": "60"}), reply(" ")]
    response = send(client, "Failed first request")
    assert response.status_code == 503 and response.json()["error"]["retryable"]
    assert len(upstream.calls) == 1
    response = send(client, "Failed second request")
    assert response.status_code == 502
    assert send(client, "Successful request").status_code == 200
    assert [len(call["contents"]) for call in upstream.calls] == [1, 1, 1]


def test_gemini_timeout():
    async def upstream(request):
        if request.url.host == "test.supabase.co":
            return httpx.Response(200, json={"id": str(OWNER)})
        await asyncio.sleep(2)
        return reply()

    with TestClient(create_app(Settings(**CONFIG), transport=httpx.MockTransport(upstream))) as client:
        response = send(client)
    assert response.status_code == 504
    assert response.json()["error"]["code"] == "TIMEOUT"


def test_rate_limit(service):
    client, upstream = service
    for _ in range(10):
        assert send(client).status_code == 200
    assert send(client).status_code == 429
    assert len(upstream.calls) == 10
    assert send(client, owner=OTHER_OWNER).status_code == 200
