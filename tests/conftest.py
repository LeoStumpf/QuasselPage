import pytest


@pytest.fixture(autouse=True)
def _no_server_password(monkeypatch):
    # create_app() falls back to $QUASSELPAGE_PASSWORD; tests must not depend on the shell
    monkeypatch.delenv("QUASSELPAGE_PASSWORD", raising=False)
