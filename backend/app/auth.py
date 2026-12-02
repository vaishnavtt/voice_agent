import asyncio
from base64 import urlsafe_b64decode
import binascii
import json
import time
from typing import Protocol
from uuid import UUID

import httpx

from .config import Settings
from .errors import ApiError, timed_out, unauthorized, unavailable


class Authenticator(Protocol):
    async def authenticate(self, token: str) -> UUID: ...


class SupabaseAuthenticator:
    def __init__(self, client: httpx.AsyncClient, settings: Settings):
        self.client = client
        self.settings = settings

    async def authenticate(self, token: str) -> UUID:
        # Claims can reject bad input early. Only GoTrue can establish identity.
        try:
            _, encoded, signature = token.split(".")
            if not signature:
                raise ValueError
            claims = json.loads(urlsafe_b64decode(encoded + "=" * (-len(encoded) % 4)))
            audience = claims["aud"]
            expires = claims["exp"]
            if (claims["iss"] != self.settings.auth_url
                    or not (audience == "authenticated"
                            or isinstance(audience, list) and "authenticated" in audience)
                    or claims["role"] != "authenticated"
                    or type(expires) is not int or expires <= time.time()):
                raise ValueError
            owner = UUID(claims["sub"])
        except (ValueError, TypeError, KeyError, AttributeError, binascii.Error):
            raise unauthorized() from None

        try:
            async with asyncio.timeout(12):
                response = await self.client.get(
                    f"{self.settings.auth_url}/user",
                    headers={"apikey": self.settings.supabase_publishable_key.get_secret_value(),
                             "Authorization": f"Bearer {token}"},
                )
        except (TimeoutError, httpx.TimeoutException):
            raise timed_out() from None
        except httpx.RequestError:
            raise unavailable() from None
        if response.status_code in (400, 401, 403, 404):
            raise unauthorized()
        if response.status_code != 200:
            raise unavailable()
        try:
            verified_owner = UUID(response.json()["id"])
        except (ValueError, TypeError, KeyError, AttributeError):
            raise ApiError(502, "PROVIDER_ERROR", "Sign-in verification failed.") from None
        if verified_owner != owner or expires <= time.time():
            raise unauthorized()
        return verified_owner
