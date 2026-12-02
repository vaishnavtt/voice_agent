import re
from functools import lru_cache
from pathlib import Path
from typing import Annotated, Literal

from pydantic import BeforeValidator, Field, HttpUrl, SecretStr, ValidationError, field_validator, model_validator
from pydantic_core import PydanticUseDefault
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
    speech_stt_provider: Literal["faster_whisper", "azure", "disabled"] = "faster_whisper"
    speech_tts_provider: Literal["android", "mms", "azure"] = "android"
    speech_model_dir: Path = Path("../.tooling/speech-models")
    whisper_model: Literal["base", "small", "medium", "large-v3-turbo"] = "small"
    whisper_malayalam_model: Literal["medium-ml-rmft", "vegam-medium-ml", "small-malayalam-v2", "shared"] = "medium-ml-rmft"
    whisper_device: Literal["auto", "cpu", "cuda"] = "auto"
    speech_prewarm: bool = False
    local_speech_timeout_seconds: float = Field(default=28, ge=1, le=30)
    azure_speech_key: SecretStr | None = None
    azure_speech_region: str | None = Field(default=None, pattern=r"^[a-z][a-z0-9]{1,30}$")
    azure_tts_voice_ml: str = Field(default="ml-IN-SobhanaNeural", pattern=r"^ml-IN-[A-Za-z0-9]{1,60}Neural$")
    azure_tts_voice_en: str = Field(default="en-IN-NeerjaNeural", pattern=r"^en-IN-[A-Za-z0-9]{1,60}Neural$")

    @field_validator("azure_speech_key", "azure_speech_region", mode="before")
    @classmethod
    def empty_speech_setting(cls, value: object) -> object:
        return None if value == "" else value

    @field_validator("azure_tts_voice_ml", "azure_tts_voice_en", mode="before")
    @classmethod
    def empty_speech_voice(cls, value: object) -> object:
        if value == "":
            raise PydanticUseDefault
        return value

    @field_validator("azure_speech_key")
    @classmethod
    def validate_speech_key(cls, value: SecretStr | None) -> SecretStr | None:
        if value is not None and not re.fullmatch(r"[A-Za-z0-9_-]{1,256}", value.get_secret_value()):
            raise ValueError("invalid Azure Speech key format")
        return value

    @model_validator(mode="after")
    def require_speech_credentials_pair(self) -> "Settings":
        if (self.azure_speech_key is None) != (self.azure_speech_region is None):
            raise ValueError("set both AZURE_SPEECH_KEY and AZURE_SPEECH_REGION")
        if "azure" in (self.speech_stt_provider, self.speech_tts_provider) and self.azure_speech_key is None:
            raise ValueError("Azure Speech requires both AZURE_SPEECH_KEY and AZURE_SPEECH_REGION")
        return self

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
        fields = ", ".join(
            ".".join(map(str, issue["loc"])) or "azure_speech_key/azure_speech_region"
            for issue in exc.errors(include_input=False)
        )
        raise RuntimeError(f"Missing or invalid backend settings: {fields}") from None
