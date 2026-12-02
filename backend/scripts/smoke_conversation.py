"""Exercise a running backend with a real Supabase user and Gemini, using synthetic text."""
import getpass
import sys
from uuid import uuid4

import httpx

from app.config import get_settings
from app.schemas import MessageResponse


def check(response: httpx.Response, step: str) -> None:
    if response.status_code != 200:
        raise RuntimeError(f"{step}: HTTP {response.status_code}")


def main() -> None:
    settings = get_settings()
    email = input("Supabase test user email: ").strip()
    password = getpass.getpass("Supabase test user password: ")
    with httpx.Client(timeout=35, follow_redirects=False) as client:
        auth = client.post(f"{settings.auth_url}/token", params={"grant_type": "password"},
                           headers={"apikey": settings.supabase_publishable_key.get_secret_value()},
                           json={"email": email, "password": password})
        check(auth, "Supabase sign-in")
        token = auth.json()["access_token"]
        api = "http://127.0.0.1:8000"
        check(client.get(f"{api}/health"), "Backend health")
        conversation = uuid4()
        phrase = "NILA-" + uuid4().hex[:8].upper()
        prompts = [
            ("en-IN", f"Remember this fictional code for my next message: {phrase}. Reply with OK."),
            ("ml-IN", "ഞാൻ പറഞ്ഞ സാങ്കൽപ്പിക കോഡ് എന്താണ്? കോഡ് അതേപടി എഴുതി മലയാളത്തിൽ ഒരു വാക്യം പറയൂ."),
        ]
        for locale, text in prompts:
            response = client.post(f"{api}/v1/conversations/{conversation}/messages",
                                   headers={"Authorization": f"Bearer {token}"},
                                   json={"locale": locale, "text": text, "source": "typed"})
            check(response, f"Conversation {locale}")
            validated = MessageResponse.model_validate(response.json())
            if validated.conversation_id != conversation or validated.locale != locale:
                raise RuntimeError("Response identifier/locale mismatch")
            print(f"{locale}: HTTP 200, validated request {validated.request_id}")
        if phrase not in validated.reply_text.upper():
            raise RuntimeError("The Malayalam turn did not recall the fictional code.")
        if not any("\u0d00" <= character <= "\u0d7f" for character in validated.reply_text):
            raise RuntimeError("No Malayalam script found in the Malayalam turn.")
        print("Gemini recalled the code in a reply containing Malayalam script. Review fluency separately.")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, KeyError, httpx.HTTPError) as error:
        print(f"Smoke failed ({type(error).__name__}).")
        if type(error) is RuntimeError:
            print(str(error))
        sys.exit(1)
