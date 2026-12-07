"""Runtime configuration. Every secret comes from the environment, never from the APK."""
from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # --- core ---
    app_name: str = "AI Music Master"
    environment: str = "production"  # production | development | test
    database_url: str = "sqlite:///./data/aimusic.db"
    jwt_secret: str = "CHANGE-ME"
    jwt_ttl_days: int = 30
    public_base_url: str = "http://localhost:8000"
    cors_origins: str = "*"

    # --- AI lyrics (Anthropic Claude) ---
    anthropic_api_key: str = ""
    lyrics_model: str = "claude-opus-5-5"
    lyrics_effort: str = "high"

    # --- AI music ---
    # elevenlabs | replicate_minimax | test (test is only accepted when environment == "test")
    music_provider: str = "elevenlabs"
    elevenlabs_api_key: str = ""
    elevenlabs_music_model: str = "music_v2"
    elevenlabs_output_format: str = "mp3_48000_192"
    replicate_api_token: str = ""
    replicate_music_model: str = "minimax/music-2.6"

    # --- storage ---
    storage_backend: str = "local"  # local | s3
    local_storage_dir: str = "./data/media"
    s3_bucket: str = ""
    s3_region: str = ""
    s3_endpoint_url: str = ""  # Cloudflare R2, MinIO, Backblaze...
    s3_access_key_id: str = ""
    s3_secret_access_key: str = ""
    s3_url_ttl_seconds: int = 3600

    # --- limits ---
    max_concurrent_jobs: int = 4
    daily_generation_limit: int = 30
    job_timeout_seconds: int = 900


@lru_cache
def get_settings() -> Settings:
    return Settings()
