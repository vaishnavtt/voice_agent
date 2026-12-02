import asyncio
from base64 import urlsafe_b64decode
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import json
from uuid import UUID, uuid4

from fastapi.testclient import TestClient
import httpx
import pytest

from app.conversation import ActionDraftStore, ConversationService
from app.care.store import InMemoryCareStore
from app.config import Settings
from app.errors import ApiError
from app.main import create_app
from app.providers import Turn
from app.schemas import ConversationResult, Locale, MessageInput, ReminderDraftPayload
from test_api import CONFIG, OTHER_OWNER, OWNER, reply, token


def test_shared_conversation_confirmation_and_cancellation():
    async def provider(request):
        if request.url.host == "test.supabase.co":
            claims = request.headers["authorization"].split(".")[1]
            owner = json.loads(urlsafe_b64decode(claims + "=" * (-len(claims) % 4)))["sub"]
            return httpx.Response(200, json={"id": owner})
        text = json.loads(request.content)["contents"][-1]["parts"][0]["text"]
        if text == "Remind me to take my medicine daily at 8 PM.":
            return gemini_reply("What is the name of your medicine?")
        return gemini_reply("Review your draft.", {
            "type": "create_reminder", "medicine_name": "Demo Medicine A", "local_time": "20:00",
            "timezone": "Asia/Kolkata", "recurrence": "daily", "scheduled_date": None, "instruction": None,
        })

    app = create_app(Settings(_env_file=None, **CONFIG), transport=httpx.MockTransport(provider),
                     care_store=InMemoryCareStore())
    owner = {"Authorization": token()}
    other = {"Authorization": token(OTHER_OWNER)}
    clock = datetime.now(timezone.utc)
    with TestClient(app) as client:
        app.state.action_drafts._clock = lambda: clock

        def make_proposal():
            cid = uuid4()
            first = send_turn(client, cid, text="Remind me to take my medicine daily at 8 PM.", source="voice")
            assert first.status_code == 200 and first.json()["action"] is None
            second = send_turn(client, cid, text="Demo Medicine A", source="handwriting")
            assert second.status_code == 200, second.text
            action = second.json()["action"]
            path = f"/v1/action-drafts/{action['draft_id']}"
            return path, {"version": action["version"], "confirmed": True, "conversation_id": str(cid)}

        path, body = make_proposal()
        assert client.get("/v1/care/reminders", headers=owner).json() == []
        assert client.post(path + "/confirm", json=body).status_code == 401
        for value in (False, 1, "true"):
            missing_consent = client.post(path + "/confirm", headers=owner, json={**body, "confirmed": value})
            assert missing_consent.status_code == 422
        assert client.post(path + "/confirm", headers=other, json=body).status_code == 403
        for patch in ({"conversation_id": str(uuid4())}, {"version": 2}):
            stale = client.post(path + "/confirm", headers=owner, json={**body, **patch})
            assert stale.status_code == 409 and stale.json()["error"]["code"] == "STALE_DRAFT"

        def confirm(_):
            response = client.post(path + "/confirm", headers=owner, json={**body, "scheduled_locally": True})
            assert response.status_code == 200, response.text
            return response.json()

        with ThreadPoolExecutor(2) as workers:
            receipts = list(workers.map(confirm, range(2)))
        assert {item["status"] for item in receipts} == {"confirmed", "already_confirmed"}
        assert all(item["scheduled_locally"] is False for item in receipts)
        rows = client.get("/v1/care/reminders", headers=owner).json()
        assert len(rows) == 1 and {item["reminder"]["id"] for item in receipts} == {rows[0]["id"]}
        assert client.get("/v1/care/reminders", headers=other).json() == []

        path, body = make_proposal()
        cancelled = client.post(path + "/cancel", headers=owner, json={
            "version": body["version"], "conversation_id": body["conversation_id"],
        })
        assert cancelled.status_code == 200
        assert client.post(path + "/confirm", headers=owner, json=body).status_code == 409
        path, body = make_proposal()
        clock += app.state.action_drafts.ttl + timedelta(seconds=1)
        expired = client.post(path + "/confirm", headers=owner, json=body)
        assert expired.status_code == 409 and expired.json()["error"]["code"] == "DRAFT_EXPIRED"
        assert client.get("/v1/care/reminders", headers=owner).json() == rows


