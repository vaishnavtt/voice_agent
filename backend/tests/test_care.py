from base64 import urlsafe_b64decode, urlsafe_b64encode
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, date, datetime, timedelta
import json
import time
from uuid import uuid4

from fastapi.testclient import TestClient
import httpx
import pytest

from app.care import (
    AuthoritativeDraft,
    ConversationDraftStoreAdapter,
    InMemoryCareStore,
    InMemoryDraftStore,
    SupabaseCareStore,
)
from app.care.schemas import ReminderPayload
from app.config import Settings
from app.main import create_app


OWNER = uuid4()
OTHER_OWNER = uuid4()
ISSUER = "https://test.supabase.co/auth/v1"
CONFIG = dict(
    gemini_api_key="fixture-key",
    gemini_model="gemini-fixture",
    supabase_url="https://test.supabase.co",
    supabase_publishable_key="sb_publishable_fixture",
    supabase_secret_key="sb_secret_fixture",
    provider_timeout_seconds=1,
)


def auth_header(owner=OWNER, **overrides):
    claims = dict(
        iss=ISSUER,
        sub=str(owner),
        aud="authenticated",
        exp=int(time.time()) + 600,
        role="authenticated",
    )
    claims.update(overrides)
    encoded = urlsafe_b64encode(json.dumps(claims).encode()).decode().rstrip("=")
    return {"Authorization": f"Bearer e30.{encoded}.testsignature"}


def make_authoritative_draft(
    *,
    draft_id: str = "draft-123",
    owner_id=OWNER,
    version: int = 1,
    expires_at: datetime | None = None,
    medicine_name: str = "Demo Medicine A",
    local_time: str = "20:00",
    scheduled_date: date | None = date(2026, 12, 3),
    timezone: str = "Asia/Kolkata",
    recurrence: str = "daily",
    instruction: str | None = "After dinner",
) -> AuthoritativeDraft:
    return AuthoritativeDraft(
        draft_id=draft_id,
        owner_id=owner_id,
        version=version,
        expires_at=expires_at or (datetime.now(UTC) + timedelta(minutes=15)),
        status="pending",
        payload=ReminderPayload(
            medicine_name=medicine_name,
            local_time=local_time,
            scheduled_date=scheduled_date,
            timezone=timezone,
            recurrence=recurrence,
            instruction=instruction,
        ),
    )


@pytest.fixture
def care_client():
    draft_store = InMemoryDraftStore()
    care_store = InMemoryCareStore()

    async def handle(request):
        assert request.url.host == "test.supabase.co"
        assert request.url.path == "/auth/v1/user"
        claims = request.headers["authorization"].split(".")[1]
        owner = json.loads(urlsafe_b64decode(claims + "=" * (-len(claims) % 4)))["sub"]
        return httpx.Response(200, json={"id": owner})

    app = create_app(
        Settings(**CONFIG),
        transport=httpx.MockTransport(handle),
        care_store=care_store,
        draft_store=draft_store,
    )
    with TestClient(app) as client:
        yield client, draft_store


def test_default_app_selects_supabase_care_store():
    async def handle(request):
        return httpx.Response(200, json={"id": str(OWNER)})

    app = create_app(Settings(**CONFIG), transport=httpx.MockTransport(handle))
    with TestClient(app):
        assert isinstance(app.state.care_store, SupabaseCareStore)


