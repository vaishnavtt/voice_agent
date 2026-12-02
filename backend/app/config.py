import re
from functools import lru_cache
from typing import Annotated, Literal

from pydantic import BeforeValidator, Field, HttpUrl, SecretStr, ValidationError, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


def nonblank(value: str) -> str:
    if isinstance(value, str) and not value.strip():
        raise ValueError("required")
    return value


Credential = Annotated[SecretStr, BeforeValidator(nonblank)]


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    app_env: Literal["development", "production"] = "development"
    gemini_api_key: Credential
    gemini_model: str = Field(pattern=r"^gemini-[a-zA-Z0-9._-]{1,80}$")
    supabase_url: HttpUrl
    supabase_publishable_key: Credential
    supabase_secret_key: SecretStr | None = None
    provider_timeout_seconds: float = Field(default=20, ge=1, le=25)
    max_transient_retries: int = Field(default=1, ge=0, le=1)

    @field_validator("supabase_url")
    @classmethod
    def validate_origin(cls, value: HttpUrl) -> HttpUrl:
        if (value.scheme != "https" or value.username or value.password
                or value.path not in (None, "/") or value.query is not None
                or value.fragment is not None):
            raise ValueError("HTTPS origin required")
        return value

    @field_validator("supabase_publishable_key")
    @classmethod
    def verify_public_key(cls, value: SecretStr) -> SecretStr:
        if not re.fullmatch(r"sb_publishable_[A-Za-z0-9_-]+", value.get_secret_value()):
            raise ValueError("Supabase publishable key required")
        return value

    @field_validator("supabase_secret_key")
    @classmethod
    def verify_secret_key(cls, value: SecretStr | None) -> SecretStr | None:
        if value is None:
            return None
        raw = value.get_secret_value().strip()
        if not raw:
            return None
        if raw.startswith("sb_publishable_"):
            raise ValueError("Server-only Supabase secret key required")
        return SecretStr(raw)

    @property
    def auth_url(self) -> str:
        return f"{str(self.supabase_url).rstrip('/')}/auth/v1"


@lru_cache
def get_settings() -> Settings:
    try:
        return Settings()
    except ValidationError as exc:
        fields = ", ".join(str(issue["loc"][0]) for issue in exc.errors(include_input=False))
        raise RuntimeError(f"Missing or invalid backend settings: {fields}") from None