def gemini_reply(reply_text: str, proposed_action: dict | None = None) -> httpx.Response:
    body: dict = {"reply_text": reply_text, "proposed_action": proposed_action}
    return httpx.Response(
        200,
        json={"candidates": [{"finishReason": "STOP", "content": {"parts": [{"text": json.dumps(body)}]}}]},
    )


def raw_gemini_text(text: str) -> httpx.Response:
    return httpx.Response(
        200,
        json={"candidates": [{"finishReason": "STOP", "content": {"parts": [{"text": text}]}}]},
    )


@pytest.fixture
def reminder_service():
    class Upstream:
        def __init__(self):
            self.calls: list[dict] = []
            self.results: list[httpx.Response] = []

        async def handle(self, request: httpx.Request) -> httpx.Response:
            if request.url.host == "test.supabase.co":
                return httpx.Response(200, json={"id": str(OWNER)})
            assert request.url.host == "generativelanguage.googleapis.com"
            self.calls.append(json.loads(request.content))
            return self.results.pop(0)

    from app.config import Settings

    upstream = Upstream()
    with TestClient(create_app(Settings(**CONFIG), transport=httpx.MockTransport(upstream.handle))) as client:
        yield client, upstream


def send_turn(
    client: TestClient,
    conversation_id: UUID,
    *,
    text: str,
    locale: str = "en-IN",
    source: str = "typed",
    owner: UUID = OWNER,
):
    return client.post(
        f"/v1/conversations/{conversation_id}/messages",
        json={"text": text, "locale": locale, "source": source},
        headers={"Authorization": token(owner)},
    )


def test_ordinary_conversation_returns_no_action(reminder_service):
    client, upstream = reminder_service
    cid = uuid4()
    upstream.results.append(gemini_reply("Good morning. How are you feeling today?", None))

    response = send_turn(client, cid, text="Good morning", locale="en-IN", source="typed")

    assert response.status_code == 200
    body = response.json()
    assert body["action"] is None
    assert body["reply_text"] == "Good morning. How are you feeling today?"
    schema = upstream.calls[0]["generationConfig"]["responseSchema"]
    assert "proposed_action" in schema["properties"]


def test_english_voice_to_handwriting_to_typed_reminder_proposal_flow(reminder_service):
    client, upstream = reminder_service
    cid = uuid4()
    upstream.results.extend([
        gemini_reply("What is the name of your medicine?", None),
        gemini_reply("Should I remind you every day at 8 PM?", None),
        gemini_reply(
            "I prepared a daily reminder for Demo Medicine A at 8:00 PM. Please confirm it.",
            {
                "type": "create_reminder",
                "medicine_name": "Demo Medicine A",
                "local_time": "20:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": None,
                "instruction": None,
            },
        ),
    ])

    turn1 = send_turn(client, cid, text="Remind me to take my medicine at 8 PM.", source="voice")
    assert turn1.status_code == 200
    assert turn1.json()["action"] is None

    turn2 = send_turn(client, cid, text="Demo Medicine A", source="handwriting")
    assert turn2.status_code == 200
    assert turn2.json()["action"] is None

    turn3 = send_turn(client, cid, text="Yes, every day.", source="typed")
    assert turn3.status_code == 200
    data = turn3.json()
    action = data["action"]
    assert action is not None
    assert action["type"] == "create_reminder"
    assert UUID(action["draft_id"])
    assert action["version"] == 1
    assert action["requires_confirmation"] is True
    assert datetime.fromisoformat(action["expires_at"]) > datetime.now(timezone.utc)
    assert action["reminder"] == {
        "medicine_name": "Demo Medicine A",
        "local_time": "20:00",
        "timezone": "Asia/Kolkata",
        "recurrence": "daily",
        "scheduled_date": None,
        "instruction": None,
    }

    # Verify full conversation continuity across voice, handwriting, and typed turns.
    assert [entry["role"] for entry in upstream.calls[2]["contents"]] == [
        "user", "model", "user", "model", "user",
    ]
    assert upstream.calls[2]["contents"][0]["parts"] == [{"text": "Remind me to take my medicine at 8 PM."}]
    assert upstream.calls[2]["contents"][2]["parts"] == [{"text": "Demo Medicine A"}]
    assert upstream.calls[2]["contents"][4]["parts"] == [{"text": "Yes, every day."}]