def test_supabase_care_store_token_propagation_and_no_silent_fallback():
    calls = []
    draft_store = InMemoryDraftStore()
    draft = make_authoritative_draft(draft_id="supa-draft-1", scheduled_date=None)
    draft_store.put(draft)
    reminder_id = str(uuid4())
    now_iso = datetime.now(UTC).isoformat()

    async def handle(request: httpx.Request):
        calls.append((request.method, request.url.path, request.headers.get("authorization"), request.headers.get("apikey")))
        if request.url.path == "/auth/v1/user":
            return httpx.Response(200, json={"id": str(OWNER)})
        if request.url.path == "/rest/v1/rpc/record_confirmed_ai_reminder":
            assert request.headers["apikey"] == CONFIG["supabase_secret_key"]
            assert "authorization" not in request.headers
            body = json.loads(request.content)
            assert body["p_owner_id"] == str(OWNER)
            assert body["p_medicine_name"] == "Demo Medicine A"
            assert body["p_draft_id"] == "supa-draft-1"
            return httpx.Response(
                200,
                json=[{"confirmation_status": "confirmed", "reminder_id": reminder_id, "version": 1, "confirmed_at": now_iso}],
            )
        assert request.headers["apikey"] == CONFIG["supabase_publishable_key"]
        assert request.headers["authorization"].startswith("Bearer e30.")
        if request.url.path == "/rest/v1/medicine_reminders" and request.method == "GET":
            return httpx.Response(
                200,
                json=[
                    {
                        "id": reminder_id,
                        "owner_id": str(OWNER),
                        "medicine_name": "Demo Medicine A",
                        "instructions": "After dinner",
                        "reminder_date": "2026-12-03",
                        "reminder_time": "20:00:00",
                        "timezone": "Asia/Kolkata",
                        "recurrence": "daily",
                        "enabled": True,
                        "confirmed_at": now_iso,
                        "version": 1,
                        "created_at": now_iso,
                        "updated_at": now_iso,
                    }
                ],
            )
        if request.url.path == "/rest/v1/trusted_contacts" and request.method == "POST":
            return httpx.Response(
                201,
                json=[
                    {
                        "id": reminder_id,
                        "owner_id": str(OWNER),
                        "contact_name": "Asha",
                        "phone_number": "+91 98765 43210",
                        "relationship": "Daughter",
                        "is_primary": False,
                        "created_at": now_iso,
                        "updated_at": now_iso,
                    }
                ],
            )
        if request.url.path == "/rest/v1/rpc/set_primary_trusted_contact":
            return httpx.Response(
                200,
                json={
                    "id": reminder_id,
                    "owner_id": str(OWNER),
                    "contact_name": "Asha",
                    "phone_number": "+91 98765 43210",
                    "relationship": "Daughter",
                    "is_primary": True,
                    "created_at": now_iso,
                    "updated_at": now_iso,
                },
            )
        if request.url.path == "/rest/v1/reminder_events" and request.method == "GET":
            raise httpx.ConnectError("simulated network outage", request=request)
        return httpx.Response(404, json=[])

    app = create_app(Settings(**CONFIG), transport=httpx.MockTransport(handle), draft_store=draft_store)
    with TestClient(app) as client:
        res = client.post(
            "/v1/action-drafts/supa-draft-1/confirm",
            json={"version": 1, "confirmed": True},
            headers=auth_header(OWNER),
        )
        assert res.status_code == 200
        assert res.json()["reminder"]["medicine_name"] == "Demo Medicine A"

        contact = client.post(
            "/v1/care/contacts",
            json={"contact_name": "Asha", "phone_number": "+91 98765 43210", "relationship": "Daughter", "is_primary": True},
            headers=auth_header(OWNER),
        )
        assert contact.status_code == 201
        assert contact.json()["is_primary"] is True
        assert any(path == "/rest/v1/rpc/set_primary_trusted_contact" for _, path, _, _ in calls)

        # Network outage must fail honestly (503), never silently fall back to memory
        outage = client.get("/v1/care/reminders", headers=auth_header(OWNER))
        assert outage.status_code == 200
        # Force ConnectError via /rest/v1/reminder_events? No, list_events calls /medicine_reminders first;
        # verify direct ConnectError on /medicine_reminders outage:
    async def outage_handle(request: httpx.Request):
        if request.url.path == "/auth/v1/user":
            return httpx.Response(200, json={"id": str(OWNER)})
        raise httpx.ConnectError("db unreachable", request=request)

    with TestClient(create_app(Settings(**CONFIG), transport=httpx.MockTransport(outage_handle))) as outage_client:
        err = outage_client.get("/v1/care/reminders", headers=auth_header(OWNER))
        assert err.status_code == 503
        assert err.json()["error"]["code"] == "PROVIDER_UNAVAILABLE"


def test_care_requires_valid_auth(care_client):
    client, _ = care_client
    assert client.get("/v1/care/reminders").status_code == 401
    expired = auth_header(exp=int(time.time()) - 10)
    assert client.get("/v1/care/reminders", headers=expired).status_code == 401
    assert client.get("/v1/care/contacts", headers=expired).status_code == 401


