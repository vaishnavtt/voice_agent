import socket
import threading
import time
from uuid import uuid4

import httpx
import uvicorn

from app.config import Settings
from app.main import create_app


def test_uvicorn_loopback():
    # The real socket and startup path are exercised without sending data to a provider.
    app = create_app(Settings(
        gemini_api_key="fixture-key", gemini_model="gemini-fixture",
        supabase_url="https://test.supabase.co", supabase_publishable_key="sb_publishable_fixture",
    ))
    server = uvicorn.Server(uvicorn.Config(app, access_log=False, log_level="warning"))
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
        worker = threading.Thread(target=server.run, kwargs={"sockets": [listener]}, daemon=True)
        worker.start()
        try:
            with httpx.Client(base_url=f"http://127.0.0.1:{port}", trust_env=False) as client:
                for _ in range(100):
                    if server.started or not worker.is_alive():
                        break
                    time.sleep(0.025)
                assert server.started
                assert client.get("/health").json() == {"status": "ok"}
                response = client.post(f"/v1/conversations/{uuid4()}/messages",
                                       json={"text": "Hello", "locale": "en-IN", "source": "typed"})
                assert response.status_code == 401
                assert response.json()["request_id"] == response.headers["x-request-id"]
        finally:
            server.should_exit = True
            worker.join(timeout=5)
    assert not worker.is_alive()