def test_malayalam_voice_to_handwriting_reminder_proposal_flow(reminder_service):
    client, upstream = reminder_service
    cid = uuid4()
    upstream.results.extend([
        gemini_reply("മരുന്നിന്റെ പേര് എന്താണ്?", None),
        gemini_reply(
            "ഡെമോ മെഡിസിൻ എ എല്ലാ ദിവസവും രാത്രി 8 മണിക്ക് ഓർമ്മപ്പെടുത്താൻ കരട് തയ്യാറാക്കിയിട്ടുണ്ട്. സ്ഥിരീകരിക്കുക.",
            {
                "type": "create_reminder",
                "medicine_name": "ഡെമോ മെഡിസിൻ എ",
                "local_time": "20:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": None,
                "instruction": "ഭക്ഷണത്തിന് ശേഷം",
            },
        ),
    ])

    turn1 = send_turn(
        client, cid,
        text="രാത്രി 8 മണിക്ക് എന്റെ മരുന്ന് കഴിക്കാൻ ഓർമ്മിപ്പിക്കുക",
        locale="ml-IN",
        source="voice",
    )
    assert turn1.status_code == 200
    assert turn1.json()["action"] is None

    turn2 = send_turn(
        client, cid,
        text="ഡെമോ മെഡിസിൻ എ, എല്ലാ ദിവസവും ഭക്ഷണത്തിന് ശേഷം",
        locale="ml-IN",
        source="handwriting",
    )
    assert turn2.status_code == 200
    data = turn2.json()
    assert data["locale"] == "ml-IN"
    assert data["action"]["type"] == "create_reminder"
    assert data["action"]["version"] == 1
    assert data["action"]["requires_confirmation"] is True
    assert data["action"]["reminder"] == {
        "medicine_name": "ഡെമോ മെഡിസിൻ എ",
        "local_time": "20:00",
        "timezone": "Asia/Kolkata",
        "recurrence": "daily",
        "scheduled_date": None,
        "instruction": "ഭക്ഷണത്തിന് ശേഷം",
    }
    assert "Malayalam" in upstream.calls[1]["systemInstruction"]["parts"][0]["text"]
    assert len(upstream.calls[1]["contents"]) == 3


def test_missing_medicine_name_and_ambiguous_time_clarification_vs_rejection(reminder_service):
    client, upstream = reminder_service
    cid = uuid4()
    upstream.results.extend([
        gemini_reply("What is the name of the medicine?", None),
        gemini_reply("Do you mean 8:00 AM or 8:00 PM?", None),
        gemini_reply("Placeholder rejection check", {
            "type": "create_reminder",
            "medicine_name": "my medicine",
            "local_time": "20:00",
            "timezone": "Asia/Kolkata",
            "recurrence": "daily",
        }),
        gemini_reply("Ambiguous time rejection check", {
            "type": "create_reminder",
            "medicine_name": "Demo Medicine A",
            "local_time": "8:00",
            "timezone": "Asia/Kolkata",
            "recurrence": "daily",
        }),
    ])

    r1 = send_turn(client, cid, text="Remind me to take my medicine at 8 PM.")
    assert r1.status_code == 200 and r1.json()["action"] is None

    r2 = send_turn(client, cid, text="Demo Medicine A at 8.")
    assert r2.status_code == 200 and r2.json()["action"] is None

    # Malformed provider output trying to bypass clarification with generic medicine name or 12h/ambiguous time fails 502.
    r3 = send_turn(client, cid, text="Yes")
    assert r3.status_code == 502 and r3.json()["error"]["code"] == "PROVIDER_ERROR"

    r4 = send_turn(client, cid, text="8 PM")
    assert r4.status_code == 502 and r4.json()["error"]["code"] == "PROVIDER_ERROR"

    # Failed turns were not appended to history.
    assert len(upstream.calls[-1]["contents"]) == 5