def test_authoritative_draft_validation_rejects_forged_and_missing_drafts(care_client):
    client, draft_store = care_client
    auth_exp = datetime.now(UTC) + timedelta(minutes=15)
    draft_store.put(make_authoritative_draft(draft_id="auth-draft-1", version=1, expires_at=auth_exp))

    # Nonexistent draft rejected
    missing = client.post("/v1/action-drafts/no-such-draft/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER))
    assert missing.status_code == 404

    # Cross-account draft confirmation rejected
    cross = client.post("/v1/action-drafts/auth-draft-1/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OTHER_OWNER))
    assert cross.status_code == 403

    # Extra forged fields on /v1/action-drafts/{id}/confirm rejected
    forged_fields = client.post(
        "/v1/action-drafts/auth-draft-1/confirm",
        json={"version": 1, "expires_at": "2099-01-01T00:00:00Z"},
        headers=auth_header(OWNER),
    )
    assert forged_fields.status_code == 422

    # Forged medicine_name on /v1/care/reminders/confirm rejected
    forged_med = client.post(
        "/v1/care/reminders/confirm",
        json={
            "proposal": {
                "type": "create_reminder",
                "draft_id": "auth-draft-1",
                "version": 1,
                "requires_confirmation": True,
                "expires_at": auth_exp.isoformat(),
                "reminder": {
                    "medicine_name": "Forged Med",
                    "local_time": "20:00",
                    "timezone": "Asia/Kolkata",
                    "recurrence": "daily",
                    "scheduled_date": "2026-12-03",
                    "instruction": "After dinner",
                },
            },
            "confirmed": True,
        },
        headers=auth_header(OWNER),
    )
    assert forged_med.status_code == 422

    # Expired authoritative draft rejected
    draft_store.put(
        make_authoritative_draft(
            draft_id="expired-draft",
            version=1,
            expires_at=datetime.now(UTC) - timedelta(seconds=5),
        )
    )
    exp = client.post("/v1/action-drafts/expired-draft/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER))
    assert exp.status_code == 409
    assert exp.json()["error"]["code"] == "DRAFT_EXPIRED"


def test_default_authoritative_store_rejects_unknown_draft():
    async def handle(request):
        return httpx.Response(200, json={"id": str(OWNER)})

    app = create_app(
        Settings(**CONFIG),
        transport=httpx.MockTransport(handle),
        care_store=InMemoryCareStore(),
        draft_store=None,
    )
    with TestClient(app) as client:
        res = client.post("/v1/action-drafts/99999999-8888-4777-8666-555555555555/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER))
        assert res.status_code == 404


def test_idempotent_concurrent_and_replay_after_delete(care_client):
    client, draft_store = care_client
    draft_store.put(make_authoritative_draft(draft_id="conc-1", version=1, scheduled_date=None))

    def submit():
        return client.post("/v1/action-drafts/conc-1/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER))

    with ThreadPoolExecutor(max_workers=2) as pool:
        r1, r2 = [f.result() for f in (pool.submit(submit), pool.submit(submit))]

    assert sorted([r1.status_code, r2.status_code]) in ([200, 200], [200, 409])
    reminders = client.get("/v1/care/reminders", headers=auth_header(OWNER)).json()
    assert len(reminders) == 1
    rid = reminders[0]["id"]

    # Delete the reminder -> subsequent replay must be rejected (409 STALE_DRAFT)
    assert client.delete(f"/v1/care/reminders/{rid}", headers=auth_header(OWNER)).status_code == 204
    replay = client.post("/v1/action-drafts/conc-1/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER))
    assert replay.status_code == 409
    assert replay.json()["error"]["code"] == "STALE_DRAFT"


def test_reminder_crud_events_and_owner_isolation(care_client):
    client, _ = care_client
    created = client.post(
        "/v1/care/reminders",
        json={
            "medicine_name": "Demo Tablet B",
            "time": "09:30",
            "date": "2026-12-03",
            "timezone": "Asia/Kolkata",
            "recurrence": "once",
            "confirmed": True,
        },
        headers=auth_header(OWNER),
    )
    assert created.status_code == 201
    rid = created.json()["id"]

    assert client.get("/v1/care/reminders", headers=auth_header(OTHER_OWNER)).json() == []
    assert client.patch(f"/v1/care/reminders/{rid}", json={"enabled": False}, headers=auth_header(OTHER_OWNER)).status_code == 404
    assert client.post(f"/v1/care/reminders/{rid}/events", json={"action": "taken"}, headers=auth_header(OTHER_OWNER)).status_code == 404
    assert client.delete(f"/v1/care/reminders/{rid}", headers=auth_header(OTHER_OWNER)).status_code == 404

    ev = client.post(f"/v1/care/reminders/{rid}/events", json={"action": "taken"}, headers=auth_header(OWNER))
    assert ev.status_code == 201
    events = client.get(f"/v1/care/reminders/{rid}/events", headers=auth_header(OWNER))
    assert events.status_code == 200
    assert [e["action"] for e in events.json()] == ["taken"]

    upd = client.patch(f"/v1/care/reminders/{rid}", json={"enabled": False}, headers=auth_header(OWNER))
    assert upd.status_code == 200
    assert upd.json()["enabled"] is False
    assert client.delete(f"/v1/care/reminders/{rid}", headers=auth_header(OWNER)).status_code == 204
    assert client.get("/v1/care/reminders", headers=auth_header(OWNER)).json() == []


def test_trusted_contacts_crud_primary_and_isolation(care_client):
    client, _ = care_client
    bad_phone = client.post(
        "/v1/care/contacts",
        json={"contact_name": "Test Contact", "phone_number": "123"},
        headers=auth_header(OWNER),
    )
    assert bad_phone.status_code == 422

    c1 = client.post(
        "/v1/care/contacts",
        json={"contact_name": "Asha", "phone_number": "+91 98765 43210", "relationship": "Daughter", "is_primary": True},
        headers=auth_header(OWNER),
    )
    assert c1.status_code == 201
    c1_id = c1.json()["id"]

    c2 = client.post(
        "/v1/care/contacts",
        json={"contact_name": "Ravi", "phone_number": "+91 98765 43211", "is_primary": True},
        headers=auth_header(OWNER),
    )
    assert c2.status_code == 201
    c2_id = c2.json()["id"]

    contacts = client.get("/v1/care/contacts", headers=auth_header(OWNER)).json()
    by_id = {c["id"]: c for c in contacts}
    assert by_id[c1_id]["is_primary"] is False
    assert by_id[c2_id]["is_primary"] is True

    assert client.get("/v1/care/contacts", headers=auth_header(OTHER_OWNER)).json() == []
    assert client.delete(f"/v1/care/contacts/{c1_id}", headers=auth_header(OTHER_OWNER)).status_code == 404
    assert client.delete(f"/v1/care/contacts/{c1_id}", headers=auth_header(OWNER)).status_code == 204


def test_supabase_confirm_fails_closed_without_secret_key():
    draft_store = InMemoryDraftStore()
    draft_store.put(make_authoritative_draft(draft_id="no-secret-draft", scheduled_date=None))

    async def handle(request):
        return httpx.Response(200, json={"id": str(OWNER)})

    no_secret_config = {**CONFIG, "supabase_secret_key": None}
    app = create_app(Settings(**no_secret_config), transport=httpx.MockTransport(handle), draft_store=draft_store)
    with TestClient(app) as client:
        res = client.post("/v1/action-drafts/no-secret-draft/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER))
        assert res.status_code == 503


def test_stale_version_and_member1_adapter(care_client):
    client, draft_store = care_client
    draft_store.put(make_authoritative_draft(draft_id="ver-draft", version=2, scheduled_date=None))

    # Both lower and unissued higher versions must be rejected with 409 STALE_DRAFT
    assert client.post("/v1/action-drafts/ver-draft/confirm", json={"version": 1, "confirmed": True}, headers=auth_header(OWNER)).status_code == 409
    assert client.post("/v1/action-drafts/ver-draft/confirm", json={"version": 3, "confirmed": True}, headers=auth_header(OWNER)).status_code == 409

    # Verify ConversationDraftStoreAdapter bridges Member 1's ActionDraftStore contract
    draft_uuid = uuid4()
    exp = datetime.now(UTC) + timedelta(minutes=15)

    class FakeMember1Payload:
        medicine_name = "Member1 Med"
        local_time = "21:00"
        scheduled_date = None
        timezone = "Asia/Kolkata"
        recurrence = "daily"
        instruction = None

    class FakeMember1Stored:
        draft_id = draft_uuid
        owner_id = OWNER
        version = 1
        expires_at = exp
        status = "pending"
        payload = FakeMember1Payload()

    class FakeMember1ActionDraftStore:
        def __init__(self):
            self.confirmed = False

        def read_for_confirmation(self, owner_id, draft_id, version):
            assert owner_id == OWNER and draft_id == draft_uuid and version == 1
            return FakeMember1Stored()

        def complete_reserved_confirmation(self, owner_id, draft_id, version):
            self.confirmed = True

    fake_m1 = FakeMember1ActionDraftStore()
    adapter = ConversationDraftStoreAdapter(fake_m1)
    auth_draft = adapter.get_authoritative_draft(OWNER, str(draft_uuid), 1)
    assert auth_draft.payload.medicine_name == "Member1 Med"
    adapter.mark_confirmed(OWNER, str(draft_uuid), 1)
    assert fake_m1.confirmed is True