@pytest.mark.parametrize("upstream_response", [
    raw_gemini_text("not valid json"),
    raw_gemini_text(json.dumps({"reply_text": "Ok", "extra": "unexpected"})),
    gemini_reply("Calling doctor", {"type": "place_call", "medicine_name": "Demo Medicine A",
                                    "local_time": "20:00", "timezone": "Asia/Kolkata", "recurrence": "daily"}),
    gemini_reply("Bad zone", {"type": "create_reminder", "medicine_name": "Demo Medicine A",
                              "local_time": "20:00", "timezone": "IST", "recurrence": "daily"}),
    gemini_reply("Bad date", {"type": "create_reminder", "medicine_name": "Demo Medicine A",
                              "local_time": "20:00", "timezone": "Asia/Kolkata",
                              "recurrence": "once", "scheduled_date": "2026-02-30"}),
    gemini_reply("Bad recurrence", {"type": "create_reminder", "medicine_name": "Demo Medicine A",
                                    "local_time": "20:00", "timezone": "Asia/Kolkata", "recurrence": "hourly"}),
    raw_gemini_text(json.dumps({
        "reply_text": "Confirm",
        "proposed_action": {
            "type": "create_reminder",
            "medicine_name": "Demo Medicine A",
            "local_time": "20:00",
            "timezone": "Asia/Kolkata",
            "recurrence": "daily",
            "instruction": 123,
        },
    })),
    raw_gemini_text(json.dumps({
        "reply_text": "Confirm",
        "proposed_action": {
            "type": "create_reminder",
            "medicine_name": "Demo Medicine A",
            "local_time": "20:00",
            "timezone": "Asia/Kolkata",
            "recurrence": "daily",
            "auto_confirm": True,
        },
    })),
])
def test_invalid_structured_output_and_unsupported_action_rejected(reminder_service, upstream_response):
    client, upstream = reminder_service
    cid = uuid4()
    upstream.results.extend([upstream_response, reply("Recovered reply")])

    failed = send_turn(client, cid, text="Test reminder")
    assert failed.status_code == 502
    assert failed.json()["error"]["code"] == "PROVIDER_ERROR"

    # Context remained clean after rejected provider response.
    ok = send_turn(client, cid, text="Hello")
    assert ok.status_code == 200
    assert len(upstream.calls[1]["contents"]) == 1


def test_conversation_service_blocks_proposed_action_when_disallowed():
    class DisallowedProvider:
        async def reply(self, messages: list[Turn], locale: Locale, allowed_actions: tuple[str, ...]):
            del messages, locale, allowed_actions
            return ConversationResult.model_validate({
                "reply_text": "Should fail",
                "proposed_action": {
                    "type": "create_reminder",
                    "medicine_name": "Demo Medicine A",
                    "local_time": "08:00",
                    "timezone": "Asia/Kolkata",
                    "recurrence": "daily",
                },
            })

    service = ConversationService(DisallowedProvider(), allowed_actions=())
    with pytest.raises(ApiError) as exc:
        asyncio.run(service.send(OWNER, uuid4(), MessageInput(text="Hi", locale="en-IN", source="typed")))
    assert exc.value.status == 502


def test_draft_versioning_owner_isolation_and_stale_rejection(reminder_service):
    client, upstream = reminder_service
    cid = uuid4()
    upstream.results.extend([
        gemini_reply("Confirm Demo Medicine A at 8:00 PM.", {
            "type": "create_reminder",
            "medicine_name": "Demo Medicine A",
            "local_time": "20:00",
            "timezone": "Asia/Kolkata",
            "recurrence": "daily",
        }),
        gemini_reply("Updated to 9:00 PM. Please confirm.", {
            "type": "create_reminder",
            "medicine_name": "Demo Medicine A",
            "local_time": "21:00",
            "timezone": "Asia/Kolkata",
            "recurrence": "daily",
        }),
    ])

    first = send_turn(client, cid, text="Remind me to take Demo Medicine A once daily at 8 PM")
    assert first.status_code == 200
    first_action = first.json()["action"]
    draft_id = UUID(first_action["draft_id"])
    assert first_action["version"] == 1

    second = send_turn(client, cid, text="Change it to 9 PM")
    assert second.status_code == 200
    second_action = second.json()["action"]
    assert UUID(second_action["draft_id"]) == draft_id
    assert second_action["version"] == 2

    store: ActionDraftStore = client.app.state.action_drafts
    assert store.get_draft(OTHER_OWNER, draft_id) is None
    with pytest.raises(ApiError) as forbidden:
        store.verify_confirmable(OTHER_OWNER, draft_id, 2)
    assert forbidden.value.status == 403

    with pytest.raises(ApiError) as stale:
        store.verify_confirmable(OWNER, draft_id, 1)
    assert stale.value.status == 409 and stale.value.code == "STALE_DRAFT"

    confirmed = store.mark_confirmed(OWNER, draft_id, 2)
    assert confirmed.status == "confirmed"

    with pytest.raises(ApiError) as replay:
        store.mark_confirmed(OWNER, draft_id, 2)
    assert replay.value.code == "STALE_DRAFT"


def test_draft_expiry_and_new_draft_after_confirmation():
    now = [datetime(2026, 12, 2, 10, 0, tzinfo=timezone.utc)]
    store = ActionDraftStore(ttl=timedelta(minutes=5), clock=lambda: now[0])
    cid = uuid4()
    payload = ReminderDraftPayload(
        medicine_name="Demo Medicine A",
        local_time="08:00",
        timezone="Asia/Kolkata",
        recurrence="once",
        scheduled_date="2026-12-03",
    )

    draft1 = store.propose_reminder(OWNER, cid, payload)
    assert draft1.version == 1
    now[0] += timedelta(minutes=4)
    repeated = store.propose_reminder(OWNER, cid, payload)
    assert repeated.version == 1
    assert repeated.expires_at == draft1.expires_at

    now[0] += timedelta(minutes=1)
    with pytest.raises(ApiError) as expired:
        store.verify_confirmable(OWNER, draft1.draft_id, 1)
    assert expired.value.code == "STALE_DRAFT"

    # Once expired, a new proposal gets a fresh draft_id at version 1.
    draft2 = store.propose_reminder(OWNER, cid, payload)
    assert draft2.draft_id != draft1.draft_id
    assert draft2.version == 1


@pytest.mark.parametrize(("text", "overrides", "question"), [
    ("Remind me to take my medicine at 8 PM daily", {}, "exact name"),
    ("Remind me to take Demo Medicine A at 8 daily", {}, "What time"),
    ("Remind me to take Demo Medicine A at 8 AM daily", {}, "What time"),
    ("Remind me to take Demo Medicine A at 8 PM", {}, "daily, or weekly"),
    ("Remind me to take Demo Medicine A at 8 PM every other day", {}, "daily, or weekly"),
    ("Remind me to take Demo Medicine A once at 8 PM", {}, "daily, or weekly"),
    ("Remind me to take Demo Medicine A at 8 PM weekly", {"recurrence": "weekly"}, "What date"),
    ("Remind me to take Demo Medicine A at 8 PM daily", {"instruction": "Take two pills"}, "What instruction"),
    ("Once at 8 PM for Demo Medicine A on 2099-12-04", {
        "recurrence": "once", "scheduled_date": "2099-12-05",
    }, "What date"),
])
def test_ungrounded_provider_proposals_ask_clarification(reminder_service, text, overrides, question):
    client, upstream = reminder_service
    upstream.results.append(gemini_reply("Your reminder has been scheduled!", {
        "type": "create_reminder", "medicine_name": "Demo Medicine A",
        "local_time": "20:00", "recurrence": "daily", **overrides,
    }))
    response = send_turn(client, uuid4(), text=text)
    assert response.status_code == 200
    assert response.json()["action"] is None
    assert question in response.json()["reply_text"]
    assert not client.app.state.action_drafts.drafts


def test_valid_weekly_action_is_a_draft_even_if_model_claims_scheduling(reminder_service):
    client, upstream = reminder_service
    upstream.results.append(gemini_reply("Already scheduled!", {
        "type": "create_reminder", "medicine_name": "Demo Medicine A", "local_time": "20:00",
        "recurrence": "weekly", "scheduled_date": "2099-12-04",
    }))
    body = send_turn(client, uuid4(), text="Demo Medicine A weekly at 20:00 from 2099-12-04").json()
    assert body["action"]["reminder"]["scheduled_date"] == "2099-12-04"
    assert "hasn’t been scheduled" in body["reply_text"]


def test_unknown_iana_zone_rejected_and_default_zone_available(reminder_service):
    client, upstream = reminder_service
    upstream.results.append(gemini_reply("Confirm", {
        "type": "create_reminder", "medicine_name": "Demo Medicine A", "local_time": "20:00",
        "recurrence": "daily", "timezone": "Asia/InventedCity",
    }))
    assert send_turn(client, uuid4(), text="Demo Medicine A daily at 20:00").status_code == 502
    assert ReminderDraftPayload(medicine_name="Demo Medicine A", local_time="20:00", recurrence="daily").timezone == "Asia/Kolkata"
